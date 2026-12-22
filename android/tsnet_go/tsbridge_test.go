package tsbridge

import (
	"encoding/json"
	"errors"
	"sync"
	"testing"

	"tailscale.com/ipn"
)

type memAndroidStore struct {
	mu   sync.Mutex
	data map[string][]byte
}

func (m *memAndroidStore) ReadState(id string) ([]byte, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	v, ok := m.data[id]
	if !ok {
		return nil, errors.New("NOT_FOUND")
	}
	return v, nil
}

func (m *memAndroidStore) WriteState(id string, data []byte) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	if len(data) == 0 {
		delete(m.data, id)
		return nil
	}
	cp := make([]byte, len(data))
	copy(cp, data)
	m.data[id] = cp
	return nil
}

func TestAndroidStateStoreAdapterRoundTrip(t *testing.T) {
	inner := &memAndroidStore{data: map[string][]byte{}}
	adapter := &androidStateStoreAdapter{inner: inner}

	if _, err := adapter.ReadState(ipn.StateKey("missing")); !errors.Is(err, ipn.ErrStateNotExist) {
		t.Fatalf("esperaba ErrStateNotExist, obtuve: %v", err)
	}

	payload := []byte("encrypted-wireguard-state")
	if err := adapter.WriteState(ipn.StateKey("machine"), payload); err != nil {
		t.Fatalf("WriteState falló: %v", err)
	}
	got, err := adapter.ReadState(ipn.StateKey("machine"))
	if err != nil || string(got) != string(payload) {
		t.Fatalf("ReadState devolvió (%q, %v), esperaba %q", string(got), err, string(payload))
	}

	if err := adapter.WriteState(ipn.StateKey("machine"), nil); err != nil {
		t.Fatalf("borrado de estado falló: %v", err)
	}
	if _, err := adapter.ReadState(ipn.StateKey("machine")); !errors.Is(err, ipn.ErrStateNotExist) {
		t.Fatalf("tras borrar esperaba ErrStateNotExist, obtuve: %v", err)
	}
}

func TestValidateUrlsRejectInsecureSchemesAndUserInfo(t *testing.T) {
	if _, err := validateHttpsURL("http://desktop.tail.ts.net/api/v1/status"); err == nil {
		t.Fatal("debe rechazar http:// en claro")
	}
	if _, err := validateHttpsURL("https://user:pass@desktop.tail.ts.net/api/v1/status"); err == nil {
		t.Fatal("debe rechazar credenciales embebidas en URL")
	}
	if _, err := validateHttpsURL("https://desktop.tail.ts.net/api/v1/status"); err != nil {
		t.Fatalf("URL HTTPS válida rechazada: %v", err)
	}
	if _, err := validateWssURL("ws://desktop.tail.ts.net/api/v1/ws"); err == nil {
		t.Fatal("debe rechazar ws:// en claro")
	}
	if _, err := validateWssURL("wss://desktop.tail.ts.net/api/v1/ws"); err != nil {
		t.Fatalf("URL WSS válida rechazada: %v", err)
	}
}

func TestEngineRejectsRequestWhenNotStarted(t *testing.T) {
	eng := NewEngine(t.TempDir(), "nexus-test", nil)
	raw := eng.HttpRequest("GET", "https://desktop.tail.ts.net/api/v1/status", "{}", "", 5)
	var dto httpResponseDTO
	if err := json.Unmarshal([]byte(raw), &dto); err != nil {
		t.Fatalf("JSON inválido: %v", err)
	}
	if dto.ErrorKind != "NOT_STARTED" {
		t.Fatalf("esperaba NOT_STARTED, obtuve %q", dto.ErrorKind)
	}
}
