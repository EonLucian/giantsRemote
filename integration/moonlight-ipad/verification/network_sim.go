//go:build ios && cgo && gr_simulator

// iPad Simulator only. Runs the actual c-archive bridge with in-memory peers.
// No login, system VPN, persistent state, remote server or external traffic.
package main

import "C"
import (
	"bufio"
	"context"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"strings"
	"time"
)

type fixtureConn struct{ net.Conn }

func (c fixtureConn) LocalAddr() net.Addr {
	return &net.TCPAddr{IP: net.ParseIP("100.64.9.1"), Port: 49155}
}

func fixtureDial(_ context.Context, ap netip.AddrPort) (net.Conn, error) {
	if ap.Addr().String() != "100.64.9.2" {
		return nil, denied
	}
	a, b := net.Pipe()
	go func() {
		defer b.Close()
		_ = b.SetDeadline(time.Now().Add(15 * time.Second))
		switch ap.Port() {
		case 17881:
			req, e := http.ReadRequest(bufio.NewReader(b))
			if e != nil || req.Host != "100.64.9.2:17881" {
				return
			}
			if req.Method == "POST" && req.URL.Path == "/v1/tail-login" {
				nonce := req.Header.Get("X-GR-Tailscale")
				if len(nonce) != 36 {
					return
				}
				data, _ := json.Marshal(map[string]string{"nonce": nonce, "source": "100.64.9.1", "target": "100.64.9.2",
					"name": "ts-" + strings.Repeat("a", 64), "key": base64.StdEncoding.EncodeToString(make([]byte, 32))})
				fmt.Fprintf(b, "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: %d\r\nConnection: close\r\n\r\n", len(data))
				b.Write(data)
				return
			}
			if req.Method != "GET" || req.URL.Path != "/gr-simulator-only" {
				return
			}
			req.Body.Close()
			io.WriteString(b, "HTTP/1.1 200 OK\r\nContent-Length: 7\r\nConnection: close\r\n\r\nGR-http")
		case 48010, 47998, 47999, 48000:
			io.Copy(b, b)
		}
	}()
	return fixtureConn{a}, nil
}

//export GRStartSimulation
func GRStartSimulation() C.int {
	instance.Lock()
	defer instance.Unlock()
	if instance.active != nil {
		return 0
	}
	l, e := net.Listen("tcp4", "127.0.0.1:0")
	if e != nil {
		return 0
	}
	n := newNode()
	n.owner = "ts-" + strings.Repeat("a", 64)
	n.state, n.local, n.polled = "running", "100.64.9.1", time.Now()
	n.peers = map[string]string{"100.64.9.2": "direct"}
	n.online = []string{"100.64.9.2"}
	n.dialTCP, n.dialUDP = fixtureDial, fixtureDial
	n.proxyPort = l.Addr().(*net.TCPAddr).Port
	key := make([]byte, 32)
	rand.Read(key)
	n.password = hex.EncodeToString(key)
	instance.active = n
	go func() {
		context.AfterFunc(n.ctx, func() { l.Close() })
		_ = n.proxyServer().Serve(l)
	}()
	return 1
}
