package outlineengine

import (
	"bytes"
	"context"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"strings"
	"time"

	"golang.getoutline.org/sdk/transport"
	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun/netstack"
)

type wgStreamConn struct {
	net.Conn
}

func (c *wgStreamConn) CloseWrite() error {
	if cw, ok := c.Conn.(interface{ CloseWrite() error }); ok {
		return cw.CloseWrite()
	}
	return nil
}

func (c *wgStreamConn) CloseRead() error {
	if cr, ok := c.Conn.(interface{ CloseRead() error }); ok {
		return cr.CloseRead()
	}
	return nil
}

// wgTransport runs a userspace WireGuard device backed by wireguard-go's netstack.
type wgTransport struct {
	dev  *device.Device
	tnet *netstack.Net
}

func wgBase64ToHex(b64 string) (string, error) {
	b64 = strings.TrimSpace(b64)
	if len(b64) == 64 {
		if _, err := hex.DecodeString(b64); err == nil {
			return strings.ToLower(b64), nil
		}
	}
	raw, err := base64.StdEncoding.DecodeString(b64)
	if err != nil {
		raw, err = base64.RawStdEncoding.DecodeString(b64)
		if err != nil {
			return "", fmt.Errorf("invalid wireguard key: %w", err)
		}
	}
	if len(raw) != 32 {
		return "", fmt.Errorf("wireguard key must be 32 bytes, got %d", len(raw))
	}
	return hex.EncodeToString(raw), nil
}

func resolveEndpointIP(endpoint string) string {
	host, port, err := net.SplitHostPort(strings.TrimSpace(endpoint))
	if err != nil {
		return endpoint
	}
	if ip := net.ParseIP(host); ip != nil {
		return net.JoinHostPort(ip.String(), port)
	}
	ips, err := net.LookupIP(host)
	if err != nil || len(ips) == 0 {
		return endpoint
	}
	for _, ip := range ips {
		if v4 := ip.To4(); v4 != nil {
			return net.JoinHostPort(v4.String(), port)
		}
	}
	return net.JoinHostPort(ips[0].String(), port)
}

func newWireGuardTransport(
	privateKeyB64 string,
	peerPublicKeyB64 string,
	endpoint string,
	clientIPv4 string,
	clientIPv6 string,
	mtu int,
	bridge PlatformBridge,
) (*wgTransport, error) {
	privHex, err := wgBase64ToHex(privateKeyB64)
	if err != nil {
		return nil, fmt.Errorf("private key: %w", err)
	}
	pubHex, err := wgBase64ToHex(peerPublicKeyB64)
	if err != nil {
		return nil, fmt.Errorf("peer public key: %w", err)
	}

	var localAddrs []netip.Addr
	if v4 := strings.TrimSpace(strings.Split(clientIPv4, "/")[0]); v4 != "" {
		if addr, err := netip.ParseAddr(v4); err == nil {
			localAddrs = append(localAddrs, addr)
		}
	}
	if v6 := strings.TrimSpace(strings.Split(clientIPv6, "/")[0]); v6 != "" {
		if addr, err := netip.ParseAddr(v6); err == nil {
			localAddrs = append(localAddrs, addr)
		}
	}
	if len(localAddrs) == 0 {
		localAddrs = append(localAddrs, netip.MustParseAddr("172.16.0.2"))
	}

	if mtu <= 0 || mtu > 1420 {
		mtu = 1280
	}

	dnsAddrs := []netip.Addr{
		netip.MustParseAddr("1.1.1.1"),
		netip.MustParseAddr("8.8.8.8"),
	}

	tunDev, tnet, err := netstack.CreateNetTUN(localAddrs, dnsAddrs, mtu)
	if err != nil {
		return nil, fmt.Errorf("create wireguard netstack tun: %w", err)
	}

	bind := conn.NewDefaultBind()
	logger := device.NewLogger(device.LogLevelSilent, "")
	dev := device.NewDevice(tunDev, bind, logger)

	resolvedEP := resolveEndpointIP(endpoint)
	ipc := fmt.Sprintf(
		"private_key=%s\npublic_key=%s\nendpoint=%s\nallowed_ip=0.0.0.0/0\nallowed_ip=::/0\npersistent_keepalive_interval=25\n",
		privHex, pubHex, resolvedEP,
	)

	if err := dev.IpcSet(ipc); err != nil {
		dev.Close()
		return nil, fmt.Errorf("wireguard ipc config: %w", err)
	}

	if err := dev.Up(); err != nil {
		dev.Close()
		return nil, fmt.Errorf("wireguard up: %w", err)
	}

	// Also protect WireGuard's outer UDP sockets if available on Android.
	if bridge != nil {
		if fdProvider, ok := bind.(conn.PeekLookAtSocketFd); ok {
			if fd4, err := fdProvider.PeekLookAtSocketFd4(); err == nil && fd4 >= 0 {
				bridge.Protect(fd4)
			}
			if fd6, err := fdProvider.PeekLookAtSocketFd6(); err == nil && fd6 >= 0 {
				bridge.Protect(fd6)
			}
		}
	}

	return &wgTransport{dev: dev, tnet: tnet}, nil
}

func (w *wgTransport) DialStream(ctx context.Context, addr string) (transport.StreamConn, error) {
	c, err := w.tnet.DialContext(ctx, "tcp", addr)
	if err != nil {
		return nil, err
	}
	return &wgStreamConn{Conn: c}, nil
}

func (w *wgTransport) DialUDP(ctx context.Context, addr string) (net.Conn, error) {
	return w.tnet.DialContext(ctx, "udp", addr)
}

