// The app owns this process via its anonymous pipes. No system daemon, TUN,
// public listener, forwarding of arbitrary traffic, or network settings.
package main

import (
	"bufio"
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httputil"
	"net/netip"
	"os"
	"path/filepath"
	"regexp"
	"runtime/debug"
	"strconv"
	"sync/atomic"
	"time"

	"golang.org/x/net/netutil"
	"tailscale.com/envknob"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/logtail"
	"tailscale.com/tsnet"
)

type config struct {
	Dir, Token string
	API, Host  int
	Targets    map[string]int
	Logout     bool
}
type peer struct{ Node, Path string }
type snapshot struct {
	State, Owner, Display, IP, URL string
	Proxy                          int
	Peers                          map[string]peer
	checked                        time.Time
}
type engine struct {
	srv    *tsnet.Server
	ctx    context.Context
	secret string
	live   atomic.Pointer[snapshot]
	cfg    atomic.Pointer[config]
}

var prefix = netip.MustParsePrefix("100.64.0.0/10")
var loginLink = regexp.MustCompile("^https://login[.]tailscale[.]com/a/[A-Za-z0-9_-]{6,128}$")

func ipOf(a net.Addr) string {
	if a == nil {
		return ""
	}
	h, _, _ := net.SplitHostPort(a.String())
	return h
}
func endpoint(ip string, port int) string { return net.JoinHostPort(ip, strconv.Itoa(port)) }
func alias(ip string) string {
	a, err := netip.ParseAddr(ip)
	if err != nil || !prefix.Contains(a) {
		return ""
	}
	b := a.As4()
	b[0] = 127
	return netip.AddrFrom4(b).String()
}
func (e *engine) allowed(ip string) bool {
	s := e.live.Load()
	if s == nil || e.ctx.Err() != nil || s.Owner == "" || time.Since(s.checked) > 14*time.Second {
		return false
	}
	_, ok := s.Peers[ip]
	return ok
}
func directory(st *ipnstate.Status, port int) *snapshot {
	s := &snapshot{State: "Starting", Proxy: port, checked: time.Now()}
	if st == nil {
		return s
	}
	s.State = st.BackendState
	if s.State != "Running" {
		if loginLink.MatchString(st.AuthURL) {
			s.URL = st.AuthURL
		}
		return s
	}
	s.Owner = ownerName(st)
	if s.Owner == "" {
		s.State = "InvalidOwner"
		return s
	}
	if u, ok := st.User[st.Self.UserID]; ok {
		s.Display = u.LoginName
	}
	for _, ip := range st.TailscaleIPs {
		if prefix.Contains(ip) {
			s.IP = ip.String()
			break
		}
	}
	if s.IP == "" {
		s.State = "Starting"
		return s
	}
	s.Peers = map[string]peer{}
	for _, p := range st.Peer {
		if !ownedPeer(st.Self, p) || !p.Online || len(s.Peers) >= 256 {
			continue
		}
		path := ""
		if p.Active {
			switch {
			case p.CurAddr != "":
				path = "direct"
			case p.PeerRelay != "":
				path = "peer"
			case p.Relay != "":
				path = "derp"
			}
		}
		for _, ip := range p.TailscaleIPs {
			if prefix.Contains(ip) && ip.String() != s.IP {
				s.Peers[ip.String()] = peer{string(p.ID), path}
			}
		}
	}
	return s
}
func (e *engine) dial(ctx context.Context, network, address string) (net.Conn, error) {
	ap, err := netip.ParseAddrPort(address)
	if err != nil || !e.allowed(ap.Addr().String()) {
		return nil, errors.New("unauthorized route")
	}
	d := e.srv.Sys().Dialer.Get()
	ctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	if network == "udp" {
		return d.NetstackDialUDP(ctx, ap)
	}
	return d.NetstackDialTCP(ctx, ap)
}
func (e *engine) api(incoming bool, ln net.Listener) *http.Server {
	// One direction accepts only tsnet connections. The other requires the
	// per-launch token sent via stdin. Never trust peer-supplied forwarding headers.
	t := &http.Transport{MaxIdleConns: 12, MaxIdleConnsPerHost: 4, IdleConnTimeout: 35 * time.Second, DisableCompression: true}
	if !incoming {
		t.DialContext = e.dial
	}
	p := &httputil.ReverseProxy{Transport: t, ErrorLog: log.New(io.Discard, "", 0), Rewrite: func(r *httputil.ProxyRequest) {
		ip, _, _ := net.SplitHostPort(r.In.RemoteAddr)
		r.Out.Header.Del("X-GR-Bridge")
		r.Out.Header.Del("X-GR-Target")
		r.Out.Header.Del("X-GR-Source")
		r.Out.URL.Scheme = "http"
		if incoming {
			r.Out.URL.Host = endpoint("127.0.0.1", e.cfg.Load().API)
			r.Out.Header.Set("X-GR-Bridge", e.secret)
			r.Out.Header.Set("X-GR-Source", ip)
		} else {
			r.Out.URL.Host = endpoint(r.In.Header.Get("X-GR-Target"), 17881)
		}
		r.Out.Host = r.Out.URL.Host
	}}
	server := &http.Server{ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 125 * time.Second, WriteTimeout: 130 * time.Second,
		IdleTimeout: 35 * time.Second, MaxHeaderBytes: 8192, ErrorLog: log.New(io.Discard, "", 0),
		Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			ip, _, _ := net.SplitHostPort(r.RemoteAddr)
			if !incoming {
				if subtle.ConstantTimeCompare([]byte(e.secret), []byte(r.Header.Get("X-GR-Bridge"))) != 1 {
					w.WriteHeader(403)
					return
				}
				ip = r.Header.Get("X-GR-Target")
			}
			if !e.allowed(ip) || r.Method != "POST" || r.URL.IsAbs() || r.URL.RawQuery != "" || r.Header.Get("Origin") != "" ||
				r.Header.Get("Upgrade") != "" || !actions[r.URL.Path] || (incoming && e.cfg.Load().API < 1024) {
				w.WriteHeader(403)
				return
			}
			r.Body = http.MaxBytesReader(w, r.Body, 1114112)
			p.ServeHTTP(w, r)
		})}
	go func() { _ = server.Serve(netutil.LimitListener(ln, 48)) }()
	context.AfterFunc(e.ctx, func() { server.Close(); t.CloseIdleConnections() })
	return server
}

