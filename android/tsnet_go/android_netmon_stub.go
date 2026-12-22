//go:build !android

package tsbridge

func updateAndroidDefaultRoute(ifName string, gateway string) {
	// No-op fuera de Android (pruebas unitarias en Windows/Linux).
}
