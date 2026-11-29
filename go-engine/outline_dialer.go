package outlineengine

import (
	"context"
	"fmt"
	"net"
	"strconv"
	"syscall"
	"time"

	"golang.getoutline.org/sdk/transport"
	"golang.getoutline.org/sdk/transport/shadowsocks"
)

// protectControl creates a socket Control function that calls Android's VpnService.protect(fd)
// so outbound sockets bypass the TUN interface and never cause routing loops.
func protectControl(bridge PlatformBridge) func(network, address string, c syscall.RawConn) error {
	return func(network, address string, c syscall.RawConn) error {
		if bridge == nil {
			return nil
		}
		var protectErr error
		err := c.Control(func(fd uintptr) {
			if !bridge.Protect(int(fd)) {
				protectErr = fmt.Errorf("VpnService.protect failed for fd %d", fd)
			}
		})
		if err != nil {
			return err
		}
		return protectErr
	}
}

// protectedTCPDialer implements transport.StreamDialer using VpnService-protected sockets.
type protectedTCPDialer struct {
	dialer net.Dialer
}

func newProtectedTCPDialer(bridge PlatformBridge) *protectedTCPDialer {
	return &protectedTCPDialer{
		dialer: net.Dialer{
			Timeout:   15 * time.Second,
			KeepAlive: 30 * time.Second,
			Control:   protectControl(bridge),
		},
	}
}

func (d *protectedTCPDialer) DialStream(ctx context.Context, addr string) (transport.StreamConn, error) {
	conn, err := d.dialer.DialContext(ctx, "tcp", addr)
	if err != nil {
		return nil, err
	}
	tcpConn, ok := conn.(*net.TCPConn)
	if !ok {
		conn.Close()
		return nil, fmt.Errorf("expected *net.TCPConn, got %T", conn)
	}
	_ = tcpConn.SetNoDelay(true)
	return tcpConn, nil
}

// protectedPacketEndpoint implements transport.PacketEndpoint using VpnService-protected UDP sockets.
type protectedPacketEndpoint struct {
	serverAddr string
	bridge     PlatformBridge
}

func (e *protectedPacketEndpoint) ConnectPacket(ctx context.Context) (net.Conn, error) {
	d := net.Dialer{
		Timeout: 10 * time.Second,
		Control: protectControl(e.bridge),
	}
	return d.DialContext(ctx, "udp", e.serverAddr)
}

// newOutlineTransports builds Outline SDK Shadowsocks TCP & UDP transports plus direct protected dialers.
func newOutlineTransports(
	host string,
	port int,
	cipher string,
	password string,
	prefix string,
	bridge PlatformBridge,
) (transport.StreamDialer, transport.PacketListener, *protectedTCPDialer, error) {
	key, err := shadowsocks.NewEncryptionKey(cipher, password)
	if err != nil {
		return nil, nil, nil, fmt.Errorf("invalid shadowsocks key/cipher: %w", err)
	}

	serverAddr := net.JoinHostPort(host, strconv.Itoa(port))
	directTCP := newProtectedTCPDialer(bridge)

	streamEndpoint := &transport.StreamDialerEndpoint{
		Dialer:  directTCP,
		Address: serverAddr,
	}
	ssStreamDialer, err := shadowsocks.NewStreamDialer(streamEndpoint, key)
	if err != nil {
		return nil, nil, nil, fmt.Errorf("create shadowsocks stream dialer: %w", err)
	}
	if prefix != "" {
		ssStreamDialer.SaltGenerator = shadowsocks.NewPrefixSaltGenerator([]byte(prefix))
	}

	pktEndpoint := &protectedPacketEndpoint{
		serverAddr: serverAddr,
		bridge:     bridge,
	}
	ssPacketListener, err := shadowsocks.NewPacketListener(pktEndpoint, key)
	if err != nil {
		return nil, nil, nil, fmt.Errorf("create shadowsocks packet listener: %w", err)
	}

	return ssStreamDialer, ssPacketListener, directTCP, nil
}

// MeasureLatencyMs measures TCP handshake RTT to host:port in milliseconds.
// Returns -1 if unreachable or timed out.
func MeasureLatencyMs(host string, port int, timeoutMs int) int {
	if timeoutMs <= 0 {
		timeoutMs = 3000
	}
	addr := net.JoinHostPort(host, strconv.Itoa(port))
	start := time.Now()
	conn, err := net.DialTimeout("tcp", addr, time.Duration(timeoutMs)*time.Millisecond)
	if err != nil {
		return -1
	}
	elapsed := time.Since(start).Milliseconds()
	_ = conn.Close()
	if elapsed < 1 {
		return 1
	}
	return int(elapsed)
}

