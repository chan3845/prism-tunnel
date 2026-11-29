package outlineengine

import (
	"net"
	"strings"
	"sync"
	"sync/atomic"

	"golang.org/x/net/dns/dnsmessage"
)

// AdBlocker performs fast in-tunnel DNS sinkholing without requiring VPN reconnects.
type AdBlocker struct {
	enabled      atomic.Bool
	blockedCount atomic.Int64

	mu      sync.RWMutex
	domains map[string]struct{}
}

func NewAdBlocker(enabled bool, rawDomains string) *AdBlocker {
	ab := &AdBlocker{
		domains: make(map[string]struct{}),
	}
	ab.enabled.Store(enabled)
	if rawDomains != "" {
		ab.LoadDomains(rawDomains)
	}
	return ab
}

func (a *AdBlocker) SetEnabled(enabled bool) {
	a.enabled.Store(enabled)
}

func (a *AdBlocker) IsEnabled() bool {
	return a.enabled.Load()
}

func (a *AdBlocker) BlockedCount() int64 {
	return a.blockedCount.Load()
}

// LoadDomains parses newline-separated domain names or hosts-file entries.
func (a *AdBlocker) LoadDomains(raw string) int {
	next := make(map[string]struct{}, 1024)
	for _, line := range strings.Split(raw, "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "#") || strings.HasPrefix(line, "!") {
			continue
		}
		// Strip inline comments
		if idx := strings.IndexByte(line, '#'); idx >= 0 {
			line = strings.TrimSpace(line[:idx])
		}
		fields := strings.Fields(line)
		if len(fields) == 0 {
			continue
		}
		domain := fields[len(fields)-1]
		if len(fields) >= 2 && (fields[0] == "0.0.0.0" || fields[0] == "127.0.0.1" || fields[0] == "::" || fields[0] == "::1") {
			domain = fields[1]
		}
		domain = normalizeDomain(domain)
		if domain == "" || domain == "localhost" || domain == "localhost.localdomain" {
			continue
		}
		next[domain] = struct{}{}
	}

	a.mu.Lock()
	a.domains = next
	a.mu.Unlock()
	return len(next)
}

func normalizeDomain(d string) string {
	d = strings.TrimSpace(d)
	d = strings.TrimSuffix(d, ".")
	return strings.ToLower(d)
}

// IsBlocked returns true if domain or any parent suffix is in the blocklist.
func (a *AdBlocker) IsBlocked(domain string) bool {
	d := normalizeDomain(domain)
	if d == "" {
		return false
	}

	a.mu.RLock()
	defer a.mu.RUnlock()

	if len(a.domains) == 0 {
		return false
	}

	for {
		if _, ok := a.domains[d]; ok {
			return true
		}
		idx := strings.IndexByte(d, '.')
		if idx < 0 || idx+1 >= len(d) {
			return false
		}
		d = d[idx+1:]
	}
}

// interceptDNS parses a raw DNS query packet. If ad blocking is enabled and the
// queried domain is blocked, it returns a synthesized 0.0.0.0 / :: DNS response
// and true; otherwise nil, false.
func (a *AdBlocker) interceptDNS(query []byte) ([]byte, bool) {
	if !a.enabled.Load() || len(query) < 12 {
		return nil, false
	}

	var p dnsmessage.Parser
	hdr, err := p.Start(query)
	if err != nil || hdr.Response {
		return nil, false
	}

	q, err := p.Question()
	if err != nil {
		return nil, false
	}

	qname := q.Name.String()
	if !a.IsBlocked(qname) {
		return nil, false
	}

	a.blockedCount.Add(1)

	respHdr := dnsmessage.Header{
		ID:                 hdr.ID,
		Response:           true,
		RecursionDesired:   hdr.RecursionDesired,
		RecursionAvailable: true,
		RCode:              dnsmessage.RCodeSuccess,
	}

	buf := make([]byte, 0, 128)
	b := dnsmessage.NewBuilder(buf, respHdr)
	b.EnableCompression()

	if err := b.StartQuestions(); err != nil {
		return nil, false
	}
	if err := b.Question(q); err != nil {
		return nil, false
	}

	if err := b.StartAnswers(); err != nil {
		return nil, false
	}

	switch q.Type {
	case dnsmessage.TypeA:
		_ = b.AResource(
			dnsmessage.ResourceHeader{
				Name:  q.Name,
				Type:  dnsmessage.TypeA,
				Class: q.Class,
				TTL:   60,
			},
			dnsmessage.AResource{A: [4]byte{0, 0, 0, 0}},
		)
	case dnsmessage.TypeAAAA:
		var zero [16]byte
		copy(zero[:], net.IPv6zero)
		_ = b.AAAAResource(
			dnsmessage.ResourceHeader{
				Name:  q.Name,
				Type:  dnsmessage.TypeAAAA,
				Class: q.Class,
				TTL:   60,
			},
			dnsmessage.AAAAResource{AAAA: zero},
		)
	default:
		// Return empty NOERROR response for HTTPS/SVCB/TXT/etc. to cleanly suppress ads.
	}

	out, err := b.Finish()
	if err != nil {
		return nil, false
	}
	return out, true
}

