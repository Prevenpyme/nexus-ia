// Package tsbridge encapsula Tailscale tsnet para Nexus IA Mobile (Fase 11B).
//
// Garantías de diseño y seguridad:
// - Sin VpnService ni proxy local abierto a otras apps: todo el tráfico REST, descargas y WSS
//   viaja en memoria a través de tsnet.Server (WireGuard + gVisor netstack).
// - Sin claves de autenticación embebidas: utiliza el flujo oficial BrowseToURL de Tailscale.
// - Validación estricta de certificados TLS 1.2+ (jamás InsecureSkipVerify).
// - Soporta ipn.StateStore cifrado respaldado por Android Keystore (AES-256-GCM).
package tsbridge

import (
	"bytes"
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

// AndroidStateStore permite almacenar el estado criptográfico de tsnet cifrado con Android Keystore.
// ReadState devuelve (nil, error con texto "NOT_FOUND") si la clave no existe.
// WriteState borra la clave si data está vacío o nil.
type AndroidStateStore interface {
	ReadState(id string) ([]byte, error)
	WriteState(id string, data []byte) error
}

// WsEventListener recibe eventos WebSocket reales desde Go hacia Kotlin (gomobile).
type WsEventListener interface {
	OnOpen()
	OnMessage(text string)
	OnClosed(code int, reason string)
	OnFailure(httpStatusCode int, detail string)
}

type androidStateStoreAdapter struct {
	mu    sync.Mutex
	inner AndroidStateStore
}

func (a *androidStateStoreAdapter) ReadState(id ipn.StateKey) ([]byte, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	bs, err := a.inner.ReadState(string(id))
	if err != nil {
		if strings.Contains(err.Error(), "NOT_FOUND") {
			return nil, ipn.ErrStateNotExist
		}
		return nil, err
	}
	if len(bs) == 0 {
		return nil, ipn.ErrStateNotExist
	}
	return bs, nil
}

func (a *androidStateStoreAdapter) WriteState(id ipn.StateKey, bs []byte) error {
	a.mu.Lock()
	defer a.mu.Unlock()
	return a.inner.WriteState(string(id), bs)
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

var registerNetmonOnce sync.Once

// RegisterAndroidNetworkProvider registra el proveedor oficial de interfaces en tailscale.com/net/netmon.
func RegisterAndroidNetworkProvider(provider AndroidNetworkProvider) {
	if provider == nil {
		return
	}
	registerNetmonOnce.Do(func() {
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
	})
}

type statusSnapshot struct {
	State       string `json:"state"`
	AuthURL     string `json:"auth_url"`
	NodeName    string `json:"node_name"`
	TailscaleIP string `json:"tailscale_ip"`
	Connected   bool   `json:"connected"`
	LastError   string `json:"last_error"`
}

type httpResponseDTO struct {
	StatusCode int    `json:"status_code"`
	Body       string `json:"body"`
	LatencyMs  int64  `json:"latency_ms"`
	Error      string `json:"error"`
	ErrorKind  string `json:"error_kind"`
}

type downloadResultDTO struct {
	OK           bool   `json:"ok"`
	StatusCode   int    `json:"status_code"`
	BytesWritten int64  `json:"bytes_written"`
	Error        string `json:"error"`
	ErrorKind    string `json:"error_kind"`
}

// Engine gestiona el ciclo de vida de un único nodo tsnet en userspace.
type Engine struct {
	mu           sync.Mutex
	wsWriteMu    sync.Mutex
	stateDir     string
	hostname     string
	secureStore  AndroidStateStore
	srv          *tsnet.Server
	httpClient   *http.Client
	watchCancel  context.CancelFunc
	wsCancel     context.CancelFunc
	wsConn       *websocket.Conn
	status       statusSnapshot
}

// NewEngine crea una instancia del motor tsnet con StateStore cifrado opcional.
func NewEngine(stateDir string, hostname string, secureStore AndroidStateStore) *Engine {
	cleanHost := strings.TrimSpace(hostname)
	if cleanHost == "" {
		cleanHost = "nexus-ia-mobile"
	}
	return &Engine{
		stateDir:    filepath.Clean(stateDir),
		hostname:    cleanHost,
		secureStore: secureStore,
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
	// y desactivamos el envío de logs de telemetría a Tailscale.
	_ = os.Setenv("TS_LOGS_DIR", logsDir)
	_ = os.Setenv("TS_NO_LOGS_NO_SUPPORT", "true")
	_ = os.Setenv("HOME", e.stateDir)
	_ = os.Setenv("XDG_CONFIG_HOME", e.stateDir)
	_ = os.Setenv("XDG_CACHE_HOME", e.stateDir)
	_ = os.Setenv("TMPDIR", tmpDir)

	srv := &tsnet.Server{
		Dir:      e.stateDir,
		Hostname: e.hostname,
		Logf:     func(format string, args ...any) {}, // Evita registrar secretos
	}
	if e.secureStore != nil {
		srv.Store = &androidStateStoreAdapter{inner: e.secureStore}
	}

	if err := srv.Start(); err != nil {
		e.status.State = "Error"
		e.status.LastError = err.Error()
		return err
	}

	// Cliente HTTP con TLS 1.2+ estricto en memoria sobre srv.Dial (sin proxy local abierto).
	transport := &http.Transport{
		DialContext: srv.Dial,
		TLSClientConfig: &tls.Config{
			MinVersion: tls.VersionTLS12,
		},
		MaxIdleConns:        16,
		IdleConnTimeout:     60 * time.Second,
		TLSHandshakeTimeout: 20 * time.Second,
	}
	e.httpClient = &http.Client{Transport: transport}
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
			if e.status.Connected {
				e.status.AuthURL = ""
				e.status.LastError = ""
			}
		}
		if n.BrowseToURL != nil && *n.BrowseToURL != "" {
			e.status.AuthURL = *n.BrowseToURL
			if e.status.State == "Starting" || e.status.State == "" {
				e.status.State = "NeedsLogin"
			}
		}
		if n.ErrMessage != nil && *n.ErrMessage != "" {
			e.status.LastError = *n.ErrMessage
		}
		isRunning := e.status.Connected
		e.mu.Unlock()

		if isRunning {
			if st, err := lc.StatusWithoutPeers(ctx); err == nil && st != nil {
				e.mu.Lock()
				if st.Self != nil {
					e.status.NodeName = strings.TrimSuffix(st.Self.DNSName, ".")
				}
				for _, ip := range st.TailscaleIPs {
					if ip.Is4() {
						e.status.TailscaleIP = ip.String()
						break
					}
				}
				e.mu.Unlock()
			}
		}
	}
}

func (e *Engine) setError(msg string) {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.status.LastError = msg
}

// GetStatusJSON devuelve el estado actual del nodo tsnet en JSON.
func (e *Engine) GetStatusJSON() string {
	e.mu.Lock()
	snap := e.status
	e.mu.Unlock()
	b, _ := json.Marshal(snap)
	return string(b)
}

func validateHttpsURL(rawURL string) (*url.URL, error) {
	u, err := url.Parse(strings.TrimSpace(rawURL))
	if err != nil || u.Scheme != "https" || u.Host == "" {
		return nil, errors.New("solo se permiten URLs HTTPS válidas")
	}
	if u.User != nil {
		return nil, errors.New("no se permiten credenciales en la URL")
	}
	return u, nil
}

func validateWssURL(rawURL string) (*url.URL, error) {
	u, err := url.Parse(strings.TrimSpace(rawURL))
	if err != nil || u.Scheme != "wss" || u.Host == "" {
		return nil, errors.New("solo se permiten URLs WSS seguras")
	}
	if u.User != nil {
		return nil, errors.New("no se permiten credenciales en la URL")
	}
	return u, nil
}

func parseHeadersJSON(headersJSON string) (map[string]string, error) {
	trimmed := strings.TrimSpace(headersJSON)
	if trimmed == "" || trimmed == "{}" {
		return map[string]string{}, nil
	}
	var out map[string]string
	if err := json.Unmarshal([]byte(trimmed), &out); err != nil {
		return nil, fmt.Errorf("cabeceras JSON inválidas: %w", err)
	}
	return out, nil
}

func classifyNetError(err error) string {
	if err == nil {
		return ""
	}
	msg := strings.ToLower(err.Error())
	switch {
	case strings.Contains(msg, "x509") || strings.Contains(msg, "tls") || strings.Contains(msg, "certificate"):
		return "TLS_ERROR"
	case strings.Contains(msg, "no such host") || strings.Contains(msg, "dns"):
		return "DNS_UNRESOLVED"
	case strings.Contains(msg, "timeout") || strings.Contains(msg, "deadline exceeded") || strings.Contains(msg, "refused") || strings.Contains(msg, "unreachable"):
		return "TIMEOUT_OR_UNREACHABLE"
	default:
		return "GENERIC"
	}
}

// HttpRequest ejecuta una petición HTTPS (GET, POST, PATCH, DELETE) sobre tsnet con TLS estricto.
func (e *Engine) HttpRequest(method string, rawURL string, headersJSON string, bodyText string, timeoutSeconds int) string {
	start := time.Now()
	res := httpResponseDTO{}

	e.mu.Lock()
	client := e.httpClient
	e.mu.Unlock()
	if client == nil {
		res.Error = "Motor tsnet no iniciado"
		res.ErrorKind = "NOT_STARTED"
		return marshalJSON(res)
	}

	if _, err := validateHttpsURL(rawURL); err != nil {
		res.Error = err.Error()
		res.ErrorKind = "INVALID_URL"
		return marshalJSON(res)
	}

	headers, err := parseHeadersJSON(headersJSON)
	if err != nil {
		res.Error = err.Error()
		res.ErrorKind = "INVALID_HEADERS"
		return marshalJSON(res)
	}

	m := strings.ToUpper(strings.TrimSpace(method))
	switch m {
	case http.MethodGet, http.MethodPost, http.MethodPatch, http.MethodDelete:
	default:
		res.Error = "método HTTP no permitido"
		res.ErrorKind = "INVALID_METHOD"
		return marshalJSON(res)
	}

	if timeoutSeconds <= 0 {
		timeoutSeconds = 30
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutSeconds)*time.Second)
	defer cancel()

	var bodyReader io.Reader
	if m == http.MethodPost || m == http.MethodPatch {
		bodyReader = bytes.NewBufferString(bodyText)
	}
	req, err := http.NewRequestWithContext(ctx, m, strings.TrimSpace(rawURL), bodyReader)
	if err != nil {
		res.Error = err.Error()
		res.ErrorKind = "GENERIC"
		return marshalJSON(res)
	}
	for k, v := range headers {
		if strings.TrimSpace(k) != "" && strings.TrimSpace(v) != "" {
			req.Header.Set(k, v)
		}
	}

	resp, err := client.Do(req)
	res.LatencyMs = time.Since(start).Milliseconds()
	if err != nil {
		res.Error = err.Error()
		res.ErrorKind = classifyNetError(err)
		return marshalJSON(res)
	}
	defer resp.Body.Close()

	// Límite defensivo de lectura de texto JSON (10 MB)
	bodyBytes, err := io.ReadAll(io.LimitReader(resp.Body, 10*1024*1024))
	if err != nil {
		res.StatusCode = resp.StatusCode
		res.Error = err.Error()
		res.ErrorKind = "GENERIC"
		return marshalJSON(res)
	}
	res.StatusCode = resp.StatusCode
	res.Body = string(bodyBytes)
	return marshalJSON(res)
}

