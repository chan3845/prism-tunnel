package outlineengine

import (
	"context"
	"fmt"
	"io"
	"net"
	"strconv"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"golang.getoutline.org/sdk/transport"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/fdbased"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
	"gvisor.dev/gvisor/pkg/waiter"
)

const (
	nicID         = tcpip.NICID(1)
	tcpBufferSize = 64 * 1024
	maxInFlight   = 1024
)

// PlatformBridge is implemented by Android Kotlin code and passed into Go via gomobile.
type PlatformBridge interface {
	// Protect calls VpnService.protect(fd) so outbound sockets bypass the TUN interface.
	Protect(fd int) bool
	// FindConnectionOwnerUid calls ConnectivityManager.getConnectionOwnerUid on Android 10+.
	// protocol is 6 for TCP, 17 for UDP. Returns -1 if unknown.
	FindConnectionOwnerUid(protocol int, srcIp string, srcPort int, dstIp string, dstPort int) int
}

// Tunnel manages an active multi-protocol VPN userspace netstack session.
type Tunnel struct {
	ctx       context.Context
	cancel    context.CancelFunc
	ipStack   *stack.Stack
	linkEP    stack.LinkEndpoint
	router    *SplitRouter
	adBlocker *AdBlocker
	tracker   *TrafficTracker
	bridge    PlatformBridge

	// Protocol-agnostic outbound transports (Outline/Shadowsocks OR WireGuard/WARP)
	vpnTCP    transport.StreamDialer
	ssUDP     transport.PacketListener
	wgTrans   *wgTransport
	directTCP *protectedTCPDialer

	closed    atomic.Bool
	closeOnce sync.Once
}

// StartTunnel creates and starts the gVisor tun2socks + Outline Shadowsocks engine.
func StartTunnel(
	tunFd int,
	mtu int,
	host string,
	port int,
	cipher string,
	password string,
	prefix string,
	splitMode int,
	splitUidsCSV string,
	adBlockEnabled bool,
	adBlockDomains string,
	bridge PlatformBridge,
) (*Tunnel, error) {
	ssTCP, ssUDP, directTCP, err := newOutlineTransports(host, port, cipher, password, prefix, bridge)
	if err != nil {
		return nil, err
	}
	return startNetstackTunnel(
		tunFd,
		mtu,
		ssTCP,
		ssUDP,
		nil,
		directTCP,
		splitMode,
		splitUidsCSV,
		adBlockEnabled,
		adBlockDomains,
		bridge,
	)
}

// StartWireGuardTunnel creates and starts the gVisor tun2socks + WireGuard (Cloudflare WARP) engine.
func StartWireGuardTunnel(
	tunFd int,
	mtu int,
	privateKey string,
	peerPublicKey string,
	endpoint string,
	clientIPv4 string,
	clientIPv6 string,
	splitMode int,
	splitUidsCSV string,
	adBlockEnabled bool,
	adBlockDomains string,
	bridge PlatformBridge,
) (*Tunnel, error) {
	wg, err := newWireGuardTransport(privateKey, peerPublicKey, endpoint, clientIPv4, clientIPv6, mtu, bridge)
	if err != nil {
		return nil, err
	}
	directTCP := newProtectedTCPDialer(bridge)
	t, err := startNetstackTunnel(
		tunFd,
		mtu,
		wg,
		nil,
		wg,
		directTCP,
		splitMode,
		splitUidsCSV,
		adBlockEnabled,
		adBlockDomains,
		bridge,
	)
	if err != nil {
		wg.Close()
		return nil, err
	}
	return t, nil
}

