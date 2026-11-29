package outlineengine

import (
	"encoding/json"
	"testing"

	"golang.org/x/net/dns/dnsmessage"
)

func TestAdBlockerMatchingAndDNSIntercept(t *testing.T) {
	ab := NewAdBlocker(true, "# comment\n0.0.0.0 doubleclick.net\npagead2.googlesyndication.com\n")

	if !ab.IsBlocked("doubleclick.net") {
		t.Fatal("expected exact domain to be blocked")
	}
	if !ab.IsBlocked("ads.g.doubleclick.net.") {
		t.Fatal("expected subdomain with trailing dot to be blocked")
	}
	if ab.IsBlocked("example.com") {
		t.Fatal("expected benign domain not to be blocked")
	}

	// Build a real DNS A query for ads.doubleclick.net.
	qName := dnsmessage.MustNewName("ads.doubleclick.net.")
	b := dnsmessage.NewBuilder(nil, dnsmessage.Header{ID: 4242, RecursionDesired: true})
	_ = b.StartQuestions()
	_ = b.Question(dnsmessage.Question{
		Name:  qName,
		Type:  dnsmessage.TypeA,
		Class: dnsmessage.ClassINET,
	})
	queryBytes, err := b.Finish()
	if err != nil {
		t.Fatalf("build query: %v", err)
	}

	resp, blocked := ab.interceptDNS(queryBytes)
	if !blocked || len(resp) == 0 {
		t.Fatal("expected DNS query to be intercepted")
	}
	if ab.BlockedCount() != 1 {
		t.Fatalf("expected blocked count 1, got %d", ab.BlockedCount())
	}

	var p dnsmessage.Parser
	hdr, err := p.Start(resp)
	if err != nil {
		t.Fatalf("parse response: %v", err)
	}
	if hdr.ID != 4242 || !hdr.Response {
		t.Fatalf("unexpected response header: %+v", hdr)
	}
	_, _ = p.AllQuestions()
	answers, err := p.AllAnswers()
	if err != nil || len(answers) != 1 {
		t.Fatalf("expected 1 answer, got %d (err=%v)", len(answers), err)
	}
	aRec, ok := answers[0].Body.(*dnsmessage.AResource)
	if !ok || aRec.A != [4]byte{0, 0, 0, 0} {
		t.Fatalf("expected 0.0.0.0 A record, got %+v", answers[0].Body)
	}

	// Live toggle off without reconnect
	ab.SetEnabled(false)
	if _, stillBlocked := ab.interceptDNS(queryBytes); stillBlocked {
		t.Fatal("expected interception disabled after SetEnabled(false)")
	}
}

func TestSplitRouterDynamicUpdate(t *testing.T) {
	r := NewSplitRouter(SplitModeAllApps, "")
	if r.ShouldBypass(10100) {
		t.Fatal("mode all apps should not bypass")
	}

	// Live switch to Bypass Selected
	r.UpdateRules(SplitModeBypassSelected, "10100,10200")
	if !r.ShouldBypass(10100) {
		t.Fatal("expected UID 10100 to bypass")
	}
	if r.ShouldBypass(10300) {
		t.Fatal("expected UID 10300 to stay in VPN")
	}

	// Live switch to Only Selected
	r.UpdateRules(SplitModeOnlySelected, "10300")
	if !r.ShouldBypass(10100) {
		t.Fatal("expected UID 10100 to bypass in OnlySelected mode")
	}
	if r.ShouldBypass(10300) {
		t.Fatal("expected UID 10300 to use VPN in OnlySelected mode")
	}
}

func TestTrafficTrackerSnapshot(t *testing.T) {
	tr := NewTrafficTracker()
	tr.Add(10100, 1200, 3400, true)
	tr.Add(10200, 500, 800, false)

	raw := tr.SnapshotJSON(7)
	var snap statsSnapshotDTO
	if err := json.Unmarshal([]byte(raw), &snap); err != nil {
		t.Fatalf("unmarshal stats: %v", err)
	}
	if snap.VpnTx != 1200 || snap.VpnRx != 3400 || snap.DirectTx != 500 || snap.DirectRx != 800 || snap.BlockedAds != 7 {
		t.Fatalf("unexpected totals: %+v", snap)
	}
	if snap.Apps["10100"].Tx != 1200 || snap.Apps["10100"].Rx != 3400 {
		t.Fatalf("unexpected app 10100 stats: %+v", snap.Apps["10100"])
	}
}

func TestWireGuardKeyDecodeAndBatchVerifierFiltersDead(t *testing.T) {
	// 32 zero bytes in standard base64
	zeroB64 := "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
	hexKey, err := wgBase64ToHex(zeroB64)
	if err != nil {
		t.Fatalf("wgBase64ToHex failed: %v", err)
	}
	if len(hexKey) != 64 {
		t.Fatalf("expected 64 hex chars, got %d", len(hexKey))
	}

	// Dead/unreachable server must be filtered out by VerifyOutlineBatchJSON
	cands := `[{"id":"dead1","host":"127.0.0.1","port":1,"cipher":"chacha20-ietf-poly1305","password":"test","prefix":""}]`
	res := VerifyOutlineBatchJSON(cands, 400, 2)
	if res != "[]" {
		t.Fatalf("expected dead server to be filtered out, got %s", res)
	}
}