// HttpGetBytes descarga un recurso binario en memoria (imágenes/PDFs) respetando maxBytes.
func (e *Engine) HttpGetBytes(rawURL string, headersJSON string, maxBytes int64, timeoutSeconds int) ([]byte, error) {
	e.mu.Lock()
	client := e.httpClient
	e.mu.Unlock()
	if client == nil {
		return nil, errors.New("NOT_STARTED: motor tsnet no iniciado")
	}
	if _, err := validateHttpsURL(rawURL); err != nil {
		return nil, err
	}
	headers, err := parseHeadersJSON(headersJSON)
	if err != nil {
		return nil, err
	}
	if maxBytes <= 0 {
		maxBytes = 15 * 1024 * 1024
	}
	if timeoutSeconds <= 0 {
		timeoutSeconds = 45
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutSeconds)*time.Second)
	defer cancel()

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, strings.TrimSpace(rawURL), nil)
	if err != nil {
		return nil, err
	}
	for k, v := range headers {
		if strings.TrimSpace(k) != "" && strings.TrimSpace(v) != "" {
			req.Header.Set(k, v)
		}
	}
	resp, err := client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("%s: %w", classifyNetError(err), err)
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		errBody, _ := io.ReadAll(io.LimitReader(resp.Body, 4096))
		return nil, fmt.Errorf("HTTP_%d: %s", resp.StatusCode, strings.TrimSpace(string(errBody)))
	}
	if resp.ContentLength > maxBytes {
		return nil, fmt.Errorf("TOO_LARGE: el archivo excede el límite (%d bytes)", maxBytes)
	}
	data, err := io.ReadAll(io.LimitReader(resp.Body, maxBytes+1))
	if err != nil {
		return nil, err
	}
	if int64(len(data)) > maxBytes {
		return nil, fmt.Errorf("TOO_LARGE: el archivo excede el límite (%d bytes)", maxBytes)
	}
	return data, nil
}

