package com.nexusia.mobile

import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.network.BridgeRestClient
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Phase9CloudflareTransportTest {

    private lateinit var server: MockWebServer
    private lateinit var client: BridgeRestClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = BridgeRestClient(OkHttpClient())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun injectsCloudflareServiceTokenHeadersOnlyWhenConfigured() = runTest {
        client.setTransportHeadersProvider {
            mapOf(
                "CF-Access-Client-Id" to "cf-id-poco-f6.access",
                "CF-Access-Client-Secret" to "cf-secret-xyz",
            )
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "service": "Nexus IA Bridge",
                      "version": "0.9.0",
                      "approval_policy": "manual",
                      "auto_all_disabled": true,
                      "cloudflare_enabled": true,
                      "transport_detected": "cloudflare",
                      "capabilities": {}
                    }
                    """.trimIndent()
                )
        )

        val baseUrl = server.url("").toString().trimEnd('/')
        val status = client.getStatus(baseUrl, "nxdev_tok_1234567890")
        val recorded = server.takeRequest()

        assertEquals("cf-id-poco-f6.access", recorded.getHeader("CF-Access-Client-Id"))
        assertEquals("cf-secret-xyz", recorded.getHeader("CF-Access-Client-Secret"))
        assertEquals("Bearer nxdev_tok_1234567890", recorded.getHeader("Authorization"))
        assertEquals("cloudflare", status.transportDetected)
        assertTrue(status.autoAllDisabled)
    }

    @Test
    fun redeemsSingleUseProvisioningCodeAndHandles429RateLimit() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setBody(
                    """
                    {
                      "device": {
                        "id": "dev-abc123",
                        "name": "Poco F6",
                        "transport": "cloudflare",
                        "created_at": "2026-12-21T09:50:00Z",
                        "active": true
                      },
                      "device_token": "nxdev_unique_token_9999"
                    }
                    """.trimIndent()
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setBody("""{"detail":"Demasiados intentos de autenticación fallidos."}""")
        )

        val baseUrl = server.url("").toString().trimEnd('/')
        val resp = client.redeemProvisioningCode(baseUrl, "single-use-code-1234567890", "Poco F6")
        assertEquals("dev-abc123", resp.device.id)
        assertEquals("nxdev_unique_token_9999", resp.deviceToken)

        var rateLimited = false
        try {
            client.getStatus(baseUrl, "bad-token")
        } catch (err: BridgeFailure.AuthError) {
            rateLimited = err.userMessage.contains("Demasiados intentos")
        }
        assertTrue(rateLimited)
    }
}
