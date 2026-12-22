// Package tsbridge encapsula Tailscale tsnet para Android (Fase 11A PoC).
//
// Garantías de diseño y seguridad:
// - Sin VpnService ni proxy local abierto a otras apps: todo el tráfico REST y WSS
//   viaja en memoria a través de tsnet.Server (WireGuard + gVisor netstack).
// - Sin claves de autenticación embebidas: utiliza el flujo oficial BrowseToURL de Tailscale.
// - Validación estricta de certificados TLS (jamás InsecureSkipVerify).
// - Licencia de dependencias principales (tailscale.com/tsnet, golang.org/x/mobile): BSD-3-Clause.
package tsbridge

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/gorilla/websocket"
	"tailscale.com/ipn"
	"tailscale.com/net/netmon"
	"tailscale.com/tsnet"
)

// AndroidNetworkProvider suministra las interfaces de red desde Android ConnectivityManager
// (requerido en Android 11–16 porque el sandbox bloquea netlinkrib de Go).
type AndroidNetworkProvider interface {
	GetInterfacesJSON() string
}

type androidIfDTO struct {
	Name      string   `json:"name"`
	Index     int      `json:"index"`
	MTU       int      `json:"mtu"`
	Up        bool     `json:"up"`
	Loopback  bool     `json:"loopback"`
	IsDefault bool     `json:"is_default"`
	Gateway   string   `json:"gateway"`
	Addrs     []string `json:"addrs"`
}

// RegisterAndroidNetworkProvider registra el proveedor oficial de interfaces en tailscale.com/net/netmon.
func RegisterAndroidNetworkProvider(provider AndroidNetworkProvider) {
	if provider == nil {
		return
	}
	netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
		raw := provider.GetInterfacesJSON()
		var dtos []androidIfDTO
		if err := json.Unmarshal([]byte(raw), &dtos); err != nil {
			return nil, err
		}
		out := make([]netmon.Interface, 0, len(dtos))
		for i, d := range dtos {
			flags := net.FlagMulticast | net.FlagBroadcast
			if d.Up {
				flags |= net.FlagUp | net.FlagRunning
			}
			if d.Loopback {
				flags |= net.FlagLoopback
			}
			idx := d.Index
			if idx <= 0 {
				idx = i + 1
			}
			mtu := d.MTU
			if mtu <= 0 {
				mtu = 1500
			}
			addrs := make([]net.Addr, 0, len(d.Addrs))
			for _, cidr := range d.Addrs {
				ip, ipNet, err := net.ParseCIDR(cidr)
				if err == nil && ipNet != nil {
					ipNet.IP = ip
					addrs = append(addrs, ipNet)
				}
			}
			out = append(out, netmon.Interface{
				Interface: &net.Interface{
					Index: idx,
					MTU:   mtu,
					Name:  d.Name,
					Flags: flags,
				},
				AltAddrs: addrs,
			})
			if d.IsDefault && d.Name != "" {
				updateAndroidDefaultRoute(d.Name, d.Gateway)
			}
		}
		return out, nil
	})
}

// WsEventListener recibe eventos WebSocket reales desde Go hacia Kotlin (gomobile).
type WsEventListener interface {
	OnState(state string, detail string)
	OnMessage(text string)
}

type statusSnapshot struct {
	State       string `json:"state"`
	AuthURL     string `json:"auth_url"`
	NodeName    string `json:"node_name"`
	TailscaleIP string `json:"tailscale_ip"`
	Connected   bool   `json:"connected"`
	LastError   string `json:"last_error"`
}

type httpProbeResult struct {
	OK         bool   `json:"ok"`
	StatusCode int    `json:"status_code"`
	LatencyMs  int64  `json:"latency_ms"`
	Body       string `json:"body"`
	Error      string `json:"error"`
}

// Engine gestiona el ciclo de vida de un nodo tsnet aislado en userspace.
type Engine struct {
	mu          sync.Mutex
	stateDir    string
	hostname    string
	srv         *tsnet.Server
	watchCancel context.CancelFunc
	wsCancel    context.CancelFunc
	wsConn      *websocket.Conn
	status      statusSnapshot
}

// NewEngine crea una instancia del motor experimental tsnet sin iniciarlo todavía.
func NewEngine(stateDir string, hostname string) *Engine {
	cleanHost := strings.TrimSpace(hostname)
	if cleanHost == "" {
		cleanHost = "nexus-ia-poc"
	}
	return &Engine{
		stateDir: filepath.Clean(stateDir),
		hostname: cleanHost,
		status: statusSnapshot{
			State: "Stopped",
		},
	}
}

