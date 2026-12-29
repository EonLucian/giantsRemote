package main

import (
	"bytes"
	"context"
	"io"
	"net"
	"net/netip"
	"strings"
	"syscall"
	"testing"
	"time"

	"golang.org/x/net/proxy"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/types/key"
)

const fixtureIP = "100.64.9.3"

func fixture(t *testing.T) *node {
	t.Helper()
	n := newNode()
	t.Cleanup(n.cancel)
	ps := &ipnstate.PeerStatus{ID: "peer", UserID: 7, Online: true, Active: true, CurAddr: "private-ep", Relay: "private-region",
		TailscaleIPs: []netip.Addr{netip.MustParseAddr(fixtureIP), netip.MustParseAddr("fd7a::2")}}
	n.refresh(&ipnstate.Status{BackendState: "Running", Self: &ipnstate.PeerStatus{ID: "self", UserID: 7}, CurrentTailnet: &ipnstate.TailnetStatus{MagicDNSSuffix: "example.ts.net"}, TailscaleIPs: []netip.Addr{netip.MustParseAddr("100.64.9.2")},
		Peer: map[key.NodePublic]*ipnstate.PeerStatus{{}: ps}}, time.Now())
	if !n.register(fixtureIP, 48089) {
		t.Fatal("valid host was rejected")
	}
	return n
}
func TestScope(t *testing.T) {
	n := fixture(t)
	if n.peers[fixtureIP] != "direct" || strings.Contains(n.stateJSON(false), "private-") || len(n.peers) != 1 {
		t.Fatal("path privacy")
	}
	if n.register("127.0.0.1", 48089) || n.register("100.64.9.4", 48089) || n.register(fixtureIP, 65535) {
		t.Fatal("outside peer policy")
	}
	for _, url := range []string{"http://login.tailscale.com/a/12345678", "https://login.tailscale.com.test/a/12345678", "https://other@login.tailscale.com/a/12345678", "https://login.tailscale.com/a/12345678?x=1"} {
		if validLogin(url) {
			t.Fatal("untrusted URL")
		}
	}
	if n.beginMedia(fixtureIP, 48010) || !n.beginMedia(fixtureIP, 48110) {
		t.Fatal("port mapping")
	}
	if n.mediaPort(48200, 60001) != 0 || n.mediaPort(48099, 1) != 0 {
		t.Fatal("unexpected datagram listener")
	}
	n.endMedia()
	n.polled = time.Now().Add(-30 * time.Second)
	if n.allowed(fixtureIP) {
		t.Fatal("stale status")
	}
	n.refresh(&ipnstate.Status{BackendState: "NeedsLogin", AuthURL: "https://login.tailscale.com/a/12345678"}, time.Now())
	if !strings.Contains(n.stateJSON(true), "12345678") || strings.Contains(n.stateJSON(false), "12345678") || n.allowed(fixtureIP) {
		t.Fatal("login isolation")
	}
}
func TestAuthenticatedProxy(t *testing.T) {
	n := fixture(t)
	dst, e := net.Listen("tcp4", "127.0.0.1:0")
	if e != nil {
		t.Fatal(e)
	}
	defer dst.Close()
	go func() {
		c, e := dst.Accept()
		if e == nil {
			defer c.Close()
			_, _ = io.Copy(c, c)
		}
	}()
	n.dialTCP = func(ctx context.Context, ap netip.AddrPort) (net.Conn, error) {
		if ap.String() != fixtureIP+":17881" {
			return nil, denied
		}
		return (&net.Dialer{}).DialContext(ctx, "tcp4", dst.Addr().String())
	}
	for _, target := range []string{"example.test:17881", "100.64.9.4:17881", "127.0.0.1:17881", fixtureIP + ":48090", fixtureIP + ":48110", fixtureIP + ":443"} {
		if _, e := n.proxyDial(t.Context(), "tcp", target); e == nil {
			t.Fatal("unexpected destination")
		}
	}
	l, e := net.Listen("tcp4", "127.0.0.1:0")
	if e != nil {
		t.Fatal(e)
	}
	defer l.Close()
	n.password = "temporary-fixture"
	n.proxyPort = l.Addr().(*net.TCPAddr).Port
	s := n.proxyServer()
	go s.Serve(l)
	for _, pw := range []string{"invalid", "temporary-fixture"} {
		d, e := proxy.SOCKS5("tcp", l.Addr().String(), &proxy.Auth{User: "giants", Password: pw}, &net.Dialer{Timeout: 2 * time.Second})
		if e != nil {
			t.Fatal(e)
		}
		c, e := d.Dial("tcp", fixtureIP+":17881")
		if pw == "invalid" {
			if e == nil {
				t.Fatal("wrong proxy credential accepted")
			}
			continue
		}
		if e != nil {
			t.Fatal(e)
		}
		defer c.Close()
		c.SetDeadline(time.Now().Add(3 * time.Second))
		if _, e = c.Write([]byte("app")); e != nil {
			t.Fatal(e)
		}
		b := make([]byte, 3)
		if _, e = io.ReadFull(c, b); e != nil || string(b) != "app" {
			t.Fatal("proxy round trip", e)
		}
		n.cancel()
		if _, e = c.Read(b); e == nil {
			t.Fatal("connection survived shutdown")
		}
	}
}

