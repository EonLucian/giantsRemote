//go:build gr_integration

package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/rand"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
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

func TestAppNodeTransport(t *testing.T) {
	envknob.SetNoLogsNoSupport()
	logtail.Disable()
	netns.SetEnabled(false)
	defer netns.SetEnabled(true)
	for _, k := range []string{"TS_AUTHKEY", "TS_AUTH_KEY", "TS_CLIENT_ID", "TS_CLIENT_SECRET", "TS_ID_TOKEN", "TS_CONTROL_URL", "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY"} {
		t.Setenv(k, "")
	}
	control := &testcontrol.Server{DERPMap: integration.RunDERPAndSTUN(t, noLog, "127.0.0.1"),
		DNSConfig: &tailcfg.DNSConfig{Proxied: true}, MagicDNSDomain: "fixture.example", AllNodesSameUser: true, AllOnline: true, Logf: noLog}
	control.HTTPTestServer = httptest.NewServer(control)
	defer control.HTTPTestServer.Close()
	ctx, cancel := context.WithTimeout(t.Context(), 240*time.Second)
	defer cancel()
	newEngine := func(name string) *engine {
		var token [32]byte
		rand.Read(token[:])
		e := &engine{secret: fmt.Sprintf("%x", token[:]), ctx: ctx, srv: &tsnet.Server{Dir: t.TempDir(), ControlURL: control.HTTPTestServer.URL,
			Hostname: name, Store: new(mem.Store), Ephemeral: true, Logf: noLog, UserLogf: noLog}}
		st, err := e.srv.Up(ctx)
		if err != nil {
			t.Fatal(err)
		}
		e.live.Store(directory(st, 39001))
		e.cfg.Store(&config{})
		return e
	}
	a := newEngine("host")
	defer a.srv.Close()
	b := newEngine("client")
	defer b.srv.Close()
	refresh := func(e *engine) {
		client, _ := e.srv.LocalClient()
		st, err := client.Status(ctx)
		if err != nil {
			t.Fatal(err)
		}
		e.live.Store(directory(st, 39001))
	}
	for i := 0; i < 60; i++ {
		refresh(a)
		refresh(b)
		if len(a.live.Load().Peers) == 1 && len(b.live.Load().Peers) == 1 {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	host, client := a.live.Load().IP, b.live.Load().IP
	if host == "" || !a.allowed(client) || !b.allowed(host) || a.live.Load().Owner != b.live.Load().Owner {
		t.Fatalf("owner scope %s %s", a.live.Load().State, b.live.Load().State)
	}
	local := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("X-GR-Source") != client || r.Header.Get("X-GR-Bridge") != a.secret || r.Header.Get("X-GR-Target") != "" {
			t.Error("source binding")
			w.WriteHeader(403)
			return
		}
		w.Write([]byte("profile"))
	}))
	defer local.Close()
	a.cfg.Store(&config{API: local.Listener.Addr().(*net.TCPAddr).Port})
	remote, err := a.srv.Listen("tcp4", ":17881")
	if err != nil {
		t.Fatal(err)
	}
	defer a.api(true, remote).Close()
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer b.api(false, listener).Close()
	for _, token := range []string{"forged", b.secret} {
		req, _ := http.NewRequestWithContext(ctx, "POST", "http://"+listener.Addr().String()+"/v1/tail-login", nil)
		req.Header.Set("X-GR-Target", host)
		req.Header.Set("X-GR-Bridge", token)
		req.Header.Set("X-GR-Source", "100.64.9.1")
		res, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		body, _ := io.ReadAll(res.Body)
		res.Body.Close()
		if token != b.secret {
			if res.StatusCode != 403 {
				t.Fatal("local spoof")
			}
		} else if string(body) != "profile" {
			t.Fatal("identity", res.StatusCode)
		}
	}
	t.Log("same-owner login relayed over two private tsnet nodes, local spoof denied")
	if classpath := os.Getenv("GR_BRIDGE_CLASSES"); classpath != "" {
		refresh(a)
		refresh(b)
		verifyAccountBridge(t, ctx, a, b, listener.Addr().(*net.TCPAddr).Port, classpath)
	}
	for _, network := range []string{"tcp", "udp"} {
		refresh(a)
		refresh(b)
		var port int
		if network == "tcp" {
			l, err := net.Listen("tcp4", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			defer l.Close()
			port = l.Addr().(*net.TCPAddr).Port
			go func() {
				c, err := l.Accept()
				if err != nil {
					return
				}
				defer c.Close()
				if ipOf(c.RemoteAddr()) != alias(client) {
					return
				}
				_, _ = io.Copy(c, c)
			}()
		} else {
			l, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.ParseIP("127.0.0.1")})
			if err != nil {
				t.Fatal(err)
			}
			defer l.Close()
			port = l.LocalAddr().(*net.UDPAddr).Port
			go func() {
				buf := make([]byte, 65536)
				for {
					n, from, err := l.ReadFromUDP(buf)
					if err != nil {
						return
					}
					if from.IP.String() != alias(client) {
						continue
					}
					_, _ = l.WriteToUDP(buf[:n], from)
				}
			}()
		}
		if !a.open(ctx, route{network: network, port: port}) || !b.open(ctx, route{ip: host, network: network, port: port}) {
			t.Fatalf("relay endpoints failed for %s", network)
		}
		c, err := net.DialTimeout(network+"4", endpoint(alias(host), port), time.Second)
		if err != nil {
			t.Fatal(err)
		}
		defer c.Close()
		for i := 0; i < 12; i++ {
			payload := bytes.Repeat([]byte{byte(17 + i)}, 1100+i)
			c.SetDeadline(time.Now().Add(4 * time.Second))
			if _, err = c.Write(payload); err != nil {
				t.Fatal(err)
			}
			out := make([]byte, len(payload))
			if _, err = io.ReadFull(c, out); err != nil || !bytes.Equal(payload, out) {
				t.Fatal(network, "loopback mismatch", i, err)
			}
		}
		t.Log(network, "media path, 12 round trips")
	}
	if os.Getenv("GR_WINDOWS_MEDIA") == "1" {
		refresh(a)
		refresh(b)
		checkViewer(t, ctx, a, b)
	}
	cancel()
}

