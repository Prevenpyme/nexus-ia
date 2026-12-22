package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

func TestWriteStatusAtomic(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "status.json")
	in := statusFileDTO{
		State:     "Running",
		DNSName:   "nexus-ia-pc.tail1234.ts.net",
		SelfIP:    "100.64.0.10",
		UserLogin: "usuario@example.com",
		Connected: true,
		Peers: []peerDTO{
			{Hostname: "nexus-ia-mobile", OS: "android", IP: "100.64.0.20", Online: true},
		},
	}
	writeStatusAtomic(path, in)

	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("expected status file, got error: %v", err)
	}
	var out statusFileDTO
	if err := json.Unmarshal(raw, &out); err != nil {
		t.Fatalf("invalid json: %v", err)
	}
	if out.DNSName != in.DNSName || !out.Connected || len(out.Peers) != 1 || out.UpdatedAt == "" {
		t.Fatalf("unexpected decoded status: %+v", out)
	}
}
