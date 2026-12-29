package main

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"sync"
	"syscall"
	"time"
)

// Moonlight owns exactly one active transport. Its UDP endpoints stay bound to
// the app's loopback interface. Each private bridge is connected to the exact
// local source port before the first packet and one authenticated tailnet peer.
type mediaSession struct {
	ctx  context.Context
	stop context.CancelFunc
	ip   netip.Addr
	base int
	mu   sync.Mutex
	used map[int]bool
}

// A full UDP queue drops a packet. Replaying stale video increases latency,
// while tearing down both directions forces a new handshake. Bound tolerance
// so a permanently failing socket never spins.
func dropOnPressure(err error, consecutive int) bool {
	return consecutive < 16 && (errors.Is(err, syscall.ENOBUFS) ||
		errors.Is(err, syscall.EAGAIN) || errors.Is(err, syscall.EINTR))
}

func (n *node) beginMedia(ip string, rtsp int) bool {
	n.mu.Lock()
	defer n.mu.Unlock()
	addr, e := netip.ParseAddr(ip)
	base := n.ports[ip]
	if e != nil || !tail.Contains(addr) || !n.allowed(ip) || base < 1029 || rtsp != base+21 {
		return false
	}
	if n.stream != nil {
		n.stream.stop()
	}
	ctx, stop := context.WithCancel(n.ctx)
	n.stream = &mediaSession{ctx: ctx, stop: stop, ip: addr, base: base, used: map[int]bool{}}
	return true
}
func (n *node) endMedia() {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.stream != nil {
		n.stream.stop()
		n.stream = nil
	}
}
func (n *node) session() (*mediaSession, dialFunc, dialFunc) {
	n.mu.RLock()
	defer n.mu.RUnlock()
	m := n.stream
	if m == nil || m.ctx.Err() != nil || !n.allowed(m.ip.String()) {
		return nil, nil, nil
	}
	return m, n.dialTCP, n.dialUDP
}

func (n *node) rtsp(peer net.Conn) error {
	m, dial, _ := n.session()
	if m == nil || dial == nil {
		return denied
	}
	ctx, cancel := context.WithTimeout(m.ctx, 4*time.Second)
	defer cancel()
	dst, e := dial(ctx, netip.AddrPortFrom(m.ip, uint16(m.base+21)))
	if e != nil {
		return e
	}
	stop := context.AfterFunc(m.ctx, func() { peer.Close(); dst.Close() })
	go func() { defer stop(); copyBoth(peer, dst) }()
	return nil
}

func (n *node) mediaPort(hostPort, localPort int) int {
	m, _, dial := n.session()
	if m == nil || dial == nil || localPort < 1024 || localPort > 65535 {
		return 0
	}
	switch hostPort - m.base {
	case 9, 10, 11, 13:
	default:
		return 0
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.used[hostPort] {
		return 0
	}
	ctx, cancel := context.WithTimeout(m.ctx, 3*time.Second)
	defer cancel()
	remote, e := dial(ctx, netip.AddrPortFrom(m.ip, uint16(hostPort)))
	if e != nil {
		return 0
	}
	peer, e := net.DialUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)}, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: localPort})
	if e != nil {
		remote.Close()
		return 0
	}
	if m.ctx.Err() != nil {
		remote.Close()
		peer.Close()
		return 0
	}
	_ = peer.SetReadBuffer(256 * 1024)
	_ = peer.SetWriteBuffer(256 * 1024)
	m.used[hostPort] = true
	stop := context.AfterFunc(m.ctx, func() { peer.Close(); remote.Close() })
	// A datagram is an indivisible unit. No stream framing, reordering, timer-
	// driven batches or application queues in the RTP/control forwarding path.
	relay := func(to, from net.Conn) {
		defer stop()
		defer peer.Close()
		defer remote.Close()
		buf := make([]byte, 65535)
		failures := 0
		for {
			size, err := from.Read(buf)
			if err != nil {
				return
			}
			if size == 0 {
				continue
			}
			sent, err := to.Write(buf[:size])
			if sent == 0 && dropOnPressure(err, failures) && m.ctx.Err() == nil {
				failures++
				continue
			}
			if err != nil || sent != size {
				return
			}
			failures = 0
		}
	}
	go relay(peer, remote)
	go relay(remote, peer)
	return peer.LocalAddr().(*net.UDPAddr).Port
}