func startNetstackTunnel(
	tunFd int,
	mtu int,
	vpnTCP transport.StreamDialer,
	ssUDP transport.PacketListener,
	wgTrans *wgTransport,
	directTCP *protectedTCPDialer,
	splitMode int,
	splitUidsCSV string,
	adBlockEnabled bool,
	adBlockDomains string,
	bridge PlatformBridge,
) (*Tunnel, error) {
	if mtu <= 0 {
		mtu = 1500
	}

	// Duplicate fd so gVisor owns its descriptor lifecycle cleanly alongside Android ParcelFileDescriptor.
	dupFd, err := syscall.Dup(tunFd)
	if err != nil {
		return nil, fmt.Errorf("dup tun fd: %w", err)
	}

	linkEP, err := fdbased.New(&fdbased.Options{
		FDs:                []int{dupFd},
		MTU:                uint32(mtu),
		PacketDispatchMode: fdbased.Readv,
	})
	if err != nil {
		_ = syscall.Close(dupFd)
		return nil, fmt.Errorf("create fdbased endpoint: %w", err)
	}

	s := stack.New(stack.Options{
		NetworkProtocols: []stack.NetworkProtocolFactory{
			ipv4.NewProtocol,
			ipv6.NewProtocol,
		},
		TransportProtocols: []stack.TransportProtocolFactory{
			tcp.NewProtocol,
			udp.NewProtocol,
		},
	})

	if tcpipErr := s.CreateNIC(nicID, linkEP); tcpipErr != nil {
		s.Close()
		return nil, fmt.Errorf("create NIC: %v", tcpipErr)
	}

	if tcpipErr := s.SetPromiscuousMode(nicID, true); tcpipErr != nil {
		s.Close()
		return nil, fmt.Errorf("promiscuous mode: %v", tcpipErr)
	}

	if tcpipErr := s.SetSpoofing(nicID, true); tcpipErr != nil {
		s.Close()
		return nil, fmt.Errorf("spoofing mode: %v", tcpipErr)
	}

	s.SetRouteTable([]tcpip.Route{
		{Destination: header.IPv4EmptySubnet, NIC: nicID},
		{Destination: header.IPv6EmptySubnet, NIC: nicID},
	})

	ctx, cancel := context.WithCancel(context.Background())
	t := &Tunnel{
		ctx:       ctx,
		cancel:    cancel,
		ipStack:   s,
		linkEP:    linkEP,
		router:    NewSplitRouter(int32(splitMode), splitUidsCSV),
		adBlocker: NewAdBlocker(adBlockEnabled, adBlockDomains),
		tracker:   NewTrafficTracker(),
		bridge:    bridge,
		vpnTCP:    vpnTCP,
		ssUDP:     ssUDP,
		wgTrans:   wgTrans,
		directTCP: directTCP,
	}

	tcpFwd := tcp.NewForwarder(s, tcpBufferSize, maxInFlight, t.handleTCP)
	s.SetTransportProtocolHandler(tcp.ProtocolNumber, tcpFwd.HandlePacket)

	udpFwd := udp.NewForwarder(s, t.handleUDP)
	s.SetTransportProtocolHandler(udp.ProtocolNumber, udpFwd.HandlePacket)

	return t, nil
}

// UpdateSplitTunnel dynamically changes split-tunnel rules WITHOUT reconnecting the VPN.
func (t *Tunnel) UpdateSplitTunnel(mode int, uidsCSV string) {
	t.router.UpdateRules(int32(mode), uidsCSV)
}

// SetAdBlockEnabled toggles DNS ad blocking live WITHOUT reconnecting.
func (t *Tunnel) SetAdBlockEnabled(enabled bool) {
	t.adBlocker.SetEnabled(enabled)
}

// UpdateAdBlockDomains hot-reloads the DNS blocklist live.
func (t *Tunnel) UpdateAdBlockDomains(rawDomains string) int {
	return t.adBlocker.LoadDomains(rawDomains)
}

// GetStatsJSON returns current session traffic & per-app UID stats + blocked ad count as JSON.
func (t *Tunnel) GetStatsJSON() string {
	return t.tracker.SnapshotJSON(t.adBlocker.BlockedCount())
}

// RegisterWarpAccountJSON registers a free Cloudflare WARP profile THROUGH this
// active VPN tunnel (bypassing ISP blocks on api.cloudflareclient.com).
func (t *Tunnel) RegisterWarpAccountJSON() (string, error) {
	return registerWarpWithDialer(func(ctx context.Context, network, addr string) (net.Conn, error) {
		return t.vpnTCP.DialStream(ctx, addr)
	})
}

