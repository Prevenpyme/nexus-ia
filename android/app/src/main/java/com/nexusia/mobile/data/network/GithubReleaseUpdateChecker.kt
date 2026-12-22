package com.nexusia.mobile.data.network

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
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

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /**
     * Descarga el APK directamente en la caché privada de la app sin abrir el navegador ni mostrar GitHub.
     */
    suspend fun downloadApkToCache(
        context: Context,
        downloadUrl: String,
        version: String,
        onProgress: (Int) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!downloadUrl.startsWith("https://")) {
            return@withContext Result.failure(IllegalArgumentException("Solo se permiten descargas cifradas HTTPS."))
        }
        try {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            // Limpiar APKs antiguos en caché
            updatesDir.listFiles()?.forEach { runCatching { it.delete() } }
            val safeVer = version.replace(Regex("[^0-9A-Za-z._-]"), "_")
            val dest = File(updatesDir, "nexus-ia-$safeVer.apk")
            val req = Request.Builder()
                .url(downloadUrl)
                .header("User-Agent", "NexusIA-Mobile/$version")
                .get()
                .build()
            downloadClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("Error al descargar actualización (HTTP ${resp.code})."))
                }
                val body = resp.body ?: return@withContext Result.failure(IllegalStateException("Respuesta vacía al descargar actualización."))
                val total = body.contentLength()
                var downloaded = 0L
                var lastPct = -1
                body.byteStream().use { input ->
                    dest.outputStream().use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            downloaded += read
                            if (total > 0) {
                                val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                        output.flush()
                    }
                }
            }
            onProgress(100)
            Result.success(dest)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Lanza el instalador nativo de Android directamente sobre el APK descargado vía FileProvider. */
    fun launchNativeApkInstaller(context: Context, apkFile: File): Result<Unit> {
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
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
