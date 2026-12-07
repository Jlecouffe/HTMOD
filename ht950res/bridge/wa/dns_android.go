//go:build android || (linux && arm)

// HTMOD Android (arm64 : GOOS=android ; ARM 32 bits : GOOS=linux statique, meme regle) : sans cgo, le resolveur Go interroge 127.0.0.1:53 (pas de /etc/resolv.conf sur Android),
// ou rien n'ecoute : aucun nom ne se resout. L'appli passe les serveurs DNS du reseau actif dans
// HTMOD_DNS (separes par des virgules) ; repli sur des serveurs publics.
package main

import (
	"context"
	"net"
	"os"
	"strings"
	"sync/atomic"
	"time"
)

func init() {
	var servers []string
	for _, s := range strings.Split(os.Getenv("HTMOD_DNS"), ",") {
		s = strings.TrimSpace(s)
		if s == "" {
			continue
		}
		if i := strings.IndexByte(s, '%'); i > 0 { // fe80::1%wlan0 : zone retiree
			s = s[:i]
		}
		servers = append(servers, net.JoinHostPort(s, "53"))
	}
	servers = append(servers, "1.1.1.1:53", "8.8.8.8:53", "9.9.9.9:53")
	var turn atomic.Uint32 // UDP « se connecte » toujours : chaque essai du resolveur passe au serveur suivant
	net.DefaultResolver = &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			d := net.Dialer{Timeout: 4 * time.Second}
			var last error
			first := int(turn.Add(1)-1) % len(servers)
			for i := range servers {
				c, err := d.DialContext(ctx, network, servers[(first+i)%len(servers)])
				if err == nil {
					return c, nil
				}
				last = err
			}
			return nil, last
		},
	}
}
