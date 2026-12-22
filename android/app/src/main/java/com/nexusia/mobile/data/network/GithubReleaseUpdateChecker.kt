package com.nexusia.mobile.data.network

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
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
 * - Compara la versión real del asset `.apk` (no solo el tag de la release) para evitar bucles
 *   cuando una release actualiza únicamente Windows.
 */
object GithubReleaseUpdateChecker {
    const val REPO_LATEST_API = "https://api.github.com/repos/Prevenpyme/nexus-ia/releases/latest"

    private val assetSemverRegex = Regex("""[vV]?(\d+\.\d+\.\d+)""")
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
                resolveUpdateFromReleaseJson(body, currentVersion)
            }
        } catch (_: Exception) {
            null
        }
    }

    internal fun resolveUpdateFromReleaseJson(body: String, currentVersion: String): AppUpdateInfo? {
        if (body.isBlank()) return null
        val dto = runCatching { json.decodeFromString<GithubLatestReleaseDto>(body) }.getOrNull()
            ?: return null
        val apkAsset = dto.assets.firstOrNull { asset ->
            asset.name.endsWith(".apk", ignoreCase = true) &&
                asset.browserDownloadUrl.startsWith("https://")
        } ?: return null

        val tagVersion = dto.tagName.trim().removePrefix("v").removePrefix("V")
        val effectiveVersion = extractAssetSemver(apkAsset.name) ?: tagVersion
        if (effectiveVersion.isBlank() || !isNewerVersion(effectiveVersion, currentVersion)) {
            return null
        }
        return AppUpdateInfo(
            latestVersion = effectiveVersion,
            downloadUrl = apkAsset.browserDownloadUrl,
            releaseNotes = dto.body.take(300),
        )
    }

    fun extractAssetSemver(assetName: String): String? =
        assetSemverRegex.find(assetName)?.groupValues?.getOrNull(1)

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
            if (!isValidZipArchive(dest)) {
                runCatching { dest.delete() }
                return@withContext Result.failure(IllegalStateException("El archivo descargado no es un APK válido."))
            }
            onProgress(100)
            Result.success(dest)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun isValidZipArchive(file: File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        val header = ByteArray(4)
        file.inputStream().use { if (it.read(header) < 4) return false }
        return header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun createUnknownSourcesSettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        )
    }

    fun validateDownloadedApk(context: Context, apkFile: File): Result<Unit> {
        if (!apkFile.exists() || apkFile.length() < 4) {
            return Result.failure(IllegalStateException("No se encontró el archivo APK descargado."))
        }
        val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)
        } ?: return Result.failure(IllegalStateException("El archivo APK está dañado o incompleto."))

        if (archiveInfo.packageName != context.packageName) {
            return Result.failure(
                IllegalStateException("El APK descargado no corresponde a Nexus IA (${archiveInfo.packageName}).")
            )
        }
        return Result.success(Unit)
    }

    /** Lanza el instalador nativo de Android directamente sobre el APK descargado vía FileProvider. */
    fun launchNativeApkInstaller(context: Context, apkFile: File): Result<Unit> {
        return validateDownloadedApk(context, apkFile).mapCatching {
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
