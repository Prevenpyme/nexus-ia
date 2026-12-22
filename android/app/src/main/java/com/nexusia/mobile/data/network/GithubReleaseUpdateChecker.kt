package com.nexusia.mobile.data.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class AppUpdateInfo(
    val latestVersion: String,
    val downloadUrl: String,
    val releaseNotes: String = "",
)

@Serializable
private data class GithubReleaseAssetDto(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
)

@Serializable
private data class GithubLatestReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    val body: String = "",
    val assets: List<GithubReleaseAssetDto> = emptyList(),
)

/**
 * Comprobador ligero y gratuito de actualizaciones mediante la API pública de GitHub Releases.
 * - Solo HTTPS oficial (api.github.com).
 * - Nunca envía tokens, credenciales ni datos del usuario.
 */
object GithubReleaseUpdateChecker {
    const val REPO_LATEST_API = "https://api.github.com/repos/Prevenpyme/nexus-ia/releases/latest"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    suspend fun checkForUpdate(currentVersion: String): AppUpdateInfo? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(REPO_LATEST_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "NexusIA-Mobile/$currentVersion")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string().orEmpty()
                val dto = json.decodeFromString<GithubLatestReleaseDto>(body)
                val latest = dto.tagName.trim().removePrefix("v").removePrefix("V")
                if (latest.isBlank() || !isNewerVersion(latest, currentVersion)) {
                    return@withContext null
                }
                val apkUrl = dto.assets
                    .firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
                    ?.browserDownloadUrl
                    ?.takeIf { it.startsWith("https://") }
                    ?: dto.htmlUrl.takeIf { it.startsWith("https://") }
                    ?: return@withContext null
                AppUpdateInfo(
                    latestVersion = latest,
                    downloadUrl = apkUrl,
                    releaseNotes = dto.body.take(300),
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    fun isNewerVersion(candidate: String, current: String): Boolean {
        val cParts = parseSemver(candidate)
        val curParts = parseSemver(current)
        for (i in 0 until 3) {
            if (cParts[i] > curParts[i]) return true
            if (cParts[i] < curParts[i]) return false
        }
        return false
    }

    private fun parseSemver(raw: String): IntArray {
        val clean = raw.trim().removePrefix("v").removePrefix("V").substringBefore("-")
        val parts = clean.split(".")
        return IntArray(3) { idx -> parts.getOrNull(idx)?.toIntOrNull() ?: 0 }
    }
}
