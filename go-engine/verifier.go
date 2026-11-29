package outlineengine

import (
	"context"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"sort"
	"sync"
	"time"
)

const (
	primaryCheckURL  = "http://connectivitycheck.gstatic.com/generate_204"
	fallbackCheckURL = "http://cp.cloudflare.com/generate_204"
)

func runHTTP204Probe(dialCtx func(ctx context.Context, network, addr string) (net.Conn, error), timeout time.Duration) int {
	httpTransport := &http.Transport{
		DialContext:           dialCtx,
		DisableKeepAlives:     true,
		ForceAttemptHTTP2:     false,
		ResponseHeaderTimeout: timeout,
	}
	defer httpTransport.CloseIdleConnections()

	client := &http.Client{
		Transport: httpTransport,
		Timeout:   timeout,
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}

	for _, url := range []string{primaryCheckURL, fallbackCheckURL} {
		start := time.Now()
		req, err := http.NewRequest("GET", url, nil)
		if err != nil {
			continue
		}
		req.Header.Set("User-Agent", "PrismTunnel/1.0")
		resp, err := client.Do(req)
		if err != nil {
			continue
		}
		_ = resp.Body.Close()
		if resp.StatusCode == http.StatusNoContent {
			elapsed := time.Since(start).Milliseconds()
			if elapsed < 1 {
				return 1
			}
			return int(elapsed)
		}
	}
	return -1
}

// VerifyOutlineServer performs a REAL end-to-end HTTP 204 connectivity test
// through the Outline/Shadowsocks server (proving valid key + real outbound internet).
// Returns real HTTP TTFB latency in ms, or -1 if unusable.
func VerifyOutlineServer(
	host string,
	port int,
	cipher string,
	password string,
	prefix string,
	timeoutMs int,
) int {
	if timeoutMs <= 0 {
		timeoutMs = 5000
	}
	ssDialer, _, _, err := newOutlineTransports(host, port, cipher, password, prefix, nil)
	if err != nil {
		return -1
	}

	timeout := time.Duration(timeoutMs) * time.Millisecond
	return runHTTP204Probe(func(ctx context.Context, network, addr string) (net.Conn, error) {
		return ssDialer.DialStream(ctx, addr)
	}, timeout)
}

// VerifyWireGuardServer performs a REAL end-to-end HTTP 204 connectivity test
// through an ephemeral userspace WireGuard tunnel. Returns latency in ms, or -1.
func VerifyWireGuardServer(
	privateKey string,
	peerPublicKey string,
	endpoint string,
	clientIPv4 string,
	clientIPv6 string,
	mtu int,
	timeoutMs int,
) int {
	if timeoutMs <= 0 {
		timeoutMs = 6000
	}
	wg, err := newWireGuardTransport(privateKey, peerPublicKey, endpoint, clientIPv4, clientIPv6, mtu, nil)
	if err != nil {
		return -1
	}
	defer wg.Close()

	timeout := time.Duration(timeoutMs) * time.Millisecond
	return runHTTP204Probe(func(ctx context.Context, network, addr string) (net.Conn, error) {
		return wg.tnet.DialContext(ctx, network, addr)
	}, timeout)
}

type outlineCandidateDTO struct {
	ID       string `json:"id"`
	Host     string `json:"host"`
	Port     int    `json:"port"`
	Cipher   string `json:"cipher"`
	Password string `json:"password"`
	Prefix   string `json:"prefix"`
}

type verifiedCandidateDTO struct {
	ID        string `json:"id"`
	LatencyMs int    `json:"latencyMs"`
}

// VerifyOutlineBatchJSON verifies a JSON array of candidate Outline/Shadowsocks nodes
// concurrently using real end-to-end HTTP 204 probes and returns ONLY the usable ones,
// sorted by lowest real latency.
func VerifyOutlineBatchJSON(candidatesJSON string, timeoutMs int, maxConcurrency int) string {
	var candidates []outlineCandidateDTO
	if err := json.Unmarshal([]byte(candidatesJSON), &candidates); err != nil || len(candidates) == 0 {
		return "[]"
	}
	if timeoutMs <= 0 {
		timeoutMs = 4500
	}
	if maxConcurrency <= 0 {
		maxConcurrency = 16
	}
	if maxConcurrency > 32 {
		maxConcurrency = 32
	}

	sem := make(chan struct{}, maxConcurrency)
	var mu sync.Mutex
	var wg sync.WaitGroup
	usable := make([]verifiedCandidateDTO, 0)

	for _, cand := range candidates {
		c := cand
		wg.Add(1)
		sem <- struct{}{}
		go func() {
			defer wg.Done()
			defer func() { <-sem }()
			ms := VerifyOutlineServer(c.Host, c.Port, c.Cipher, c.Password, c.Prefix, timeoutMs)
			if ms > 0 {
				mu.Lock()
				usable = append(usable, verifiedCandidateDTO{
					ID:        c.ID,
					LatencyMs: ms,
				})
				mu.Unlock()
			}
		}()
	}

	wg.Wait()

	sort.Slice(usable, func(i, j int) bool {
		return usable[i].LatencyMs < usable[j].LatencyMs
	})

	out, err := json.Marshal(usable)
	if err != nil {
		return "[]"
	}
	return string(out)
}

// FormatVerifyDebug is unused externally; keeps fmt imported cleanly if needed.
var _ = fmt.Sprintf