func TestDatagramPressure(t *testing.T) {
	for _, err := range []error{syscall.ENOBUFS, syscall.EAGAIN, syscall.EINTR} {
		wrapped := &net.OpError{Op: "write", Net: "udp", Err: err}
		if !dropOnPressure(wrapped, 0) || !dropOnPressure(wrapped, 15) || dropOnPressure(wrapped, 16) {
			t.Fatal("unbounded or missing UDP pressure handling")
		}
	}
	if dropOnPressure(nil, 0) || dropOnPressure(net.ErrClosed, 0) || dropOnPressure(syscall.EPERM, 0) {
		t.Fatal("terminal error suppressed")
	}
}

func TestMedia(t *testing.T) {
	n := fixture(t)
	n.dialTCP = func(ctx context.Context, dst netip.AddrPort) (net.Conn, error) {
		if dst.String() != fixtureIP+":48110" {
			return nil, denied
		}
		a, b := net.Pipe()
		go func() {
			defer b.Close()
			buf := make([]byte, 8)
			if _, e := io.ReadFull(b, buf); e == nil {
				b.Write(buf)
			}
		}()
		return a, nil
	}
	echo, e := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if e != nil {
		t.Fatal(e)
	}
	defer echo.Close()
	go func() {
		buf := make([]byte, 65535)
		for {
			n, a, e := echo.ReadFromUDP(buf)
			if e != nil {
				return
			}
			echo.WriteToUDP(buf[:n], a)
		}
	}()
	n.dialUDP = func(ctx context.Context, dst netip.AddrPort) (net.Conn, error) {
		return net.DialUDP("udp4", nil, echo.LocalAddr().(*net.UDPAddr))
	}
	if !n.beginMedia(fixtureIP, 48110) {
		t.Fatal("begin")
	}
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	if e := n.rtsp(a); e != nil {
		t.Fatal(e)
	}
	b.SetDeadline(time.Now().Add(2 * time.Second))
	if _, e := b.Write([]byte("rtsp1234")); e != nil {
		t.Fatal(e)
	}
	data, e := io.ReadAll(b)
	if e != nil || string(data) != "rtsp1234" {
		t.Fatal("RTSP", e)
	}
	for _, port := range []int{48098, 48099, 48100} {
		local, e := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
		if e != nil {
			t.Fatal(e)
		}
		defer local.Close()
		p := n.mediaPort(port, local.LocalAddr().(*net.UDPAddr).Port)
		if p == 0 || n.mediaPort(port, 61234) != 0 {
			t.Fatal("missing or duplicate RTP route")
		}
		addr := &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: p}
		local.SetDeadline(time.Now().Add(4 * time.Second))
		for _, size := range []int{4, 512, 1024, 1200, 1450, 4072} {
			packet := bytes.Repeat([]byte{byte(size + port)}, size)
			if _, e := local.WriteToUDP(packet, addr); e != nil {
				t.Fatal(e)
			}
			buf := make([]byte, 8192)
			read, from, e := local.ReadFromUDP(buf)
			if e != nil || from.Port != p || !bytes.Equal(buf[:read], packet) {
				t.Fatal("datagram mutation", e)
			}
		}
	}
	n.endMedia()
	if n.mediaPort(48098, 60101) != 0 {
		t.Fatal("route survived stop")
	}
}

func TestRejectOtherOwners(t *testing.T) {
	self := &ipnstate.PeerStatus{ID: "me", UserID: 7}
	for _, p := range []*ipnstate.PeerStatus{nil, self, {ID: "user2", UserID: 8}, {ID: "old", UserID: 7, Expired: true}, {ID: "shared", UserID: 7, AltSharerUserID: 8}, {ID: "nouser"}} {
		if ownedPeer(self, p) {
			t.Fatal("unauthorized owner")
		}
	}
	if ownerName(&ipnstate.Status{BackendState: "Running", Self: self}) != "" {
		t.Fatal("missing tailnet")
	}
}
