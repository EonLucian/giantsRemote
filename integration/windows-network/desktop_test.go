//go:build gr_integration

package main

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// Real native certificate pairing, RTSP, ENet and desktop media over the
// app bridges. The address pair is fixed by testcontrol, and the player
// and host both refuse any other loopback endpoints in this test.
func checkViewer(t *testing.T, ctx context.Context, host, viewer *engine) {
	t.Helper()
	player := os.Getenv("GR_WINDOWS_MEDIA_CLIENT")
	if !filepath.IsAbs(player) || filepath.Base(player) != "giantsRemoteClient.exe" ||
		host.live.Load().IP != "100.64.0.1" || viewer.live.Load().IP != "100.64.0.2" {
		t.Fatal("wrong local fixture")
	}
	active, cancel := context.WithTimeout(ctx, 210*time.Second)
	defer cancel()
	received := map[int]*atomic.Int32{}
	for _, spec := range mediaPorts {
		// The disposable test host uses a separate port block, never the
		// production host, and never the management API at base + 1.
		port := 54989 + spec.offset
		ln, err := host.srv.Listen(spec.net+"4", endpoint("", port))
		if err != nil {
			t.Fatal(err)
		}
		defer ln.Close()
		count := new(atomic.Int32)
		received[spec.offset] = count
		gate := make(chan struct{}, 24)
		go func() {
			for {
				c, err := ln.Accept()
				if err != nil {
					return
				}
				if ipOf(c.RemoteAddr()) != viewer.live.Load().IP {
					c.Close()
					continue
				}
				select {
				case gate <- struct{}{}:
					count.Add(1)
					go func() {
						defer func() { <-gate }()
						host.forward(active, route{network: spec.net, port: port}, c)
					}()
				default:
					c.Close()
				}
			}
		}()
		if !viewer.open(active, route{ip: "100.64.0.1", network: spec.net, port: port}) {
			t.Fatal("cannot create local streaming fixture")
		}
	}
	done := make(chan struct{})
	defer func() { cancel(); <-done }()
	go func() {
		defer close(done)
		timer := time.NewTicker(2 * time.Second)
		defer timer.Stop()
		for {
			select {
			case <-active.Done():
				return
			case <-timer.C:
				for _, node := range []*engine{host, viewer} {
					client, err := node.srv.LocalClient()
					if err != nil {
						return
					}
					state, err := client.Status(active)
					if err == nil {
						node.live.Store(directory(state, node.live.Load().Proxy))
					}
				}
			}
		}
	}()
	script := filepath.Join("..", "..", "integration", "moonlight-workbench", "verification", "loopback_media.py")
	cmd := exec.CommandContext(active, "python", "-X", "utf8", "-B", script, player, "--clean", "--ms", "60000", "--windows-net")
	report, err := cmd.CombinedOutput()
	paired := false
	for _, line := range strings.Split(string(report), "\n") {
		line = strings.TrimSpace(line)
		if line == "Native pairing and certificate readback passed" {
			paired = true
		}
		if (strings.Contains(line, "Qt Info: Loopback ") || strings.Contains(line, "Qt Critical: Loopback ") ||
			strings.HasPrefix(line, "Client exit ") || line == "Native pairing and certificate readback passed") && !strings.Contains(line, "://") {
			t.Log(line)
		}
	}
	for _, offset := range []int{-5, 0, 21, 9, 10, 11} {
		connections := received[offset].Load()
		t.Logf("test host port %d: %d encrypted flows", 54989+offset, connections)
		if connections == 0 {
			t.Errorf("missing encrypted flow on test host port %d", 54989+offset)
		}
	}
	if err != nil || !paired {
		t.Fatal("encrypted app media failed", err)
	}
	t.Log("Windows relays passed: native pairing, RTSP and media")
}
