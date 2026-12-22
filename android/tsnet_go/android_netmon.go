//go:build android

package tsbridge

import "tailscale.com/net/netmon"

func updateAndroidDefaultRoute(ifName string, gateway string) {
	netmon.UpdateLastKnownDefaultRouteInterface(ifName)
	if gateway != "" {
		netmon.UpdateLastKnownDefaultGateway(gateway)
	}
}
