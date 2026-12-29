// Embedded, application-only Tailscale client. No system VPN configuration,
// listening tailnet services, public internet forwarding, or shared login keys.
package main

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"runtime/debug"
	"slices"
	"strconv"
	"sync"
	"time"

	"golang.org/x/net/netutil"
	"tailscale.com/envknob"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/logtail"
	"tailscale.com/net/socks5"
	"tailscale.com/tailcfg"
	"tailscale.com/tsnet"
)

func main() {}

var tail = netip.MustParsePrefix("100.64.0.0/10")
var loginPath = regexp.MustCompile("^/a/[A-Za-z0-9_-]{6,128}$")
var denied = errors.New("unavailable route")
var once sync.Once
var instance struct {
	sync.RWMutex
	active *node
}

// The lifecycle lane also serializes closing and reopening a state directory.
var lifecycle sync.Mutex

func privateLog(string, ...any) {}

type dialFunc func(context.Context, netip.AddrPort) (net.Conn, error)
type node struct {
	revoke                     bool
	mu                         sync.RWMutex
	ctx                        context.Context
	cancel                     context.CancelFunc
	done                       chan struct{}
	server                     *tsnet.Server
	state, local, login, owner string
	// Never pass node keys, public endpoints, hostnames or DERP regions to UI.
	peers            map[string]string
	online           []string
	ports            map[string]int
	lastProbe        map[string]time.Time
	dialTCP, dialUDP dialFunc
	proxyPort        int
	password         string
	polled           time.Time
	stream           *mediaSession
}

func newNode() *node {
	ctx, cancel := context.WithCancel(context.Background())
	return &node{ctx: ctx, cancel: cancel, done: make(chan struct{}), state: "starting",
		ports: map[string]int{}, lastProbe: map[string]time.Time{}}
}
func current() *node {
	instance.RLock()
	defer instance.RUnlock()
	return instance.active
}
func setEnabled(path string) {
	instance.Lock()
	old := instance.active
	if old != nil && path != "" {
		instance.Unlock()
		return
	}
	if old != nil {
		old.cancel()
	}
	var n *node
	if path != "" {
		n = newNode()
	}
	instance.active = n
	instance.Unlock()
	if n != nil {
		go n.run(path)
	}
}

func validLogin(s string) bool {
	u, e := url.Parse(s)
	return e == nil && u.Scheme == "https" && u.Host == "login.tailscale.com" && u.User == nil &&
		u.RawQuery == "" && u.Fragment == "" && loginPath.MatchString(u.Path) && s == "https://login.tailscale.com"+u.Path
}

