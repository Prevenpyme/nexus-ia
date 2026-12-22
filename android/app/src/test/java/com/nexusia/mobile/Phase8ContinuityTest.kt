package com.nexusia.mobile

import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.model.ContinueWithContextRequestDto
import com.nexusia.mobile.data.network.BridgeRestClient
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Phase8ContinuityTest {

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
    fun parsesContinuitySummaryAndActivityGuardStates() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "project_id": "sandbox-pruebas",
                      "project_name": "Sandbox de Pruebas",
                      "continuity_enabled": true,
                      "hook_installed": true,
                      "context_status": "fresh",
                      "revision": 3,
                      "updated_at": "2026-12-20T17:10:00Z",
                      "updated_by": "desktop",
                      "current_objective": "Validar continuidad real",
                      "completed_tasks": ["Crear módulo base"],
                      "pending_tasks": ["Añadir validación final"],
                      "next_step": "Ejecutar prueba desde móvil",
                      "git_is_repo": true,
                      "git_branch": "main",
                      "git_changed_count": 2,
                      "activity_guard": {
                        "state": "desktop_confirmed",
                        "label": "Actividad de Desktop confirmada",
                        "detail": "Hook oficial activo.",
                        "blocks_writes": true,
                        "allows_read_only": true,
                        "desktop_guaranteed_inactive": false
                      }
                    }
                    """.trimIndent()
                )
        )

        val baseUrl = server.url("").toString().trimEnd('/')
        val summary = client.getProjectContinuity(baseUrl, "tok-test-1234567890", "sandbox-pruebas")

        assertTrue(summary.continuityEnabled)
        assertEquals("fresh", summary.contextStatus)
        assertEquals("desktop", summary.updatedBy)
        assertEquals(1, summary.pendingTasks.size)
        assertEquals("desktop_confirmed", summary.activityGuard.state)
        assertTrue(summary.activityGuard.blocksWrites)
        assertFalse(summary.activityGuard.desktopGuaranteedInactive)
    }

    @Test
    fun previewsAndActivatesContinuityOptIn() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "project_id": "sandbox-pruebas",
                      "project_name": "Sandbox",
                      "already_enabled": false,
                      "hook_installed": false,
                      "files": [
                        {"path": ".nexus/CONTEXTO.md", "action": "create", "description": "Contexto compartido"},
                        {"path": ".agents/hooks.json", "action": "merge_non_destructive", "description": "Hook oficial"}
                      ],
                      "warnings": []
                    }
                    """.trimIndent()
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "project_id": "sandbox-pruebas",
                      "enabled": true,
                      "hook_installed": true,
                      "created_files": [".nexus/CONTEXTO.md"],
                      "modified_files": [".agents/hooks.json"],
                      "preserved_files": [],
                      "revision": 1,
                      "updated_at": "2026-12-20T17:12:00Z"
                    }
                    """.trimIndent()
                )
        )

        val baseUrl = server.url("").toString().trimEnd('/')
        val pv = client.previewProjectContinuity(baseUrl, "tok-test-1234567890", "sandbox-pruebas")
        assertEquals(2, pv.files.size)
        assertEquals("merge_non_destructive", pv.files[1].action)

        val act = client.activateProjectContinuity(baseUrl, "tok-test-1234567890", "sandbox-pruebas")
        assertTrue(act.enabled)
        assertTrue(act.hookInstalled)
    }

    @Test
    fun continueWithContextReturnsDesktopContinuityKindAndHandles409Conflict() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(409)
                .setBody("""{"detail":"Bloqueo preventivo (Actividad de Desktop confirmada)"}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(202)
                .setBody(
                    """
                    {
                      "conversation": {
                        "id": "conv-cont-1",
                        "project_id": "sandbox-pruebas",
                        "title": "Continuidad · Sandbox",
                        "source_origin": "desktop_context_continuity",
                        "conversation_kind": "desktop_context_continuity"
                      },
                      "job": {
                        "id": "job-cont-1",
                        "conversation_id": "conv-cont-1",
                        "project_id": "sandbox-pruebas",
                        "status": "running"
                      },
                      "deduplicated": false,
                      "queued": false,
                      "context_status": "fresh",
                      "package_chars": 1420,
                      "truncated": false
                    }
                    """.trimIndent()
                )
        )

        val baseUrl = server.url("").toString().trimEnd('/')
        var conflictCaught = false
        try {
            client.continueProjectWithContext(
                baseUrl,
                "tok-test-1234567890",
                "sandbox-pruebas",
                ContinueWithContextRequestDto(instruction = "Continúa la tarea"),
            )
        } catch (_: BridgeFailure.ConflictError) {
            conflictCaught = true
        }
        assertTrue(conflictCaught)

        val resp = client.continueProjectWithContext(
            baseUrl,
            "tok-test-1234567890",
            "sandbox-pruebas",
            ContinueWithContextRequestDto(
                instruction = "Continúa la tarea",
                allowDespiteActivityWarning = true,
            ),
        )
        assertEquals("desktop_context_continuity", resp.conversation.conversationKind)
        assertEquals(1420, resp.packageChars)
    }
}
