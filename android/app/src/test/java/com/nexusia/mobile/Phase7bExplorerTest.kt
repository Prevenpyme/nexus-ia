package com.nexusia.mobile

import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.network.BridgeRestClient
import com.nexusia.mobile.ui.components.SyntaxHighlighter
import com.nexusia.mobile.ui.components.formatFileSizeEs
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Phase7bExplorerTest {
    private lateinit var server: MockWebServer
    private lateinit var client: BridgeRestClient
    private val token = "nexus_mobile_phase7b_unit_token_0123456789abcdef"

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
    fun syntaxHighlighterAndFileSizeFormatterWorkProperly() {
        val kt = SyntaxHighlighter.highlightCode("fun main() { val x = 42 // comentario\n val s = \"hola\" }", "kotlin")
        assertTrue(kt.spanStyles.size >= 4)

        val diff = SyntaxHighlighter.highlightDiff("--- a/f.py\n+++ b/f.py\n@@ -1 +1 @@\n-old\n+new")
        assertTrue(diff.spanStyles.size >= 5)

        assertEquals("512 B", formatFileSizeEs(512))
        assertEquals("4 KB", formatFileSizeEs(4096))
        assertEquals("2.00 MB", formatFileSizeEs(2L * 1024L * 1024L))
    }

    @Test
    fun explorerClientFetchesTreeFileGitDiffAndDownloadOverBearerAuth() = runTest {
        val baseUrl = server.url("").toString().trimEnd('/')

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"project_id":"novacaeweb","current_path":"","parent_path":null,"entries":[{"name":"README.md","path":"README.md","is_dir":false,"size_bytes":120,"modified_at":"2026-12-20T15:00:00Z","language":"markdown","is_markdown":true}],"hidden_sensitive_count":1}"""
            )
        )
        val tree = client.getProjectTree(baseUrl, token, "novacaeweb")
        assertEquals(1, tree.entries.size)
        assertEquals(1, tree.hiddenSensitiveCount)
        assertEquals("Bearer $token", server.takeRequest().getHeader("Authorization"))

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"project_id":"novacaeweb","path":"src/app.py","name":"app.py","size_bytes":60,"modified_at":"2026-12-20T15:00:00Z","mime_type":"text/x-python","language":"python","content_kind":"text","content":"print('[REDACTED_SECRET]')","redacted_secrets_count":1,"downloadable":true}"""
            )
        )
        val file = client.getProjectFile(baseUrl, token, "novacaeweb", "src/app.py")
        assertEquals("python", file.language)
        assertEquals(1, file.redactedSecretsCount)
        server.takeRequest()

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"project_id":"novacaeweb","is_git_repo":true,"branch":"main","branches":["main"],"changed_files":[{"status":"M","path":"src/app.py"}],"recent_commits":[{"hash":"abcdef123456","short_hash":"abcdef1","author":"Emilio","date":"2026-12-20","subject":"Init"}],"summary":"Rama main · 1 cambios"}"""
            )
        )
        val git = client.getProjectGit(baseUrl, token, "novacaeweb")
        assertTrue(git.isGitRepo)
        assertEquals("main", git.branch)
        server.takeRequest()

        val fakePdf = "%PDF-1.4\n%%EOF".toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(fakePdf)))
        val downloaded = client.downloadProjectFileBytes(baseUrl, token, "novacaeweb", "doc.pdf")
        assertArrayEquals(fakePdf, downloaded)
        server.takeRequest()
    }

    @Test
    fun explorerClientClassifies403SensitiveFileAsAuthorizationError() = runTest {
        val baseUrl = server.url("").toString().trimEnd('/')
        server.enqueue(
            MockResponse().setResponseCode(403).setBody(
                """{"detail":"Acceso denegado: archivo o directorio protegido por política anti-secretos."}"""
            )
        )
        val err = runCatching { client.getProjectFile(baseUrl, token, "novacaeweb", ".env") }.exceptionOrNull()
        assertTrue(err is BridgeFailure.AuthorizationError)
    }
}