// Stop shuts down the tunnel cleanly.
func (t *Tunnel) Stop() {
	t.closeOnce.Do(func() {
		t.closed.Store(true)
		t.cancel()
		if t.ipStack != nil {
			t.ipStack.Close()
		}
		if t.wgTrans != nil {
			t.wgTrans.Close()
		}
	})
}

func (t *Tunnel) lookupUID(proto int, id stack.TransportEndpointID) int32 {
	if t.bridge == nil {
		return -1
	}
	srcIP := id.RemoteAddress.String()
	srcPort := int(id.RemotePort)
	dstIP := id.LocalAddress.String()
	dstPort := int(id.LocalPort)
	return int32(t.bridge.FindConnectionOwnerUid(proto, srcIP, srcPort, dstIP, dstPort))
}

func (t *Tunnel) handleTCP(r *tcp.ForwarderRequest) {
	id := r.ID()
	dstAddr := net.JoinHostPort(id.LocalAddress.String(), strconv.Itoa(int(id.LocalPort)))

	uid := t.lookupUID(6, id)
	bypass := t.router.ShouldBypass(uid)

	var wq waiter.Queue
	ep, tcpipErr := r.CreateEndpoint(&wq)
	if tcpipErr != nil {
		r.Complete(true)
		return
	}
	r.Complete(false)

	clientConn := gonet.NewTCPConn(&wq, ep)

	go func() {
		defer clientConn.Close()

		dialCtx, cancel := context.WithTimeout(t.ctx, 15*time.Second)
		defer cancel()

		var remoteConn transport.StreamConn
		var err error
		if bypass {
			remoteConn, err = t.directTCP.DialStream(dialCtx, dstAddr)
		} else {
			remoteConn, err = t.vpnTCP.DialStream(dialCtx, dstAddr)
		}
		if err != nil {
			return
		}
		defer remoteConn.Close()

		var wg sync.WaitGroup
		wg.Add(2)

		// Client -> Remote (TX)
		go func() {
			defer wg.Done()
			t.copyAndCount(remoteConn, clientConn, uid, true, !bypass)
			_ = remoteConn.CloseWrite()
		}()

		// Remote -> Client (RX)
		go func() {
			defer wg.Done()
			t.copyAndCount(clientConn, remoteConn, uid, false, !bypass)
			_ = clientConn.CloseWrite()
		}()

		wg.Wait()
	}()
}

func (t *Tunnel) copyAndCount(dst io.Writer, src io.Reader, uid int32, isTx bool, viaVpn bool) {
	buf := make([]byte, 32*1024)
	for {
		n, err := src.Read(buf)
		if n > 0 {
			written, wErr := dst.Write(buf[:n])
			if written > 0 {
				if isTx {
					t.tracker.Add(uid, int64(written), 0, viaVpn)
				} else {
					t.tracker.Add(uid, 0, int64(written), viaVpn)
				}
			}
			if wErr != nil {
				return
			}
		}
		if err != nil {
			return
		}
	}
}

func (t *Tunnel) handleUDP(r *udp.ForwarderRequest) bool {
	id := r.ID()
	dstIP := id.LocalAddress.String()
	dstPort := int(id.LocalPort)
	dstAddrStr := net.JoinHostPort(dstIP, strconv.Itoa(dstPort))

	uid := t.lookupUID(17, id)
	bypass := t.router.ShouldBypass(uid)

	var wq waiter.Queue
	ep, tcpipErr := r.CreateEndpoint(&wq)
	if tcpipErr != nil {
		return false
	}

	clientConn := gonet.NewUDPConn(&wq, ep)

	go func() {
		defer clientConn.Close()

		buf := make([]byte, 65535)
		_ = clientConn.SetReadDeadline(time.Now().Add(45 * time.Second))
		n, err := clientConn.Read(buf)
		if err != nil || n <= 0 {
			return
		}

		// DNS Ad-Blocker interception on port 53
		if dstPort == 53 {
			if blockedResp, blocked := t.adBlocker.interceptDNS(buf[:n]); blocked {
				_, _ = clientConn.Write(blockedResp)
				return
			}
		}

		t.tracker.Add(uid, int64(n), 0, !bypass)

		if bypass {
			t.relayDirectUDP(clientConn, dstAddrStr, buf[:n], uid)
			return
		}
		if t.wgTrans != nil {
			t.relayWireGuardUDP(clientConn, dstAddrStr, buf[:n], uid)
			return
		}
		t.relayOutlineUDP(clientConn, dstAddrStr, buf[:n], uid)
	}()

	return true
}