// Start inicializa tsnet en userspace y observa el bus IPN para capturar BrowseToURL e IP.
func (e *Engine) Start() error {
	e.mu.Lock()
	defer e.mu.Unlock()

	if e.srv != nil {
		return nil
	}
	if e.stateDir == "" {
		return errors.New("stateDir vacío")
	}
	if err := os.MkdirAll(e.stateDir, 0o700); err != nil {
		e.status.LastError = err.Error()
		return err
	}
	logsDir := filepath.Join(e.stateDir, "logs")
	tmpDir := filepath.Join(e.stateDir, "tmp")
	_ = os.MkdirAll(logsDir, 0o700)
	_ = os.MkdirAll(tmpDir, 0o700)
	// Android no define HOME, XDG_* ni /tmp escribible; fijamos rutas privadas del sandbox
	// para que tailscale.com/logpolicy no haga panic ("no safe place found to store log state").
	_ = os.Setenv("TS_LOGS_DIR", logsDir)
	_ = os.Setenv("TS_NO_LOGS_NO_SUPPORT", "true")
	_ = os.Setenv("HOME", e.stateDir)
	_ = os.Setenv("XDG_CONFIG_HOME", e.stateDir)
	_ = os.Setenv("XDG_CACHE_HOME", e.stateDir)
	_ = os.Setenv("TMPDIR", tmpDir)

	srv := &tsnet.Server{
		Dir:      e.stateDir,
		Hostname: e.hostname,
		Logf:     func(format string, args ...any) {}, // Evita escribir logs sensibles
	}
	if err := srv.Start(); err != nil {
		e.status.State = "Error"
		e.status.LastError = err.Error()
		return err
	}

	e.srv = srv
	e.status.State = "Starting"
	e.status.LastError = ""

	ctx, cancel := context.WithCancel(context.Background())
	e.watchCancel = cancel
	go e.watchIPN(ctx, srv)
	return nil
}

func (e *Engine) watchIPN(ctx context.Context, srv *tsnet.Server) {
	lc, err := srv.LocalClient()
	if err != nil {
		e.setError(err.Error())
		return
	}
	watcher, err := lc.WatchIPNBus(ctx, ipn.NotifyInitialState)
	if err != nil {
		e.setError(err.Error())
		return
	}
	defer watcher.Close()

	for {
		n, err := watcher.Next()
		if err != nil {
			if ctx.Err() == nil {
				e.setError(err.Error())
			}
			return
		}
		e.mu.Lock()
		if n.State != nil {
			e.status.State = n.State.String()
			e.status.Connected = (*n.State == ipn.Running)
			if *n.State == ipn.Running {
				e.status.AuthURL = ""
				e.status.LastError = ""
			}
		}
		if n.BrowseToURL != nil && *n.BrowseToURL != "" {
			e.status.AuthURL = *n.BrowseToURL
		}
		if n.ErrMessage != nil && *n.ErrMessage != "" {
			e.status.LastError = *n.ErrMessage
		}
		e.mu.Unlock()

		if st, stErr := lc.StatusWithoutPeers(ctx); stErr == nil && st != nil {
			e.mu.Lock()
			if st.Self != nil && st.Self.DNSName != "" {
				e.status.NodeName = strings.TrimSuffix(st.Self.DNSName, ".")
			}
			if len(st.TailscaleIPs) > 0 {
				e.status.TailscaleIP = st.TailscaleIPs[0].String()
			}
			e.mu.Unlock()
		}
	}
}

func (e *Engine) setError(msg string) {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.status.LastError = msg
}

// GetStatusJSON devuelve el estado verificable del motor tsnet sin incluir secretos.
func (e *Engine) GetStatusJSON() string {
	e.mu.Lock()
	snap := e.status
	srv := e.srv
	e.mu.Unlock()

	if srv != nil && snap.TailscaleIP == "" {
		if v4, _ := srv.TailscaleIPs(); v4.IsValid() {
			snap.TailscaleIP = v4.String()
		}
	}
	b, _ := json.Marshal(snap)
	return string(b)
}

func validateBridgeURL(raw string, allowedSchemes ...string) (*url.URL, error) {
	u, err := url.Parse(strings.TrimSpace(raw))
	if err != nil {
		return nil, errors.New("URL inválida")
	}
	schemeOK := false
	for _, s := range allowedSchemes {
		if strings.EqualFold(u.Scheme, s) {
			schemeOK = true
			break
		}
	}
	if !schemeOK || u.Host == "" {
		return nil, errors.New("solo se permiten URLs cifradas HTTPS/WSS hacia tu nodo autorizado")
	}
	if u.User != nil {
		return nil, errors.New("no se permiten credenciales embebidas en la URL")
	}
	return u, nil
}

// HttpGetBridge realiza una petición HTTPS autenticada al Bridge directamente sobre tsnet (TLS estricto).
func (e *Engine) HttpGetBridge(httpsURL string, bearerToken string) string {
	res := httpProbeResult{}
	if _, err := validateBridgeURL(httpsURL, "https"); err != nil {
		res.Error = err.Error()
		b, _ := json.Marshal(res)
		return string(b)
	}

	e.mu.Lock()
	srv := e.srv
	e.mu.Unlock()
	if srv == nil {
		res.Error = "Motor tsnet no iniciado"
		b, _ := json.Marshal(res)
		return string(b)
	}

	client := srv.HTTPClient()
	client.Timeout = 15 * time.Second

	req, err := http.NewRequest(http.MethodGet, httpsURL, nil)
	if err != nil {
		res.Error = err.Error()
		b, _ := json.Marshal(res)
		return string(b)
	}
	if strings.TrimSpace(bearerToken) != "" {
		req.Header.Set("Authorization", "Bearer "+strings.TrimSpace(bearerToken))
	}
	req.Header.Set("Accept", "application/json")

	t0 := time.Now()
	resp, err := client.Do(req)
	res.LatencyMs = time.Since(t0).Milliseconds()
	if err != nil {
		res.Error = err.Error()
		b, _ := json.Marshal(res)
		return string(b)
	}
	defer resp.Body.Close()

	bodyBytes, _ := io.ReadAll(io.LimitReader(resp.Body, 16*1024))
	res.StatusCode = resp.StatusCode
	res.OK = resp.StatusCode >= 200 && resp.StatusCode < 300
	res.Body = string(bodyBytes)
	if !res.OK {
		res.Error = fmt.Sprintf("HTTP %d", resp.StatusCode)
	}
	b, _ := json.Marshal(res)
	return string(b)
}

