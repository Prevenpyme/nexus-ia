package com.nexusia.mobile

import com.nexusia.mobile.data.network.BridgeWebSocketManager
import com.nexusia.mobile.data.network.ReconnectBackoffPolicy
import com.nexusia.mobile.data.security.ServerUrlValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerUrlAndPolicyTest {
    @Test
    fun rejectsCleartextHttpAndEmbeddedCredentials() {
        assertTrue(ServerUrlValidator.normalizeHttpsUrl("http://100.120.112.46:8765").isFailure)
        assertTrue(ServerUrlValidator.normalizeHttpsUrl("https://user:pass@desktop.ts.net").isFailure)
        assertTrue(ServerUrlValidator.normalizeHttpsUrl("").isFailure)
        assertTrue(ServerUrlValidator.normalizeHttpsUrl("ftp://desktop.ts.net").isFailure)
    }

    @Test
    fun acceptsAndNormalizesValidHttpsUrl() {
        val ok = ServerUrlValidator.normalizeHttpsUrl("https://desktop-j9dm6jh.tailfe2bd9.ts.net/").getOrThrow()
        assertEquals("https://desktop-j9dm6jh.tailfe2bd9.ts.net", ok)

        val customPort = ServerUrlValidator.normalizeHttpsUrl("https://desktop.ts.net:8443/").getOrThrow()
        assertEquals("https://desktop.ts.net:8443", customPort)
    }

    @Test
    fun webSocketUrlEnforcesWss() {
        assertEquals(
            "wss://desktop.ts.net/api/v1/ws",
            BridgeWebSocketManager.toWssUrl("https://desktop.ts.net/")
        )
        var threw = false
        try {
            BridgeWebSocketManager.toWssUrl("http://desktop.ts.net")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun reconnectBackoffIsProgressiveAndCapped() {
        assertEquals(1, ReconnectBackoffPolicy.delaySecondsForAttempt(1))
        assertEquals(2, ReconnectBackoffPolicy.delaySecondsForAttempt(2))
        assertEquals(4, ReconnectBackoffPolicy.delaySecondsForAttempt(3))
        assertEquals(8, ReconnectBackoffPolicy.delaySecondsForAttempt(4))
        assertEquals(15, ReconnectBackoffPolicy.delaySecondsForAttempt(5))
        assertEquals(15, ReconnectBackoffPolicy.delaySecondsForAttempt(10))
    }
}
