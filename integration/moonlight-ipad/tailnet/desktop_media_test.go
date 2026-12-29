//go:build gr_integration

package main

import (
	"context"
	"net"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"tailscale.com/tsnet"
)

// Opt-in end-to-end Windows media check. The Java fixture owns the desktop,
// credentials and pairing. Only its video, audio and ENet ports use these two
// private nodes. Authentication and RTSP remain on the original loopback TCP
// sockets. No proxy configuration, packet logging or system VPN is involved.
func testDesktopMedia(t *testing.T, n *node, host *tsnet.Server, dst, src netip.Addr) {
	player := os.Getenv("GR_PRIVATE_MEDIA_CLIENT")
	if runtime.GOOS != "windows" || !filepath.IsAbs(player) || filepath.Base(player) != "giantsRemoteClient.exe" {
		t.Fatal("requires the isolated Windows verification client")
	}
	// Prove return traffic using a separate synthetic sender. Sunshine's
	// managed profile deliberately disables desktop sound capture.
	checkAudioDatagram(t, n, host, dst, src)
	n.endMedia()
	if !n.register(dst.String(), 54989) || !n.beginMedia(dst.String(), 55010) {
		t.Fatal("no desktop endpoint")
	}
	defer n.endMedia()
	client, err := n.server.LocalClient()
	if err != nil {
		t.Fatal(err)
	}
	var direct, relayed atomic.Int32
	var group sync.WaitGroup
	ctx, cancel := context.WithTimeout(t.Context(), 195*time.Second)
	group.Add(1)
	defer func() {
		cancel()
		group.Wait()
	}()
	go func() {
		defer group.Done()
		ticker := time.NewTicker(2 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				st, err := client.Status(ctx)
				if err != nil || st == nil {
					continue
				}
				n.refresh(st, time.Now())
				n.mu.RLock()
				path := n.peers[dst.String()]
				n.mu.RUnlock()
				switch path {
				case "direct":
					direct.Add(1)
				case "derp", "peer":
					relayed.Add(1)
				}
			}
		}
	}()
	var streams []*mediaChannel
	for _, port := range []int{54998, 54999, 55000} {
		stream := startMediaChannel(t, n, host, dst, src, port)
		defer stream.close()
		streams = append(streams, stream)
	}
	// Keep this tied to the reviewed harness and watch-only QA build. Never
	// pass through arbitrary user flags, remote addresses or control requests.
	script := filepath.Join("..", "..", "moonlight-workbench", "verification", "loopback_media.py")
	cmd := exec.CommandContext(ctx, "python", "-X", "utf8", "-B", script, player, "--clean", "--ms", "60000", "--tsnet")
	output, err := cmd.CombinedOutput()
	for _, line := range strings.Split(string(output), "\n") {
		if (strings.Contains(line, "Qt Info: Loopback ") || strings.Contains(line, "Qt Critical: Loopback ") ||
			line == "Native pairing and certificate readback passed" || strings.HasPrefix(line, "Client exit ")) && !strings.Contains(line, "://") {
			t.Log(strings.TrimSpace(line))
		}
	}
	for i, stream := range streams {
		down, up := stream.down.Load(), stream.up.Load()
		t.Logf("%s packets host to viewer=%d viewer to host=%d bytes to viewer=%d",
			[]string{"video", "control", "audio"}[i], down, up, stream.bytes.Load())
		if i == 2 {
			// Keep-alives reach the host, but real system audio must not
			// leave the managed profile (stream_audio=disabled).
			if up == 0 || down != 0 {
				t.Error("expected audio keep-alives only on the muted desktop")
			}
		} else if up == 0 || down == 0 || (i == 0 && down < 3000) {
			t.Errorf("media channel %d was not exercised in both directions", i)
		}
	}
	t.Logf("sampled paths direct=%d relay=%d", direct.Load(), relayed.Load())
	if direct.Load() == 0 || err != nil {
		t.Fatal("watch-only desktop transport check failed", err)
	}
}