func (n *node) run(dir string) {
	defer close(n.done)
	lifecycle.Lock()
	defer lifecycle.Unlock()
	defer n.offline("error")
	if n.ctx.Err() != nil || !filepath.IsAbs(dir) || filepath.Clean(dir) != dir || filepath.Base(dir) != "GRTailnet" {
		return
	}
	info, err := os.Lstat(dir)
	if err != nil || !info.IsDir() || info.Mode()&os.ModeSymlink != 0 {
		return
	}
	once.Do(func() {
		// Bound live Go allocations independently of the native video decoder.
		debug.SetMemoryLimit(128 << 20)
		envknob.SetNoLogsNoSupport()
		logtail.Disable()
	})
	// The app creates a protected, backup-excluded directory per login. Use a
	// stable, nondescriptive device name. Never use iPad names or account emails.
	srv := &tsnet.Server{Dir: dir, Hostname: "giantsremote-ipad", ControlURL: "https://controlplane.tailscale.com",
		UserLogf: privateLog, Logf: privateLog}
	n.server = srv
	if srv.Start() != nil {
		return
	}
	defer srv.Close()
	client, err := srv.LocalClient()
	if err != nil {
		return
	}
	dialer := srv.Sys().Dialer.Get()
	if dialer.NetstackDialTCP == nil || dialer.NetstackDialUDP == nil {
		return
	}
	var secret [32]byte
	if _, err = rand.Read(secret[:]); err != nil {
		return
	}
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return
	}
	defer listener.Close()
	n.mu.Lock()
	n.password = hex.EncodeToString(secret[:])
	n.proxyPort = listener.Addr().(*net.TCPAddr).Port
	n.dialTCP, n.dialUDP = dialer.NetstackDialTCP, dialer.NetstackDialUDP
	proxy := n.proxyServer()
	n.mu.Unlock()
	go func() { _ = proxy.Serve(netutil.LimitListener(listener, 32)); n.cancel() }()
	defer func() {
		n.mu.RLock()
		revoke := n.revoke
		n.mu.RUnlock()
		if revoke {
			ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
			defer cancel()
			_ = client.Logout(ctx)
		}
	}()
	defer n.endMedia()
	for n.ctx.Err() == nil {
		ctx, cancel := context.WithTimeout(n.ctx, 3*time.Second)
		st, err := client.Status(ctx)
		cancel()
		if err != nil || st == nil {
			n.offline("starting")
		} else {
			n.refresh(st, time.Now())
		}
		n.mu.RLock()
		delay := 2 * time.Second
		if n.state == "running" {
			delay = 6 * time.Second
		}
		n.mu.RUnlock()
		select {
		case <-n.ctx.Done():
			return
		case <-time.After(delay):
		}
	}
}
func (n *node) offline(state string) {
	n.mu.Lock()
	defer n.mu.Unlock()
	n.state = state
	n.local = ""
	n.owner = ""
	n.login = ""
	n.peers = nil
	n.online = nil
	n.polled = time.Time{}
}
func (n *node) refresh(st *ipnstate.Status, now time.Time) {
	n.mu.Lock()
	defer n.mu.Unlock()
	n.local = ""
	n.owner = ""
	n.login = ""
	n.peers = nil
	n.online = nil
	n.polled = now
	switch st.BackendState {
	case "NeedsLogin", "NoState", "Stopped":
		n.state = "login"
		if validLogin(st.AuthURL) {
			n.login = st.AuthURL
		}
		return
	case "NeedsMachineAuth":
		n.state = "approval"
		return
	case "Running":
		n.owner = ownerName(st)
		if n.owner == "" {
			n.state = "error"
			return
		}
		for _, ip := range st.TailscaleIPs {
			if tail.Contains(ip) {
				n.local = ip.String()
				break
			}
		}
	default:
		n.state = "starting"
		return
	}
	if n.local == "" {
		n.state = "starting"
		return
	}
	n.state = "running"
	n.peers = map[string]string{}
	for _, p := range st.Peer {
		if !ownedPeer(st.Self, p) {
			continue
		}
		kind := ""
		if p.Active && p.Online {
			switch {
			case p.CurAddr != "":
				kind = "direct"
			case p.PeerRelay != "":
				kind = "peer"
			case p.Relay != "":
				kind = "derp"
			}
		}
		for _, ip := range p.TailscaleIPs {
			if !tail.Contains(ip) || ip.String() == n.local {
				continue
			}
			address := ip.String()
			if _, exists := n.peers[address]; exists {
				continue
			}
			n.peers[address] = kind
			if p.Online {
				n.online = append(n.online, address)
			}
		}
	}
	slices.Sort(n.online)
	if len(n.online) > 256 {
		n.online = n.online[:256]
	}
	for ip := range n.ports {
		if _, ok := n.peers[ip]; !ok {
			delete(n.ports, ip)
		}
	}
	for ip := range n.lastProbe {
		if _, ok := n.peers[ip]; !ok {
			delete(n.lastProbe, ip)
		}
	}
}

func (n *node) ready() bool {
	return n.ctx.Err() == nil && n.state == "running" && n.local != "" && time.Since(n.polled) < 15*time.Second
}
func (n *node) allowed(ip string) bool {
	_, ok := n.peers[ip]
	return n.ready() && ok && ip != n.local
}
func (n *node) stateJSON(requestLogin bool) string {
	n.mu.RLock()
	defer n.mu.RUnlock()
	v := map[string]any{"state": n.state}
	if requestLogin && n.state == "login" && validLogin(n.login) {
		v["url"] = n.login
	}
	if n.ready() {
		v["ip"] = n.local
		v["owner"] = n.owner
		v["peers"] = n.online
	} else if n.state == "running" {
		v["state"] = "starting"
	}
	b, _ := json.Marshal(v)
	return string(b)
}