func (t *Tunnel) relayDirectUDP(clientConn *gonet.UDPConn, dstAddrStr string, firstPkt []byte, uid int32) {
	d := net.Dialer{
		Timeout: 10 * time.Second,
		Control: protectControl(t.bridge),
	}
	remote, err := d.DialContext(t.ctx, "udp", dstAddrStr)
	if err != nil {
		return
	}
	defer remote.Close()

	t.relayConnectedUDP(clientConn, remote, firstPkt, uid, false)
}

func (t *Tunnel) relayWireGuardUDP(clientConn *gonet.UDPConn, dstAddrStr string, firstPkt []byte, uid int32) {
	remote, err := t.wgTrans.DialUDP(t.ctx, dstAddrStr)
	if err != nil {
		return
	}
	defer remote.Close()

	t.relayConnectedUDP(clientConn, remote, firstPkt, uid, true)
}

func (t *Tunnel) relayConnectedUDP(clientConn *gonet.UDPConn, remote net.Conn, firstPkt []byte, uid int32, viaVpn bool) {
	if _, err := remote.Write(firstPkt); err != nil {
		return
	}

	done := make(chan struct{})
	go func() {
		defer close(done)
		rbuf := make([]byte, 65535)
		for {
			_ = remote.SetReadDeadline(time.Now().Add(45 * time.Second))
			rn, rerr := remote.Read(rbuf)
			if rerr != nil || rn <= 0 {
				return
			}
			t.tracker.Add(uid, 0, int64(rn), viaVpn)
			if _, werr := clientConn.Write(rbuf[:rn]); werr != nil {
				return
			}
		}
	}()

	cbuf := make([]byte, 65535)
	for {
		_ = clientConn.SetReadDeadline(time.Now().Add(45 * time.Second))
		cn, cerr := clientConn.Read(cbuf)
		if cerr != nil || cn <= 0 {
			break
		}
		t.tracker.Add(uid, int64(cn), 0, viaVpn)
		if _, werr := remote.Write(cbuf[:cn]); werr != nil {
			break
		}
	}
	_ = remote.Close()
	<-done
}

func (t *Tunnel) relayOutlineUDP(clientConn *gonet.UDPConn, dstAddrStr string, firstPkt []byte, uid int32) {
	remotePktConn, err := t.ssUDP.ListenPacket(t.ctx)
	if err != nil {
		return
	}
	defer remotePktConn.Close()

	dstUDPAddr, err := net.ResolveUDPAddr("udp", dstAddrStr)
	if err != nil {
		return
	}

	if _, err := remotePktConn.WriteTo(firstPkt, dstUDPAddr); err != nil {
		return
	}

	done := make(chan struct{})
	go func() {
		defer close(done)
		rbuf := make([]byte, 65535)
		for {
			_ = remotePktConn.SetReadDeadline(time.Now().Add(45 * time.Second))
			rn, _, rerr := remotePktConn.ReadFrom(rbuf)
			if rerr != nil || rn <= 0 {
				return
			}
			t.tracker.Add(uid, 0, int64(rn), true)
			if _, werr := clientConn.Write(rbuf[:rn]); werr != nil {
				return
			}
		}
	}()

	cbuf := make([]byte, 65535)
	for {
		_ = clientConn.SetReadDeadline(time.Now().Add(45 * time.Second))
		cn, cerr := clientConn.Read(cbuf)
		if cerr != nil || cn <= 0 {
			break
		}
		t.tracker.Add(uid, int64(cn), 0, true)
		if _, werr := remotePktConn.WriteTo(cbuf[:cn], dstUDPAddr); werr != nil {
			break
		}
	}
	_ = remotePktConn.Close()
	<-done
}