func checkAudioDatagram(t *testing.T, n *node, host *tsnet.Server, dst, src netip.Addr) {
	t.Helper()
	if !n.beginMedia(dst.String(), 48010) {
		t.Fatal("no synthetic media session")
	}
	wire, err := host.ListenPacket("udp4", net.JoinHostPort(dst.String(), "48000"))
	if err != nil {
		t.Fatal(err)
	}
	defer wire.Close()
	ip := net.IPv4(127, 0, 0, 1)
	app, err := net.ListenUDP("udp4", &net.UDPAddr{IP: ip})
	if err != nil {
		t.Fatal(err)
	}
	defer app.Close()
	port := n.mediaPort(48000, app.LocalAddr().(*net.UDPAddr).Port)
	if port == 0 {
		t.Fatal("audio media port")
	}
	until := time.Now().Add(3 * time.Second)
	wire.SetDeadline(until)
	app.SetDeadline(until)
	const payload = "synthetic-audio-channel-test"
	if _, err := app.WriteToUDP([]byte(payload), &net.UDPAddr{IP: ip, Port: port}); err != nil {
		t.Fatal(err)
	}
	b := make([]byte, 512)
	count, peer, err := wire.ReadFrom(b)
	if err != nil || string(b[:count]) != payload {
		t.Fatal("missing synthetic uplink", err)
	}
	if h, _, err := net.SplitHostPort(peer.String()); err != nil || h != src.String() {
		t.Fatal("wrong audio test source")
	}
	if _, err := wire.WriteTo(b[:count], peer); err != nil {
		t.Fatal(err)
	}
	clear(b)
	count, a, err := app.ReadFromUDP(b)
	if err != nil || !a.IP.Equal(ip) || a.Port != port || string(b[:count]) != payload {
		t.Fatal("missing synthetic downlink", err)
	}
	t.Log("PASS bidirectional synthetic audio datagram on the encrypted audio channel")
}

type mediaChannel struct {
	app, service    *net.UDPConn
	wire            net.PacketConn
	down, up, bytes atomic.Uint64
	workers         sync.WaitGroup
}

func (m *mediaChannel) close() {
	m.app.Close()
	m.service.Close()
	m.wire.Close()
	m.workers.Wait()
}

func startMediaChannel(t *testing.T, n *node, host *tsnet.Server, dst, src netip.Addr, port int) *mediaChannel {
	t.Helper()
	loop := net.IPv4(127, 0, 0, 1)
	app, err := net.ListenUDP("udp4", &net.UDPAddr{IP: loop, Port: port + 1000})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { app.Close() })
	bridge := n.mediaPort(port, port+1000)
	if bridge == 0 {
		t.Fatal("tablet UDP bridge failed", port)
	}
	peer := netip.AddrPortFrom(netip.MustParseAddr("127.0.0.1"), uint16(bridge))
	wire, err := host.ListenPacket("udp4", net.JoinHostPort(dst.String(), strconv.Itoa(port)))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { wire.Close() })
	local, err := net.DialUDP("udp4", &net.UDPAddr{IP: loop}, &net.UDPAddr{IP: loop, Port: port})
	if err != nil {
		t.Fatal(err)
	}
	_ = local.SetReadBuffer(1024 * 1024)
	_ = app.SetReadBuffer(1024 * 1024)
	m := &mediaChannel{app: app, service: local, wire: wire}
	m.workers.Add(3)
	// The fixture acquires one ephemeral source port per channel. Reply only
	// to this first client. No host-facing socket is reachable off loopback.
	go func() {
		defer m.workers.Done()
		b := make([]byte, 65535)
		var viewer netip.AddrPort
		for {
			size, from, err := app.ReadFromUDPAddrPort(b)
			if err != nil {
				return
			}
			if !from.Addr().IsLoopback() || size == 0 {
				continue
			}
			if from == peer {
				if !viewer.IsValid() {
					continue
				}
				if _, e := app.WriteToUDPAddrPort(b[:size], viewer); e != nil {
					return
				}
				m.down.Add(1)
				m.bytes.Add(uint64(size))
			} else {
				if !viewer.IsValid() {
					viewer = from
				}
				if from != viewer {
					continue
				}
				if _, e := app.WriteToUDPAddrPort(b[:size], peer); e != nil {
					return
				}
			}
		}
	}()
	target := make(chan net.Addr, 1)
	go func() {
		defer m.workers.Done()
		defer close(target)
		b := make([]byte, 65535)
		var user string
		for {
			size, from, err := wire.ReadFrom(b)
			if err != nil {
				return
			}
			if size == 0 {
				continue
			}
			if user == "" {
				ip, _, e := net.SplitHostPort(from.String())
				if e != nil || ip != src.String() {
					continue
				}
				user = from.String()
				target <- from
			}
			if from.String() != user {
				continue
			}
			if _, e := local.Write(b[:size]); e != nil {
				return
			}
			m.up.Add(1)
		}
	}()
	go func() {
		defer m.workers.Done()
		address, ok := <-target
		if !ok {
			return
		}
		b := make([]byte, 65535)
		for {
			size, _, err := local.ReadFromUDP(b)
			if err != nil {
				return
			}
			if _, e := wire.WriteTo(b[:size], address); e != nil {
				return
			}
		}
	}()
	return m
}
