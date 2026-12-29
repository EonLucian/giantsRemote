package main

import (
	"context"
	"io"
	"net"
	"net/netip"
	"sync"
	"time"
)

// Only these managed Sunshine ports can be reached. In particular, base+1
// (the management service) must never be proxied. The application uses
// separate addresses for local media and remote account identities.
var mediaPorts = []struct {
	net    string
	offset int
}{
	{"tcp", -5}, {"tcp", 0}, {"tcp", 21}, {"udp", 9}, {"udp", 10}, {"udp", 11}, {"udp", 13},
}

type route struct {
	ip, network, node string
	port              int
}

func validBase(port int) bool { return port >= 47989 && port <= 48389 && (port-47989)%100 == 0 }

func (e *engine) reconcile(routes map[route]context.CancelFunc) {
	s, c := e.live.Load(), e.cfg.Load()
	wanted := map[route]bool{}
	add := func(ip, id string, base int) {
		if !validBase(base) {
			return
		}
		for _, p := range mediaPorts {
			wanted[route{ip, p.net, id, base + p.offset}] = true
		}
	}
	if s != nil && s.State == "Running" && s.Owner != "" {
		add("", s.Owner, c.Host)
		for ip, base := range c.Targets {
			if p, ok := s.Peers[ip]; ok && len(wanted) < 7*33 {
				add(ip, p.Node, base)
			}
		}
	}
	for r, cancel := range routes {
		if !wanted[r] {
			cancel()
			delete(routes, r)
		}
	}
	for r := range wanted {
		if routes[r] != nil {
			continue
		}
		ctx, cancel := context.WithCancel(e.ctx)
		if e.open(ctx, r) {
			routes[r] = cancel
		} else {
			cancel()
		}
	}
}

func (e *engine) open(ctx context.Context, r route) bool {
	if r.ip != "" && r.network == "udp" {
		l, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.ParseIP(alias(r.ip)), Port: r.port})
		if err != nil {
			return false
		}
		context.AfterFunc(ctx, func() { l.Close() })
		go e.localUDP(ctx, l, r)
		return true
	}
	var ln net.Listener
	var err error
	if r.ip == "" {
		ln, err = e.srv.Listen(r.network+"4", endpoint("", r.port))
	} else {
		ln, err = net.Listen("tcp4", endpoint(alias(r.ip), r.port))
	}
	if err != nil {
		return false
	}
	context.AfterFunc(ctx, func() { ln.Close() })
	go func() {
		gate := make(chan struct{}, 24)
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			select {
			case gate <- struct{}{}:
				go func() { defer func() { <-gate }(); e.forward(ctx, r, c) }()
			default:
				c.Close()
			}
		}
	}()
	return true
}

func (e *engine) forward(ctx context.Context, r route, src net.Conn) {
	defer src.Close()
	peer := r.ip
	var dst net.Conn
	var err error
	if peer == "" {
		peer = ipOf(src.RemoteAddr())
		if !e.allowed(peer) {
			return
		}
		local := net.ParseIP(alias(peer))
		d := net.Dialer{Timeout: 3 * time.Second, LocalAddr: &net.TCPAddr{IP: local}}
		if r.network == "udp" {
			d.LocalAddr = &net.UDPAddr{IP: local}
		}
		dst, err = d.DialContext(ctx, r.network+"4", endpoint("127.0.0.1", r.port))
	} else {
		if !net.ParseIP(ipOf(src.RemoteAddr())).IsLoopback() {
			return
		}
		dst, err = e.dial(ctx, r.network, endpoint(peer, r.port))
	}
	if err != nil {
		return
	}
	defer dst.Close()
	child, stop := context.WithCancel(ctx)
	defer stop()
	cleanup := context.AfterFunc(child, func() { src.Close(); dst.Close() })
	defer cleanup()
	// Stop carrying media when the user or individual device is revoked.
	go func() {
		tick := time.NewTicker(3 * time.Second)
		defer tick.Stop()
		for {
			select {
			case <-child.Done():
				return
			case <-tick.C:
				if !e.allowed(peer) {
					stop()
					return
				}
			}
		}
	}()
	relay := func(to, from net.Conn) {
		if r.network == "tcp" {
			_, _ = io.Copy(to, from)
			return
		}
		// Preserve each datagram. Video only has to send a periodic ping upstream.
		buf := make([]byte, 65536)
		var refreshed time.Time
		for {
			if time.Since(refreshed) > 10*time.Second {
				refreshed = time.Now()
				from.SetReadDeadline(refreshed.Add(65 * time.Second))
			}
			n, err := from.Read(buf)
			if err != nil {
				return
			}
			if _, err = to.Write(buf[:n]); err != nil {
				return
			}
		}
	}
	go func() { relay(dst, src); stop() }()
	relay(src, dst)
}

func (e *engine) localUDP(ctx context.Context, l *net.UDPConn, r route) {
	var mu sync.Mutex
	flows := map[netip.AddrPort]net.Conn{}
	buf := make([]byte, 65536)
	for {
		n, source, err := l.ReadFromUDPAddrPort(buf)
		if err != nil {
			return
		}
		if !source.Addr().IsLoopback() || !e.allowed(r.ip) {
			continue
		}
		k := source
		mu.Lock()
		conn, full := flows[k], len(flows) >= 12
		mu.Unlock()
		if conn == nil {
			if full {
				continue
			}
			conn, err = e.dial(ctx, "udp", endpoint(r.ip, r.port))
			if err != nil {
				continue
			}
			mu.Lock()
			flows[k] = conn
			mu.Unlock()
			go func(c net.Conn, target netip.AddrPort) {
				closeOnExit := context.AfterFunc(ctx, func() { c.Close() })
				defer func() { closeOnExit(); c.Close(); mu.Lock(); delete(flows, target); mu.Unlock() }()
				data := make([]byte, 65536)
				var refreshed time.Time
				for {
					if time.Since(refreshed) > 10*time.Second {
						refreshed = time.Now()
						c.SetReadDeadline(refreshed.Add(65 * time.Second))
					}
					size, err := c.Read(data)
					if err != nil {
						return
					}
					if _, err = l.WriteToUDPAddrPort(data[:size], target); err != nil {
						return
					}
				}
			}(conn, source)
		}
		if _, err = conn.Write(buf[:n]); err != nil {
			conn.Close()
		}
	}
}