// DownloadToFile descarga un archivo en streaming sobre tsnet directamente a disco (sin cargar todo en RAM).
func (e *Engine) DownloadToFile(rawURL string, headersJSON string, destPath string, maxBytes int64, timeoutSeconds int) string {
	res := downloadResultDTO{}
	e.mu.Lock()
	client := e.httpClient
	e.mu.Unlock()
	if client == nil {
		res.Error = "Motor tsnet no iniciado"
		res.ErrorKind = "NOT_STARTED"
		return marshalJSON(res)
	}
	if _, err := validateHttpsURL(rawURL); err != nil {
		res.Error = err.Error()
		res.ErrorKind = "INVALID_URL"
		return marshalJSON(res)
	}
	headers, err := parseHeadersJSON(headersJSON)
	if err != nil {
		res.Error = err.Error()
		res.ErrorKind = "INVALID_HEADERS"
		return marshalJSON(res)
	}
	if maxBytes <= 0 {
		maxBytes = 200 * 1024 * 1024
	}
	if timeoutSeconds <= 0 {
		timeoutSeconds = 180
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutSeconds)*time.Second)
	defer cancel()

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, strings.TrimSpace(rawURL), nil)
	if err != nil {
		res.Error = err.Error()
		res.ErrorKind = "GENERIC"
		return marshalJSON(res)
	}
	for k, v := range headers {
		if strings.TrimSpace(k) != "" && strings.TrimSpace(v) != "" {
			req.Header.Set(k, v)
		}
	}
	resp, err := client.Do(req)
	if err != nil {
		res.Error = err.Error()
		res.ErrorKind = classifyNetError(err)
		return marshalJSON(res)
	}
	defer resp.Body.Close()

	res.StatusCode = resp.StatusCode
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		errBody, _ := io.ReadAll(io.LimitReader(resp.Body, 4096))
		res.Error = strings.TrimSpace(string(errBody))
		res.ErrorKind = "HTTP_ERROR"
		return marshalJSON(res)
	}

	outFile, err := os.Create(filepath.Clean(destPath))
	if err != nil {
		res.Error = err.Error()
		res.ErrorKind = "IO_ERROR"
		return marshalJSON(res)
	}
	written, copyErr := io.Copy(outFile, io.LimitReader(resp.Body, maxBytes))
	closeErr := outFile.Close()
	if copyErr != nil {
		_ = os.Remove(destPath)
		res.Error = copyErr.Error()
		res.ErrorKind = "GENERIC"
		return marshalJSON(res)
	}
	if closeErr != nil {
		res.Error = closeErr.Error()
		res.ErrorKind = "IO_ERROR"
		return marshalJSON(res)
	}
	res.OK = true
	res.BytesWritten = written
	return marshalJSON(res)
}