func (n *node) proxyServer() *socks5.Server {
	return &socks5.Server{Username: "giants", Password: n.password, Logf: privateLog, Dialer: n.proxyDial}
}

// HTTP clients retain their original remote addresses, URL security checks,
// certificate pins, redirects policy, and the system client identity. Limit the
// authenticated per-process proxy to this app's actual account and host ports.
func (n *node) proxyDial(ctx context.Context, network, address string) (net.Conn, error) {
	if network != "tcp" && network != "tcp4" {
		return nil, denied
	}
	ap, err := netip.ParseAddrPort(address)
	if err != nil || !tail.Contains(ap.Addr()) {
		return nil, denied
	}
	ip := ap.Addr().String()
	n.mu.RLock()
	base := n.ports[ip]
	ok := n.allowed(ip) && httpAllowed(base, int(ap.Port()))
	dial := n.dialTCP
	n.mu.RUnlock()
	if !ok || dial == nil {
		return nil, denied
	}
	timed, cancel := context.WithTimeout(ctx, 5*time.Second)
	stop := context.AfterFunc(n.ctx, cancel)
	c, err := dial(timed, ap)
	stop()
	cancel()
	if err != nil {
		return nil, err
	}
	if n.ctx.Err() != nil {
		c.Close()
		return nil, denied
	}
	return &managedConn{Conn: c, stop: context.AfterFunc(n.ctx, func() { c.Close() })}, nil
}

type managedConn struct {
	net.Conn
	stop func() bool
}

func (c *managedConn) Close() error { c.stop(); return c.Conn.Close() }
func httpAllowed(base, port int) bool {
	return port == 17881 || port == 17885 || (base >= 1029 && base <= 65514 && (port == base || port == base-5))
}
func (n *node) register(ip string, base int) bool {
	n.mu.Lock()
	defer n.mu.Unlock()
	if !n.allowed(ip) || base < 1029 || base > 65514 {
		return false
	}
	n.ports[ip] = base
	return true
}

func (n *node) probe(ip string) {
	addr, e := netip.ParseAddr(ip)
	if e != nil || !tail.Contains(addr) {
		return
	}
	n.mu.Lock()
	if !n.allowed(ip) || n.peers[ip] == "direct" || time.Since(n.lastProbe[ip]) < 45*time.Second {
		n.mu.Unlock()
		return
	}
	srv := n.server
	n.lastProbe[ip] = time.Now()
	n.mu.Unlock()
	if srv == nil {
		return
	}
	go func() {
		client, e := srv.LocalClient()
		if e != nil {
			return
		}
		for i := 0; i < 3; i++ {
			ctx, cancel := context.WithTimeout(n.ctx, 1200*time.Millisecond)
			r, err := client.Ping(ctx, addr, tailcfg.PingDisco)
			cancel()
			if err == nil && r != nil && r.Endpoint != "" {
				return
			}
			select {
			case <-n.ctx.Done():
				return
			case <-time.After(750 * time.Millisecond):
			}
		}
	}()
}

func (n *node) proxyConfig(ip string, port int) string {
	n.mu.RLock()
	defer n.mu.RUnlock()
	if !n.allowed(ip) || !httpAllowed(n.ports[ip], port) || n.proxyPort == 0 {
		return ""
	}
	return strconv.Itoa(n.proxyPort) + "|" + n.password
}

func copyBoth(a, b net.Conn) {
	done := make(chan struct{})
	go func() { _, _ = io.Copy(a, b); a.Close(); b.Close(); close(done) }()
	_, _ = io.Copy(b, a)
	a.Close()
	b.Close()
	<-done
}

func (n *node) logout() {
	n.mu.Lock()
	n.revoke = true
	n.mu.Unlock()
	n.cancel()
}
