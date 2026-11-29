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

type verifiedEndpointDTO struct {
	Endpoint  string `json:"endpoint"`
	LatencyMs int    `json:"latencyMs"`
}

// VerifyWireGuardEndpointsJSON concurrently tests multiple WireGuard/WARP endpoints
// (host:port separated by commas) using real end-to-end HTTP 204 probes and returns
// ONLY the working endpoints sorted by lowest real latency.
func VerifyWireGuardEndpointsJSON(
	privateKey string,
	peerPublicKey string,
	clientIPv4 string,
	clientIPv6 string,
	endpointsCSV string,
	timeoutMs int,
) string {
	if timeoutMs <= 0 {
		timeoutMs = 5500
	}
	var endpoints []string
	for _, raw := range splitCSV(endpointsCSV) {
		if raw != "" {
			endpoints = append(endpoints, raw)
		}
	}
	if len(endpoints) == 0 {
		return "[]"
	}

	var mu sync.Mutex
	var wg sync.WaitGroup
	usable := make([]verifiedEndpointDTO, 0, len(endpoints))

	for _, ep := range endpoints {
		e := ep
		wg.Add(1)
		go func() {
			defer wg.Done()
			ms := VerifyWireGuardServer(privateKey, peerPublicKey, e, clientIPv4, clientIPv6, 1280, timeoutMs)
			if ms > 0 {
				mu.Lock()
				usable = append(usable, verifiedEndpointDTO{
					Endpoint:  e,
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

func splitCSV(s string) []string {
	var res []string
	start := 0
	for i := 0; i <= len(s); i++ {
		if i == len(s) || s[i] == ',' {
			part := trimSpace(s[start:i])
			if part != "" {
				res = append(res, part)
			}
			start = i + 1
		}
	}
	return res
}

func trimSpace(s string) string {
	i := 0
	for i < len(s) && (s[i] == ' ' || s[i] == '\t' || s[i] == '\r' || s[i] == '\n') {
		i++
	}
	j := len(s)
	for j > i && (s[j-1] == ' ' || s[j-1] == '\t' || s[j-1] == '\r' || s[j-1] == '\n') {
		j--
	}
	return s[i:j]
}

// FormatVerifyDebug is unused externally; keeps fmt imported cleanly if needed.
var _ = fmt.Sprintf

