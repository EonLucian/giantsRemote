package main

import (
	"context"
	"net/netip"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/types/key"
	"testing"
	"time"
)

func TestPeerScope(t *testing.T) {
	st := &ipnstate.Status{BackendState: "Running", Self: &ipnstate.PeerStatus{UserID: 1, ID: "local"},
		TailscaleIPs: []netip.Addr{netip.MustParseAddr("100.64.9.1")}, CurrentTailnet: &ipnstate.TailnetStatus{MagicDNSSuffix: "sample.test"},
		Peer: map[key.NodePublic]*ipnstate.PeerStatus{}}
	p := &ipnstate.PeerStatus{UserID: 1, ID: "remote", Online: true, TailscaleIPs: []netip.Addr{netip.MustParseAddr("100.64.9.2")}}
	st.Peer[key.NodePublic{}] = p
	e := &engine{ctx: context.Background()}
	e.live.Store(directory(st, 36001))
	if !e.allowed("100.64.9.2") || e.allowed("127.0.0.1") || alias("100.64.9.2") != "127.64.9.2" || alias("192.168.0.1") != "" {
		t.Fatal("IP scope")
	}
	e.live.Load().checked = time.Now().Add(-time.Minute)
	if e.allowed("100.64.9.2") {
		t.Fatal("stale status")
	}
	p.UserID = 2
	if len(directory(st, 36001).Peers) > 0 {
		t.Fatal("foreign user")
	}
	p.UserID = 1
	p.Expired = true
	if len(directory(st, 36001).Peers) > 0 {
		t.Fatal("expired")
	}
	if !validBase(47989) || validBase(47990) || validBase(22) {
		t.Fatal("media port scope")
	}
	for _, m := range mediaPorts {
		if m.offset == 1 {
			t.Fatal("admin port exposed")
		}
	}
}