// Exercise both directions with the real Java protocol, HMAC, and
// authenticated first-pair intent over each application's actual proxy.
func verifyAccountBridge(t *testing.T, ctx context.Context, a, b *engine, outbound int, cp string) {
	t.Helper()
	back, err := b.srv.Listen("tcp4", ":17881")
	if err != nil {
		t.Fatal(err)
	}
	defer b.api(true, back).Close()
	front, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer a.api(false, front).Close()
	first, second := *a.live.Load(), *b.live.Load()
	first.Proxy = front.Addr().(*net.TCPAddr).Port
	second.Proxy = outbound
	sub, stop := context.WithTimeout(ctx, 14*time.Second)
	defer stop()
	process := exec.CommandContext(sub, "java", "-Dfile.encoding=UTF-8", "-cp", cp, "localremote.AccountBridgeFixture")
	in, err := process.StdinPipe()
	if err != nil {
		t.Fatal(err)
	}
	out, err := process.StdoutPipe()
	if err != nil {
		t.Fatal(err)
	}
	process.Stderr = os.Stderr
	if err = process.Start(); err != nil {
		t.Fatal(err)
	}
	defer in.Close()
	enc := json.NewEncoder(in)
	if enc.Encode(first) != nil || enc.Encode(second) != nil {
		t.Fatal("failed to pass test identities")
	}
	if _, err = fmt.Fprintln(in, a.secret+"\n"+b.secret); err != nil {
		t.Fatal(err)
	}
	var hostPort, clientPort int
	if _, err = fmt.Fscanln(bufio.NewReader(out), &hostPort, &clientPort); err != nil {
		t.Fatal(err)
	}
	a.cfg.Store(&config{API: hostPort})
	b.cfg.Store(&config{API: clientPort})
	if _, err = fmt.Fprintln(in, "start"); err != nil {
		t.Fatal(err)
	}
	if err = process.Wait(); err != nil {
		t.Fatal("app protocol:", err)
	}
	t.Log("two Java workbenches: bidirectional encrypted login, roster sync and pairing intents passed")
}