// StartWebSocket abre una conexión WSS segura directamente sobre tsnet.Server.Dial.
func (e *Engine) StartWebSocket(wssURL string, headersJSON string, listener WsEventListener) error {
	e.StopWebSocket()

	e.mu.Lock()
	srv := e.srv
	e.mu.Unlock()
	if srv == nil {
		return errors.New("motor tsnet no iniciado")
	}
	if _, err := validateWssURL(wssURL); err != nil {
		return err
	}
	headersMap, err := parseHeadersJSON(headersJSON)
	if err != nil {
		return err
	}

	ctx, cancel := context.WithCancel(context.Background())
	e.mu.Lock()
	e.wsCancel = cancel
	e.mu.Unlock()

	go func() {
		dialer := &websocket.Dialer{
			NetDialContext: srv.Dial,
			TLSClientConfig: &tls.Config{
				MinVersion: tls.VersionTLS12,
			},
			HandshakeTimeout: 20 * time.Second,
		}
		reqHeaders := http.Header{}
		for k, v := range headersMap {
			if strings.TrimSpace(k) != "" && strings.TrimSpace(v) != "" {
				reqHeaders.Set(k, v)
			}
		}

		conn, resp, err := dialer.DialContext(ctx, strings.TrimSpace(wssURL), reqHeaders)
		if err != nil {
			code := 0
			if resp != nil {
				code = resp.StatusCode
			}
			if listener != nil && ctx.Err() == nil {
				listener.OnFailure(code, err.Error())
			}
			return
		}

		e.mu.Lock()
		e.wsConn = conn
		e.mu.Unlock()

		if listener != nil {
			listener.OnOpen()
		}

		// Heartbeat Ping cada 20 s
		pingDone := make(chan struct{})
		go func() {
			ticker := time.NewTicker(20 * time.Second)
			defer ticker.Stop()
			for {
				select {
				case <-ctx.Done():
					return
				case <-pingDone:
					return
				case <-ticker.C:
					e.wsWriteMu.Lock()
					_ = conn.WriteControl(websocket.PingMessage, []byte("hb"), time.Now().Add(5*time.Second))
					e.wsWriteMu.Unlock()
				}
			}
		}()

		for {
			_, msg, readErr := conn.ReadMessage()
			if readErr != nil {
				close(pingDone)
				e.mu.Lock()
				if e.wsConn == conn {
					e.wsConn = nil
				}
				e.mu.Unlock()
				if ctx.Err() != nil {
					return
				}
				if closeErr, ok := readErr.(*websocket.CloseError); ok {
					if listener != nil {
						listener.OnClosed(closeErr.Code, closeErr.Text)
					}
				} else if listener != nil {
					listener.OnFailure(0, readErr.Error())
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

// SendWebSocket envía un frame de texto (ej. subscribe con since_seq) de forma segura.
func (e *Engine) SendWebSocket(text string) error {
	e.mu.Lock()
	conn := e.wsConn
	e.mu.Unlock()
	if conn == nil {
		return errors.New("WebSocket no conectado")
	}
	e.wsWriteMu.Lock()
	defer e.wsWriteMu.Unlock()
	_ = conn.SetWriteDeadline(time.Now().Add(10 * time.Second))
	return conn.WriteMessage(websocket.TextMessage, []byte(text))
}

// StopWebSocket cierra la conexión WSS activa sin detener el nodo tsnet.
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
		e.wsWriteMu.Lock()
		_ = conn.WriteControl(
			websocket.CloseMessage,
			websocket.FormatCloseMessage(websocket.CloseNormalClosure, "Cierre solicitado"),
			time.Now().Add(2*time.Second),
		)
		e.wsWriteMu.Unlock()
		_ = conn.Close()
	}
}

// Reconnect reinicia suavemente el motor tsnet conservando la identidad persistente.
func (e *Engine) Reconnect() error {
	e.Close()
	return e.Start()
}

// Close detiene WebSockets y apaga tsnet limpiamente conservando la identidad en disco/Keystore.
func (e *Engine) Close() {
	e.StopWebSocket()

	e.mu.Lock()
	cancel := e.watchCancel
	srv := e.srv
	e.watchCancel = nil
	e.srv = nil
	e.httpClient = nil
	e.status.State = "Stopped"
	e.status.Connected = false
	e.mu.Unlock()

	if cancel != nil {
		cancel()
	}
	if srv != nil {
		_ = srv.Close()
	}
}

// ResetIdentity detiene el motor y elimina el directorio de estado local (la app limpia también su Keystore).
func (e *Engine) ResetIdentity() error {
	e.Close()
	e.mu.Lock()
	dir := e.stateDir
	e.status = statusSnapshot{State: "Stopped"}
	e.mu.Unlock()

	if dir == "" {
		return nil
	}
	return os.RemoveAll(dir)
}

func marshalJSON(v any) string {
	b, _ := json.Marshal(v)
	return string(b)
}
