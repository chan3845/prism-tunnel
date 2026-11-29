package outlineengine

import (
	"encoding/json"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
)

const (
	SplitModeAllApps        int32 = 0 // Route all apps through VPN
	SplitModeBypassSelected int32 = 1 // Selected UIDs bypass VPN directly
	SplitModeOnlySelected   int32 = 2 // Only selected UIDs use VPN; others bypass
)

// SplitRouter decides per-connection whether an app UID should bypass the VPN.
// Rules can be updated live without reconnecting the VPN tunnel.
type SplitRouter struct {
	mode atomic.Int32

	mu     sync.RWMutex
	uidSet map[int32]struct{}
}

func NewSplitRouter(mode int32, uidsCSV string) *SplitRouter {
	r := &SplitRouter{
		uidSet: make(map[int32]struct{}),
	}
	r.UpdateRules(mode, uidsCSV)
	return r
}

// UpdateRules hot-reloads split tunnel mode and selected UID list.
func (r *SplitRouter) UpdateRules(mode int32, uidsCSV string) {
	next := make(map[int32]struct{})
	for _, part := range strings.Split(uidsCSV, ",") {
		part = strings.TrimSpace(part)
		if part == "" {
			continue
		}
		if v, err := strconv.ParseInt(part, 10, 32); err == nil && v >= 0 {
			next[int32(v)] = struct{}{}
		}
	}

	r.mu.Lock()
	r.uidSet = next
	r.mode.Store(mode)
	r.mu.Unlock()
}

// ShouldBypass returns true if traffic from uid should go directly out of the
// protected network interface instead of through the Outline Shadowsocks tunnel.
func (r *SplitRouter) ShouldBypass(uid int32) bool {
	mode := r.mode.Load()
	if mode == SplitModeAllApps {
		return false
	}
	if uid < 0 {
		// Unknown UID defaults to VPN for safety in bypass mode, or direct in only-selected mode.
		return mode == SplitModeOnlySelected
	}

	r.mu.RLock()
	_, inSet := r.uidSet[uid]
	r.mu.RUnlock()

	switch mode {
	case SplitModeBypassSelected:
		return inSet
	case SplitModeOnlySelected:
		return !inSet
	default:
		return false
	}
}

type uidCounters struct {
	tx atomic.Int64
	rx atomic.Int64
}

// TrafficTracker records real-time TX/RX bytes globally and per Android app UID.
type TrafficTracker struct {
	vpnTx    atomic.Int64
	vpnRx    atomic.Int64
	directTx atomic.Int64
	directRx atomic.Int64

	mu     sync.RWMutex
	perUid map[int32]*uidCounters
}

func NewTrafficTracker() *TrafficTracker {
	return &TrafficTracker{
		perUid: make(map[int32]*uidCounters),
	}
}

func (t *TrafficTracker) Add(uid int32, tx, rx int64, viaVpn bool) {
	if tx == 0 && rx == 0 {
		return
	}
	if viaVpn {
		if tx > 0 {
			t.vpnTx.Add(tx)
		}
		if rx > 0 {
			t.vpnRx.Add(rx)
		}
	} else {
		if tx > 0 {
			t.directTx.Add(tx)
		}
		if rx > 0 {
			t.directRx.Add(rx)
		}
	}

	if uid < 0 {
		uid = 0
	}

	t.mu.RLock()
	c, ok := t.perUid[uid]
	t.mu.RUnlock()

	if !ok {
		t.mu.Lock()
		c, ok = t.perUid[uid]
		if !ok {
			c = &uidCounters{}
			t.perUid[uid] = c
		}
		t.mu.Unlock()
	}

	if tx > 0 {
		c.tx.Add(tx)
	}
	if rx > 0 {
		c.rx.Add(rx)
	}
}

type appTrafficDTO struct {
	Tx int64 `json:"tx"`
	Rx int64 `json:"rx"`
}

type statsSnapshotDTO struct {
	VpnTx      int64                    `json:"vpnTx"`
	VpnRx      int64                    `json:"vpnRx"`
	DirectTx   int64                    `json:"directTx"`
	DirectRx   int64                    `json:"directRx"`
	BlockedAds int64                    `json:"blockedAds"`
	Apps       map[string]appTrafficDTO `json:"apps"`
}

func (t *TrafficTracker) SnapshotJSON(blockedAds int64) string {
	snap := statsSnapshotDTO{
		VpnTx:      t.vpnTx.Load(),
		VpnRx:      t.vpnRx.Load(),
		DirectTx:   t.directTx.Load(),
		DirectRx:   t.directRx.Load(),
		BlockedAds: blockedAds,
		Apps:       make(map[string]appTrafficDTO),
	}

	t.mu.RLock()
	for uid, c := range t.perUid {
		tx := c.tx.Load()
		rx := c.rx.Load()
		if tx > 0 || rx > 0 {
			snap.Apps[strconv.Itoa(int(uid))] = appTrafficDTO{Tx: tx, Rx: rx}
		}
	}
	t.mu.RUnlock()

	b, err := json.Marshal(snap)
	if err != nil {
		return "{}"
	}
	return string(b)
}