func (w *wgTransport) Close() {
	if w.dev != nil {
		w.dev.Close()
	}
}

// WarpAccountDTO holds a freshly registered free Cloudflare WARP WireGuard profile.
type WarpAccountDTO struct {
	PrivateKey    string `json:"privateKey"`
	PublicKey     string `json:"publicKey"`
	PeerPublicKey string `json:"peerPublicKey"`
	EndpointHost  string `json:"endpointHost"`
	EndpointPort  int    `json:"endpointPort"`
	ClientIPv4    string `json:"clientIPv4"`
	ClientIPv6    string `json:"clientIPv6"`
	AccountID     string `json:"accountId"`
	LicenseKey    string `json:"licenseKey"`
}

// RegisterWarpAccountJSON generates a Curve25519 keypair and registers a free
// Cloudflare WARP WireGuard configuration directly over the internet.
func RegisterWarpAccountJSON() (string, error) {
	return registerWarpWithDialer(nil)
}

func registerWarpWithDialer(
	dialCtx func(ctx context.Context, network, addr string) (net.Conn, error),
) (string, error) {
	privKey, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		return "", fmt.Errorf("generate x25519 key: %w", err)
	}
	privB64 := base64.StdEncoding.EncodeToString(privKey.Bytes())
	pubB64 := base64.StdEncoding.EncodeToString(privKey.PublicKey().Bytes())

	payload := map[string]any{
		"key":        pubB64,
		"install_id": "",
		"fcm_token":  "",
		"tos":        time.Now().UTC().Format("2006-01-02T15:04:05.000Z"),
		"model":      "Android",
		"type":       "Android",
		"locale":     "en_US",
	}
	bodyBytes, err := json.Marshal(payload)
	if err != nil {
		return "", err
	}

	httpTransport := &http.Transport{
		DisableKeepAlives: true,
	}
	if dialCtx != nil {
		httpTransport.DialContext = dialCtx
	}
	defer httpTransport.CloseIdleConnections()

	client := &http.Client{
		Transport: httpTransport,
		Timeout:   15 * time.Second,
	}

	endpoints := []struct {
		url     string
		version string
	}{
		{"https://api.cloudflareclient.com/v0a4005/reg", "a-6.30-4005"},
		{"https://api.cloudflareclient.com/v0a2483/reg", "a-6.15-2483"},
	}

	var respBytes []byte
	var lastErr error
	for _, ep := range endpoints {
		req, reqErr := http.NewRequest("POST", ep.url, bytes.NewReader(bodyBytes))
		if reqErr != nil {
			lastErr = reqErr
			continue
		}
		req.Header.Set("Content-Type", "application/json; charset=UTF-8")
		req.Header.Set("User-Agent", "okhttp/4.12.0")
		req.Header.Set("CF-Client-Version", ep.version)

		resp, doErr := client.Do(req)
		if doErr != nil {
			lastErr = fmt.Errorf("cloudflare warp register failed: %w", doErr)
			continue
		}
		b, readErr := io.ReadAll(resp.Body)
		_ = resp.Body.Close()
		if readErr != nil {
			lastErr = readErr
			continue
		}
		if resp.StatusCode >= 200 && resp.StatusCode < 300 {
			respBytes = b
			lastErr = nil
			break
		}
		lastErr = fmt.Errorf("cloudflare warp register HTTP %d: %s", resp.StatusCode, string(b))
	}
	if lastErr != nil {
		return "", lastErr
	}

	var parsed struct {
		ID      string `json:"id"`
		Account struct {
			License string `json:"license"`
		} `json:"account"`
		Config struct {
			Peers []struct {
				PublicKey string `json:"public_key"`
				Endpoint  struct {
					V4   string `json:"v4"`
					Host string `json:"host"`
				} `json:"endpoint"`
			} `json:"peers"`
			Interface struct {
				Addresses struct {
					V4 string `json:"v4"`
					V6 string `json:"v6"`
				} `json:"addresses"`
			} `json:"interface"`
		} `json:"config"`
	}

	if err := json.Unmarshal(respBytes, &parsed); err != nil {
		return "", fmt.Errorf("parse warp response: %w", err)
	}
	if len(parsed.Config.Peers) == 0 {
		return "", fmt.Errorf("warp response missing peer config")
	}

	peer := parsed.Config.Peers[0]
	epRaw := peer.Endpoint.Host
	if epRaw == "" {
		epRaw = peer.Endpoint.V4
	}
	if epRaw == "" {
		epRaw = "engage.cloudflareclient.com:2408"
	}

	epHost, epPortStr, err := net.SplitHostPort(epRaw)
	epPort := 2408
	if err == nil {
		if p, pErr := net.LookupPort("udp", epPortStr); pErr == nil && p > 0 {
			epPort = p
		}
	} else {
		epHost = epRaw
	}

	dto := WarpAccountDTO{
		PrivateKey:    privB64,
		PublicKey:     pubB64,
		PeerPublicKey: peer.PublicKey,
		EndpointHost:  epHost,
		EndpointPort:  epPort,
		ClientIPv4:    parsed.Config.Interface.Addresses.V4,
		ClientIPv6:    parsed.Config.Interface.Addresses.V6,
		AccountID:     parsed.ID,
		LicenseKey:    parsed.Account.License,
	}
	if dto.ClientIPv4 == "" {
		dto.ClientIPv4 = "172.16.0.2"
	}

	out, err := json.Marshal(dto)
	if err != nil {
		return "", err
	}
	return string(out), nil
}

