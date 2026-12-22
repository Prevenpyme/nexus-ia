// tsnet-windows: Túnel HTTPS/WSS privado embebido para Nexus IA para Windows (Fase 12 / v1.4.0).
//
// Permite que cualquier usuario de Windows 11 ejecute Nexus IA sin instalar la app externa
// de Tailscale ni abrir puertos en el router:
// - Expone HTTPS privado automático (tsnet.Server.ListenTLS ":443") SOLO dentro de la tailnet.
// - Inyecta cabeceras verificadas criptográficamente (Tailscale-User-Login y X-Forwarded-For)
//   usando LocalClient.WhoIs sobre cada conexión WireGuard hacia 127.0.0.1:8765.
// - Escribe su estado en JSON para que la GUI de Nexus IA muestre URL, login e IPs de móviles.
package main

import (
	"context"
	"encoding/json"
	"flag"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"

	"tailscale.com/ipn"
	"tailscale.com/tsnet"
)

type peerDTO struct {
	Hostname string `json:"hostname"`
	OS       string `json:"os"`
	IP       string `json:"ip"`
	Online   bool   `json:"online"`
}

type statusFileDTO struct {
	State     string    `json:"state"`
	AuthURL   string    `json:"auth_url"`
	DNSName   string    `json:"dns_name"`
	SelfIP    string    `json:"self_ip"`
	UserLogin string    `json:"user_login"`
	Connected bool      `json:"connected"`
	LastError string    `json:"last_error"`
	Peers     []peerDTO `json:"peers"`
	UpdatedAt string    `json:"updated_at"`
}

func writeStatusAtomic(path string, st statusFileDTO) {
	if path == "" {
		return
	}
	st.UpdatedAt = time.Now().UTC().Format(time.RFC3339)
	b, err := json.MarshalIndent(st, "", "  ")
	if err != nil {
		return
	}
	_ = os.MkdirAll(filepath.Dir(path), 0o700)
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, b, 0o600); err == nil {
		_ = os.Rename(tmp, path)
	}
}

