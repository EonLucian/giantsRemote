//go:build ios && cgo

package main

/*
#include <stdlib.h>
*/
import "C"
import (
	"net"
	"os"
)

// No C pointers are retained after these calls. Returned strings are freed
// by the Objective-C bridge and are never used for logging.

//export GRGoSetNetwork
func GRGoSetNetwork(path *C.char) {
	setEnabled(C.GoString(path))
}

//export GRGoNetworkState
func GRGoNetworkState(login C.int) *C.char {
	if n := current(); n != nil {
		return C.CString(n.stateJSON(login != 0))
	}
	return nil
}

//export GRGoSource
func GRGoSource(host *C.char) *C.char {
	n := current()
	if n == nil {
		return nil
	}
	n.mu.RLock()
	defer n.mu.RUnlock()
	if !n.allowed(C.GoString(host)) {
		return nil
	}
	return C.CString(n.local)
}

//export GRGoPath
func GRGoPath(host *C.char) *C.char {
	n := current()
	if n == nil {
		return nil
	}
	ip := C.GoString(host)
	n.mu.RLock()
	defer n.mu.RUnlock()
	if !n.allowed(ip) || n.peers[ip] == "" {
		return nil
	}
	return C.CString(n.peers[ip])
}

//export GRGoProxy
func GRGoProxy(host *C.char, port C.int) *C.char {
	if n := current(); n != nil {
		s := n.proxyConfig(C.GoString(host), int(port))
		if s != "" {
			return C.CString(s)
		}
	}
	return nil
}

//export GRGoRegister
func GRGoRegister(host *C.char, base C.int) {
	if n := current(); n != nil {
		n.register(C.GoString(host), int(base))
	}
}

//export GRGoWarm
func GRGoWarm(host *C.char) {
	if n := current(); n != nil {
		n.probe(C.GoString(host))
	}
}

//export GRGoBegin
func GRGoBegin(host *C.char, port C.int) C.int {
	if n := current(); n != nil && n.beginMedia(C.GoString(host), int(port)) {
		return 1
	}
	return 0
}

//export GRGoEnd
func GRGoEnd() {
	if n := current(); n != nil {
		n.endMedia()
	}
}

//export GRGoRTSP
func GRGoRTSP(fd C.int) C.int {
	// net.FileConn owns an independent descriptor. Always release the transferred one.
	f := os.NewFile(uintptr(fd), "giants-session")
	if f == nil {
		return 0
	}
	c, e := net.FileConn(f)
	f.Close()
	if e != nil {
		return 0
	}
	if n := current(); n != nil && n.rtsp(c) == nil {
		return 1
	}
	c.Close()
	return 0
}

//export GRGoUDP
func GRGoUDP(remote C.int, local C.int) C.int {
	if n := current(); n != nil {
		return C.int(n.mediaPort(int(remote), int(local)))
	}
	return 0
}

//export GRGoLogout
func GRGoLogout() {
	if n := current(); n != nil {
		n.logout()
	}
}
