//go:build gr_integration

package main

import (
	"context"
	"encoding/binary"
	"io"
	"net"
	"net/http/httptest"
	"net/netip"
	"os"
	"slices"
	"testing"
	"time"

	"tailscale.com/envknob"
	"tailscale.com/ipn/store/mem"
	"tailscale.com/logtail"
	"tailscale.com/net/netns"
	"tailscale.com/tailcfg"
	"tailscale.com/tsnet"
	"tailscale.com/tstest/integration"
	"tailscale.com/tstest/integration/testcontrol"
)

// Two temporary, real tsnet stacks with local coordination, DERP and STUN.
// Never open an account, system VPN, public listener or persistent identity.
func TestPrivateTransport(t *testing.T) {
	envknob.SetNoLogsNoSupport()
	logtail.Disable()
	netns.SetEnabled(false)
	defer netns.SetEnabled(true)
	for _, k := range []string{"TS_AUTHKEY", "TS_AUTH_KEY", "TS_CLIENT_ID", "TS_CLIENT_SECRET", "TS_ID_TOKEN", "TS_CONTROL_URL", "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY"} {
		t.Setenv(k, "")
	}
	control := &testcontrol.Server{
		DERPMap:   integration.RunDERPAndSTUN(t, privateLog, "127.0.0.1"),
		DNSConfig: &tailcfg.DNSConfig{Proxied: true}, MagicDNSDomain: "fixture.example",
		// This controller doesn't track MapResponse presence by default.
		// Both ephemeral endpoints stay online for the entire exercise.
		AllOnline: true, AllNodesSameUser: true, Logf: privateLog,
	}
	control.HTTPTestServer = httptest.NewServer(control)
	defer control.HTTPTestServer.Close()
	ctx, cancel := context.WithTimeout(t.Context(), 40*time.Second)
	defer cancel()
	start := func(name string) (*tsnet.Server, netip.Addr) {
		s := &tsnet.Server{Dir: t.TempDir(), ControlURL: control.HTTPTestServer.URL, Hostname: name, Store: new(mem.Store), Ephemeral: true, Logf: privateLog, UserLogf: privateLog}
		t.Cleanup(func() { s.Close() })
		st, e := s.Up(ctx)
		if e != nil {
			t.Fatal(e)
		}
		for _, ip := range st.TailscaleIPs {
			if tail.Contains(ip) {
				return s, ip
			}
		}
		t.Fatal("no tailnet IP")
		return nil, netip.Addr{}
	}
	host, dst := start("host")
	defer host.Close()
	// Limit just the in-process, ephemeral nodes. The installed service and
	// the machine's firewall, network settings and credentials stay untouched.
	host.Sys().MagicSock.Get().SetOnlyTCP443(true)
	pad, src := start("tablet")
	defer pad.Close()
	pad.Sys().MagicSock.Get().SetOnlyTCP443(true)
	client, e := pad.LocalClient()
	if e != nil {
		t.Fatal(e)
	}
	n := newNode()
	defer n.cancel()
	n.server = pad
	n.dialTCP = pad.Sys().Dialer.Get().NetstackDialTCP
	n.dialUDP = pad.Sys().Dialer.Get().NetstackDialUDP
	for ctx.Err() == nil {
		st, e := client.Status(ctx)
		if e != nil {
			t.Fatal(e)
		}
		n.refresh(st, time.Now())
		if n.allowed(dst.String()) {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	if !n.register(dst.String(), 47989) || !n.beginMedia(dst.String(), 48010) {
		t.Fatal("peer missing")
	}
	tcp, e := host.Listen("tcp4", net.JoinHostPort(dst.String(), "17881"))
	if e != nil {
		t.Fatal(e)
	}
	defer tcp.Close()
	go func() {
		c, e := tcp.Accept()
		if e != nil {
			return
		}
		defer c.Close()
		if ip, _, _ := net.SplitHostPort(c.RemoteAddr().String()); ip != src.String() {
			return
		}
		buf := make([]byte, 4)
		if _, e := io.ReadFull(c, buf); e == nil {
			c.Write(buf)
		}
	}()
	c, e := n.proxyDial(ctx, "tcp", net.JoinHostPort(dst.String(), "17881"))
	if e != nil {
		t.Fatal(e)
	}
	buf := make([]byte, 4)
	c.SetDeadline(time.Now().Add(8 * time.Second))
	defer c.Close()
	if _, e = c.Write([]byte("sync")); e != nil {
		t.Fatal(e)
	}
	if _, e = io.ReadFull(c, buf); e != nil || string(buf) != "sync" {
		t.Fatal("missing authenticated source TCP", e)
	}
	awaitRoute := func(want string) {
		t.Helper()
		got := ""
		lastFlags := [5]bool{}
		for deadline := time.Now().Add(8 * time.Second); time.Now().Before(deadline); {
			st, err := client.Status(ctx)
			if err != nil {
				t.Fatal(err)
			}
			n.refresh(st, time.Now())
			for _, peer := range st.Peer {
				flags := [5]bool{peer.Online, peer.Active, peer.Relay != "", peer.CurAddr != "", peer.RxBytes > 0}
				if flags != lastFlags {
					t.Log("peer online, active, derp, direct, traffic", flags)
					lastFlags = flags
				}
			}
			n.mu.RLock()
			got = n.peers[dst.String()]
			n.mu.RUnlock()
			if got == want {
				t.Log("observed route", got)
				return
			}
			time.Sleep(150 * time.Millisecond)
		}
		t.Fatalf("wanted %q, last observed route %q", want, got)
	}
	awaitRoute("derp")
	udp, e := host.ListenPacket("udp4", net.JoinHostPort(dst.String(), "47998"))
	if e != nil {
		t.Fatal(e)
	}
	defer udp.Close()
	endpoint := make(chan net.Addr, 1)
	go func() {
		packet := make([]byte, 2000)
		first := true
		for {
			size, from, err := udp.ReadFrom(packet)
			if err != nil {
				return
			}
			if ip, _, _ := net.SplitHostPort(from.String()); ip == src.String() {
				if first {
					endpoint <- from
					first = false
				}
				_, _ = udp.WriteTo(packet[:size], from)
			}
		}
	}()
	app, e := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if e != nil {
		t.Fatal(e)
	}
	defer app.Close()
	p := n.mediaPort(47998, app.LocalAddr().(*net.UDPAddr).Port)
	if p == 0 {
		t.Fatal("UDP media port")
	}
	remote := &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: p}
	packet := make([]byte, 1024)
	app.SetDeadline(time.Now().Add(12 * time.Second))
	startTime := time.Now()
	for i := 0; i < 1000; i++ {
		if i == 100 {
			host.Sys().MagicSock.Get().SetOnlyTCP443(false)
			pad.Sys().MagicSock.Get().SetOnlyTCP443(false)
			n.probe(dst.String())
			awaitRoute("direct")
		}
		packet[0], packet[1] = byte(i), byte(i>>8)
		if _, e = app.WriteToUDP(packet, remote); e != nil {
			t.Fatal(e)
		}
		n, from, e := app.ReadFromUDP(packet)
		if e != nil || n != 1024 || from.Port != p || packet[0] != byte(i) || packet[1] != byte(i>>8) {
			t.Fatal("UDP loss or wrong endpoint", i, e)
		}
	}
	t.Logf("PASS 2 tsnet nodes, source-bound TCP + 1000 encrypted UDP round trips of 1024 bytes in %s", time.Since(startTime))
	if os.Getenv("GR_PRIVATE_MEDIA") == "1" {
		n.endMedia()
		t.Run("DesktopMedia", func(t *testing.T) {
			testDesktopMedia(t, n, host, dst, src)
		})
		return
	}
	t.Run("VideoBursts", func(t *testing.T) {
		testVideoBursts(t, udp, <-endpoint, app, p)
	})
}

// Use a real tsnet sender and the exact source-bound media bridge used by the
// tablet. This measures application payload delivery, not encoded video FPS.
func testVideoBursts(t *testing.T, host net.PacketConn, dst net.Addr, app *net.UDPConn, port int) {
	const fps, seconds, perFrame, bytes = 60, 15, 80, 1040
	const packets = fps * seconds * perFrame
	if err := app.SetReadBuffer(1024 * 1024); err != nil {
		t.Fatal(err)
	}
	begin := time.Now()
	until := begin.Add((seconds + 2) * time.Second)
	app.SetDeadline(until)
	host.SetWriteDeadline(until)
	sent := make(chan error, 1)
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	go func() {
		var b [bytes]byte
		for frame := 0; frame < seconds*fps; frame++ {
			select {
			case <-ctx.Done():
				return
			case <-time.After(time.Until(begin.Add(time.Duration(frame) * time.Second / fps))):
			}
			binary.BigEndian.PutUint64(b[4:12], uint64(time.Since(begin)))
			for i := 0; i < perFrame; i++ {
				binary.BigEndian.PutUint32(b[:4], uint32(frame*perFrame+i))
				if n, err := host.WriteTo(b[:], dst); err != nil || n != len(b) {
					if err == nil {
						err = io.ErrShortWrite
					}
					sent <- err
					return
				}
			}
		}
		sent <- nil
	}()
	var b [bytes + 1]byte
	seen := make([]bool, packets)
	latency := make([]time.Duration, 0, packets)
	var elapsed time.Duration
	reordered, highest := 0, -1
	for len(latency) < packets {
		n, from, err := app.ReadFromUDP(b[:])
		if e, ok := err.(net.Error); ok && e.Timeout() {
			break
		}
		if err != nil || n != bytes || !from.IP.IsLoopback() || from.Port != port {
			t.Fatal("invalid source or packet", err)
		}
		seq := int(binary.BigEndian.Uint32(b[:4]))
		if seq >= packets || seen[seq] {
			t.Fatal("invalid or duplicate sequence", seq)
		}
		if seq < highest {
			reordered++
		}
		highest = max(highest, seq)
		seen[seq] = true
		elapsed = time.Since(begin)
		latency = append(latency, elapsed-time.Duration(binary.BigEndian.Uint64(b[4:12])))
	}
	select {
	case err := <-sent:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(time.Second):
		t.Fatal("sender stalled")
	}
	slices.Sort(latency)
	if len(latency) == 0 {
		t.Fatal("no media traffic")
	}
	delivered := len(latency)
	t.Logf("%d/%d packets, %.3f%% loss, %d reordered, %.2f Mbps delivered, p95 burst-to-packet %s",
		delivered, packets, float64(packets-delivered)*100/packets, reordered,
		float64(delivered*bytes*8)/max(elapsed.Seconds(), float64(seconds))/1e6, latency[95*delivered/100])
	if delivered < packets*98/100 || elapsed > (seconds+1)*time.Second {
		t.Error("local encrypted video delivery below target")
	}
}