var actions = map[string]bool{"/v1/tail-login": true, "/v1/hello": true, "/v1/sync": true, "/v1/pair": true, "/v1/update": true, "/v1/screen": true, "/v1/file": true}

func noLog(string, ...any) {}
func main() {
	if err := run(); err != nil {
		os.Exit(1)
	}
}
func run() error {
	in := bufio.NewScanner(os.Stdin)
	var initial config
	if !in.Scan() || json.Unmarshal(in.Bytes(), &initial) != nil || !regexp.MustCompile("^[0-9a-f]{64}$").MatchString(initial.Token) ||
		!filepath.IsAbs(initial.Dir) || filepath.Base(initial.Dir) != "GRTailnet" {
		return errors.New("invalid startup")
	}
	info, err := os.Lstat(initial.Dir)
	if err != nil || !info.IsDir() || info.Mode()&os.ModeSymlink != 0 {
		return errors.New("state unavailable")
	}
	for _, k := range []string{"TS_AUTHKEY", "TS_AUTH_KEY", "TS_CLIENT_ID", "TS_CLIENT_SECRET", "TS_ID_TOKEN", "TS_CONTROL_URL", "TSNET_FORCE_LOGIN"} {
		os.Unsetenv(k)
	}
	debug.SetMemoryLimit(128 << 20)
	envknob.SetNoLogsNoSupport()
	logtail.Disable()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	e := &engine{ctx: ctx, secret: initial.Token, srv: &tsnet.Server{Dir: initial.Dir, Hostname: "giantsremote-windows", ControlURL: "https://controlplane.tailscale.com", Logf: noLog, UserLogf: noLog}}
	e.cfg.Store(&config{})
	changed := make(chan struct{}, 1)
	go func() {
		defer cancel()
		for in.Scan() {
			var c config
			if json.Unmarshal(in.Bytes(), &c) != nil {
				return
			}
			e.cfg.Store(&c)
			if c.Logout {
				return
			}
			select {
			case changed <- struct{}{}:
			default:
			}
		}
	}()
	if err := e.srv.Start(); err != nil {
		return err
	}
	defer e.srv.Close()
	lc, err := e.srv.LocalClient()
	if err != nil {
		return err
	}
	out, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return err
	}
	defer e.api(false, out).Close()
	port := out.Addr().(*net.TCPAddr).Port
	enc := json.NewEncoder(os.Stdout)
	var incoming *http.Server
	routes := map[route]context.CancelFunc{}
	defer func() {
		for _, stop := range routes {
			stop()
		}
	}()
	for ctx.Err() == nil {
		read, done := context.WithTimeout(ctx, 3*time.Second)
		st, _ := lc.Status(read)
		done()
		s := directory(st, port)
		if s.State == "Running" && incoming == nil {
			ln, err := e.srv.Listen("tcp4", ":17881")
			if err != nil {
				return err
			}
			incoming = e.api(true, ln)
			defer incoming.Close()
		}
		e.live.Store(s)
		e.reconcile(routes)
		if err = enc.Encode(s); err != nil {
			return err
		}
		delay := time.Second
		if s.State == "Running" {
			delay = 5 * time.Second
		}
		timer := time.NewTimer(delay)
		select {
		case <-ctx.Done():
		case <-timer.C:
		case <-changed:
		}
		timer.Stop()
	}
	if e.cfg.Load().Logout {
		timeout, end := context.WithTimeout(context.Background(), 4*time.Second)
		defer end()
		_ = lc.Logout(timeout)
	}
	return nil
}