func main() {
	defaultBase := filepath.Join(os.Getenv("LOCALAPPDATA"), "NexusIA")
	stateDir := flag.String("state-dir", filepath.Join(defaultBase, "tsnet_win_state"), "Directorio de estado tsnet")
	hostname := flag.String("hostname", "nexus-ia-pc", "Nombre del nodo en la tailnet")
	targetURL := flag.String("target", "http://127.0.0.1:8765", "Destino local Nexus IA Bridge")
	statusPath := flag.String("status-file", filepath.Join(defaultBase, "tsnet_win_status.json"), "Archivo JSON de estado")
	flag.Parse()

	_ = os.MkdirAll(*stateDir, 0o700)
	logsDir := filepath.Join(*stateDir, "logs")
	_ = os.MkdirAll(logsDir, 0o700)
	_ = os.Setenv("TS_LOGS_DIR", logsDir)
	_ = os.Setenv("TS_NO_LOGS_NO_SUPPORT", "true")

	target, err := url.Parse(*targetURL)
	if err != nil {
		writeStatusAtomic(*statusPath, statusFileDTO{State: "Error", LastError: err.Error()})
		os.Exit(1)
	}

	srv := &tsnet.Server{
		Dir:      *stateDir,
		Hostname: *hostname,
		Logf:     func(string, ...any) {},
	}
	defer srv.Close()

	if err := srv.Start(); err != nil {
		writeStatusAtomic(*statusPath, statusFileDTO{State: "Error", LastError: err.Error()})
		os.Exit(1)
	}

	lc, err := srv.LocalClient()
	if err != nil {
		writeStatusAtomic(*statusPath, statusFileDTO{State: "Error", LastError: err.Error()})
		os.Exit(1)
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	var mu sync.Mutex
	cur := statusFileDTO{State: "Starting", Peers: []peerDTO{}}
	writeStatusAtomic(*statusPath, cur)

	// Observador del bus IPN + refresco de peers
	go func() {
		watcher, err := lc.WatchIPNBus(ctx, ipn.NotifyInitialState)
		if err != nil {
			mu.Lock()
			cur.LastError = err.Error()
			writeStatusAtomic(*statusPath, cur)
			mu.Unlock()
			return
		}
		defer watcher.Close()

		for {
			n, err := watcher.Next()
			if err != nil {
				return
			}
			mu.Lock()
			if n.State != nil {
				cur.State = n.State.String()
				cur.Connected = (*n.State == ipn.Running)
				if cur.Connected {
					cur.AuthURL = ""
					cur.LastError = ""
				}
			}
			if n.BrowseToURL != nil && *n.BrowseToURL != "" {
				cur.AuthURL = *n.BrowseToURL
				if cur.State == "Starting" || cur.State == "" {
					cur.State = "NeedsLogin"
				}
			}
			if n.ErrMessage != nil && *n.ErrMessage != "" {
				cur.LastError = *n.ErrMessage
			}
			snap := cur
			mu.Unlock()
			writeStatusAtomic(*statusPath, snap)
		}
	}()

	// Refresco periódico de DNS, IP propia y peers Android
	go func() {
		ticker := time.NewTicker(4 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				st, err := lc.Status(ctx)
				if err != nil || st == nil {
					continue
				}
				mu.Lock()
				if st.Self != nil {
					cur.DNSName = strings.TrimSuffix(st.Self.DNSName, ".")
					for _, ip := range st.Self.TailscaleIPs {
						if ip.Is4() {
							cur.SelfIP = ip.String()
							break
						}
					}
					if u, ok := st.User[st.Self.UserID]; ok {
						cur.UserLogin = u.LoginName
					}
				}
				peers := make([]peerDTO, 0, len(st.Peer))
				for _, p := range st.Peer {
					ipv4 := ""
					for _, ip := range p.TailscaleIPs {
						if ip.Is4() {
							ipv4 = ip.String()
							break
						}
					}
					if ipv4 == "" {
						continue
					}
					peers = append(peers, peerDTO{
						Hostname: p.HostName,
						OS:       p.OS,
						IP:       ipv4,
						Online:   p.Online,
					})
				}
				cur.Peers = peers
				snap := cur
				mu.Unlock()
				writeStatusAtomic(*statusPath, snap)
			}
		}
	}()

	// Esperar a que tsnet esté autenticado para abrir ListenTLS(":443")
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(500 * time.Millisecond):
			mu.Lock()
			ready := cur.Connected
			mu.Unlock()
			if ready {
				goto startProxy
			}
		}
	}

startProxy:
	ln, err := srv.ListenTLS("tcp", ":443")
	if err != nil {
		mu.Lock()
		cur.LastError = "Error abriendo HTTPS privado en :443: " + err.Error()
		writeStatusAtomic(*statusPath, cur)
		mu.Unlock()
		<-ctx.Done()
		return
	}
	defer ln.Close()

	proxy := httputil.NewSingleHostReverseProxy(target)
	origDirector := proxy.Director
	proxy.Director = func(req *http.Request) {
		origDirector(req)
		// Limpiar cabeceras entrantes potencialmente falsificadas y fijar identidad WireGuard real
		req.Header.Del("Tailscale-User-Login")
		req.Header.Del("X-Forwarded-For")
		host, _, err := net.SplitHostPort(req.RemoteAddr)
		if err != nil {
			host = req.RemoteAddr
		}
		if host != "" {
			req.Header.Set("X-Forwarded-For", host)
		}
		if who, err := lc.WhoIs(req.Context(), req.RemoteAddr); err == nil && who != nil && who.UserProfile != nil {
			req.Header.Set("Tailscale-User-Login", who.UserProfile.LoginName)
		}
	}

	httpSrv := &http.Server{
		Handler:           proxy,
		ReadHeaderTimeout: 15 * time.Second,
	}
	go func() {
		<-ctx.Done()
		shutCtx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		_ = httpSrv.Shutdown(shutCtx)
	}()

	_ = httpSrv.Serve(ln)
}
