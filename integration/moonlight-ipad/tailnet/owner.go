package main

import (
	"crypto/sha256"
	"fmt"
	"strings"
	"tailscale.com/ipn/ipnstate"
)

// This identifier partitions local state. It is never a key or a bearer
// credential. Authorization comes only from the in-process Tailscale netmap.
func ownerName(st *ipnstate.Status) string {
	if st == nil || st.BackendState != "Running" || st.Self == nil || st.CurrentTailnet == nil ||
		st.CurrentTailnet.MagicDNSSuffix == "" || st.Self.UserID <= 0 || st.Self.ID == "" ||
		st.Self.IsTagged() || st.Self.Expired || st.Self.AltSharerUserID != 0 {
		return ""
	}
	return fmt.Sprintf("ts-%x", sha256.Sum256([]byte(fmt.Sprintf("%s\n%d", strings.ToLower(st.CurrentTailnet.MagicDNSSuffix), st.Self.UserID))))
}

func ownedPeer(self, p *ipnstate.PeerStatus) bool {
	return self != nil && p != nil && self.UserID > 0 && p.UserID == self.UserID && p.ID != "" &&
		p.ID != self.ID && p.AltSharerUserID == 0 && !p.Expired && !p.IsTagged()
}