// StartWebSocket abre una conexión WSS sobre tsnet (TLS estricto + heartbeat) y reenvía eventos a Kotlin.
func (e *Engine) StartWebSocket(wssURL string, bearerToken string, listener WsEventListener) error {
	if _, err := validateBridgeURL(wssURL, "wss"); err != nil {
		return err
	}
	e.StopWebSocket()

	e.mu.Lock()
	srv := e.srv
	e.mu.Unlock()
	if srv == nil {
		return errors.New("motor tsnet no iniciado")
	}

	ctx, cancel := context.WithCancel(context.Background())
	e.mu.Lock()
	e.wsCancel = cancel
	e.mu.Unlock()

	go func() {
		if listener != nil {
			listener.OnState("connecting", "Conectando WSS por tsnet…")
		}
		dialer := websocket.Dialer{
			NetDialContext:   srv.Dial,
			HandshakeTimeout: 15 * time.Second,
			TLSClientConfig: &tls.Config{
				MinVersion: tls.VersionTLS12,
			},
		}
		headers := http.Header{}
		if strings.TrimSpace(bearerToken) != "" {
			headers.Set("Authorization", "Bearer "+strings.TrimSpace(bearerToken))
		}
		conn, resp, err := dialer.DialContext(ctx, wssURL, headers)
		if err != nil {
			detail := err.Error()
			if resp != nil {
				detail = fmt.Sprintf("HTTP %d: %s", resp.StatusCode, detail)
			}
			if listener != nil {
				listener.OnState("error", detail)
			}
			return
		}
		e.mu.Lock()
		e.wsConn = conn
		e.mu.Unlock()

		defer func() {
			_ = conn.Close()
			e.mu.Lock()
			if e.wsConn == conn {
				e.wsConn = nil
			}
			e.mu.Unlock()
		}()

		if listener != nil {
			listener.OnState("connected", "WSS conectado por tsnet")
		}

		// Suscripción inicial estándar de Nexus IA Bridge
		_ = conn.WriteMessage(websocket.TextMessage, []byte(`{"type":"subscribe","since_seq":0}`))

		// Heartbeat periódico (20 s)
		pingTicker := time.NewTicker(20 * time.Second)
		defer pingTicker.Stop()
		go func() {
			for {
				select {
				case <-ctx.Done():
					return
				case <-pingTicker.C:
					_ = conn.WriteControl(websocket.PingMessage, []byte("ping"), time.Now().Add(5*time.Second))
				}
			}
		}()

		for {
			_, msg, err := conn.ReadMessage()
			if err != nil {
				if ctx.Err() == nil && listener != nil {
					listener.OnState("disconnected", err.Error())
				}
				return
			}
			if listener != nil {
				listener.OnMessage(string(msg))
			}
		}
	}()

	return nil
}

// StopWebSocket cierra la conexión WebSocket activa.
func (e *Engine) StopWebSocket() {
	e.mu.Lock()
	cancel := e.wsCancel
	conn := e.wsConn
	e.wsCancel = nil
	e.wsConn = nil
	e.mu.Unlock()

	if cancel != nil {
		cancel()
	}
	if conn != nil {
		_ = conn.Close()
	}
}

// Reconnect reinicia el motor tsnet conservando la identidad persistida (útil tras cambio WiFi <-> 4G/5G).
func (e *Engine) Reconnect() error {
	_ = e.Close()
	return e.Start()
}

// Close detiene limpiamente el motor tsnet y el WebSocket.
func (e *Engine) Close() error {
	e.StopWebSocket()
	e.mu.Lock()
	cancel := e.watchCancel
	srv := e.srv
	e.watchCancel = nil
	e.srv = nil
	e.status.Connected = false
	e.status.State = "Stopped"
	e.mu.Unlock()

	if cancel != nil {
		cancel()
	}
	if srv != nil {
		return srv.Close()
	}
	return nil
}

// ResetIdentity cierra el motor y borra completamente el estado local del nodo experimental.
func (e *Engine) ResetIdentity() error {
	_ = e.Close()
	e.mu.Lock()
	dir := e.stateDir
	e.status = statusSnapshot{State: "Stopped"}
	e.mu.Unlock()
	if dir != "" {
		return os.RemoveAll(dir)
	}
	return nil
}
