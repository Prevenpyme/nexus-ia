package com.nexusia.mobile

import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.network.BridgeRestClient
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BridgeRestClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: BridgeRestClient
    private val testToken = "nexus_mobile_unit_test_token_0123456789abcdef"

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = BridgeRestClient()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun sendsBearerHeaderAndParsesDeduplicatedInstruction() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(202).setBody(
                """{"job":{"id":"j1","conversation_id":"c1","project_id":"p1","status":"queued","instruction_text":"Hola"},"deduplicated":true}"""
            )
        )
        val baseUrl = server.url("").toString().trimEnd('/')
        val res = client.sendInstruction(baseUrl, testToken, "c1", "Hola", "req-uuid-1")

        val recorded = server.takeRequest()
        assertEquals("Bearer $testToken", recorded.getHeader("Authorization"))
        assertTrue(recorded.body.readUtf8().contains("req-uuid-1"))
        assertTrue(res.deduplicated)
        assertEquals("j1", res.job.id)
    }

    @Test
    fun approvalDecisionOnlyAllowsAllowOnceOrReject() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"a1","job_id":"j1","conversation_id":"c1","tool_name":"run_command","title":"echo ok","status":"approved","decision":"allow_once"}"""
            )
        )
        val baseUrl = server.url("").toString().trimEnd('/')
        client.decideApproval(baseUrl, testToken, "a1", allowOnce = true)
        val reqBody = server.takeRequest().body.readUtf8()
        assertTrue(reqBody.contains("allow_once"))
        assertFalse(reqBody.contains("allow_always"))
    }

    @Test
    fun classifies401And403And409Properly() = runTest {
        val baseUrl = server.url("").toString().trimEnd('/')

        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"detail":"Token inválido"}"""))
        val err401 = runCatching { client.getStatus(baseUrl, testToken) }.exceptionOrNull()
        assertTrue(err401 is BridgeFailure.AuthError)

        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"detail":"Dispositivo denegado"}"""))
        val err403 = runCatching { client.getStatus(baseUrl, testToken) }.exceptionOrNull()
        assertTrue(err403 is BridgeFailure.AuthorizationError)

        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"detail":"Workspace ocupado"}"""))
        val err409 = runCatching { client.getStatus(baseUrl, testToken) }.exceptionOrNull()
        assertTrue(err409 is BridgeFailure.ConflictError)
    }

    @Test
    fun sendsVoiceInputSourceWithClientRequestId() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(202).setBody(
                """{"job":{"id":"j2","conversation_id":"c1","project_id":"p1","status":"queued","instruction_text":"Resume el estado"},"deduplicated":false}"""
            )
        )
        val baseUrl = server.url("").toString().trimEnd('/')
        val res = client.sendInstruction(
            baseUrl = baseUrl,
            token = testToken,
            conversationId = "c1",
            text = "Resume el estado",
            clientRequestId = "voice-req-uuid-99",
            inputSource = "voice",
        )

        val recorded = server.takeRequest()
        val body = recorded.body.readUtf8()
        assertEquals("Bearer $testToken", recorded.getHeader("Authorization"))
        assertTrue(body.contains("\"input_source\":\"voice\""))
        assertTrue(body.contains("\"client_request_id\":\"voice-req-uuid-99\""))
        assertFalse(res.deduplicated)
        assertEquals("j2", res.job.id)
    }

    @Test
    fun classifies502AsBridgeStoppedAndSendsEnqueueIfBusyFlag() = runTest {
        val baseUrl = server.url("").toString().trimEnd('/')

        server.enqueue(MockResponse().setResponseCode(502).setBody("Bad Gateway"))
        val err502 = runCatching { client.getStatus(baseUrl, testToken) }.exceptionOrNull()
        assertTrue(err502 is BridgeFailure.BridgeStoppedError)
        server.takeRequest() // Consumir la petición GET /api/v1/status anterior

        server.enqueue(
            MockResponse().setResponseCode(202).setBody(
                """{"job":{"id":"j3","conversation_id":"c1","project_id":"p1","status":"queued","queue_position":2,"instruction_text":"Encolada"},"deduplicated":false,"queued":true}"""
            )
        )
        val res = client.sendInstruction(
            baseUrl = baseUrl,
            token = testToken,
            conversationId = "c1",
            text = "Encolada",
            clientRequestId = "req-q-2",
            enqueueIfBusy = true,
        )
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"enqueue_if_busy\":true"))
        assertTrue(res.queued)
        assertEquals(2, res.job.queuePosition)
    }
}
