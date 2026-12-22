package com.nexusia.mobile.data.network

import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.model.NetworkFailureKind
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.UUID
import javax.net.ssl.SSLException

data class TransportHttpResponse(
    val statusCode: Int,
    val body: String,
    val latencyMs: Long = 0L,
)

interface BridgeWsHandle {
    fun send(text: String): Boolean
    fun close(code: Int = 1000, reason: String = "Cierre solicitado por el cliente")
    fun cancel()
}

interface BridgeWsCallbacks {
    fun onOpen(handle: BridgeWsHandle)
    fun onMessage(text: String)
    fun onClosed(code: Int, reason: String)
    fun onFailure(httpStatusCode: Int?, detail: String)
}

/**
 * Abstracción común de transporte para Nexus IA Mobile (REST, descargas en streaming y WebSockets).
 * Permite intercambiar sin duplicar lógica de negocio entre:
 * - TsnetTransportClient (motor WireGuard/tsnet embebido en userspace, sin VPN externa).
 * - OkHttpTransportClient (transporte clásico de respaldo Tailscale / Cloudflare).
 */
interface BridgeTransportClient {
    val transportId: String

    fun executeHttp(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyJson: String? = null,
        timeoutSeconds: Int = 30,
    ): TransportHttpResponse

    fun downloadBytes(
        url: String,
        headers: Map<String, String>,
        maxBytes: Long,
    ): ByteArray

    fun downloadToStream(
        url: String,
        headers: Map<String, String>,
        output: OutputStream,
        maxBytes: Long = 200L * 1024L * 1024L,
    ): Long

    fun openWebSocket(
        wssUrl: String,
        headers: Map<String, String>,
        callbacks: BridgeWsCallbacks,
    ): BridgeWsHandle
}

/**
 * Implementación clásica sobre OkHttp (respaldo Tailscale externo / Cloudflare / pruebas MockWebServer).
 */
class OkHttpTransportClient(
    private val httpClient: OkHttpClient = BridgeRestClient.defaultOkHttpClient(),
) : BridgeTransportClient {
    override val transportId: String = "okhttp"

    override fun executeHttp(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyJson: String?,
        timeoutSeconds: Int,
    ): TransportHttpResponse {
        val started = System.currentTimeMillis()
        val reqBuilder = Request.Builder().url(url)
        headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) reqBuilder.header(k, v) }
        val upper = method.uppercase()
        when (upper) {
            "GET" -> reqBuilder.get()
            "DELETE" -> reqBuilder.delete()
            "POST" -> reqBuilder.post((bodyJson ?: "{}").toRequestBody(JSON_MEDIA_TYPE))
            "PATCH" -> reqBuilder.patch((bodyJson ?: "{}").toRequestBody(JSON_MEDIA_TYPE))
            else -> throw IllegalArgumentException("Método HTTP no soportado: $method")
        }
        val response = executeRawOkHttp(reqBuilder.build())
        response.use { resp ->
            val rawBody = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
            return TransportHttpResponse(
                statusCode = resp.code,
                body = rawBody,
                latencyMs = (System.currentTimeMillis() - started).coerceAtLeast(0L),
            )
        }
    }

    override fun downloadBytes(
        url: String,
        headers: Map<String, String>,
        maxBytes: Long,
    ): ByteArray {
        val reqBuilder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) reqBuilder.header(k, v) }
        val response = executeRawOkHttp(reqBuilder.build())
        response.use { resp ->
            if (!resp.isSuccessful) {
                throw mapHttpStatusFailure(resp.code, runCatching { resp.body?.string().orEmpty() }.getOrDefault(""))
            }
            val body = resp.body ?: throw BridgeFailure.ExecutionError("Respuesta vacía al descargar.")
            val len = body.contentLength()
            if (len > maxBytes) {
                throw BridgeFailure.ExecutionError("El archivo excede el límite de vista previa en memoria.")
            }
            val bytes = body.bytes()
            if (bytes.size.toLong() > maxBytes) {
                throw BridgeFailure.ExecutionError("El archivo excede el límite de vista previa en memoria.")
            }
            return bytes
        }
    }

    override fun downloadToStream(
        url: String,
        headers: Map<String, String>,
        output: OutputStream,
        maxBytes: Long,
    ): Long {
        val reqBuilder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) reqBuilder.header(k, v) }
        val response = executeRawOkHttp(reqBuilder.build())
        response.use { resp ->
            if (!resp.isSuccessful) {
                throw mapHttpStatusFailure(resp.code, runCatching { resp.body?.string().orEmpty() }.getOrDefault(""))
            }
            val body = resp.body ?: throw BridgeFailure.ExecutionError("Respuesta vacía al descargar.")
            body.byteStream().use { input ->
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) {
                        throw BridgeFailure.ExecutionError("El archivo excede el límite máximo de descarga.")
                    }
                    output.write(buffer, 0, read)
                }
                output.flush()
                return total
            }
        }
    }

    override fun openWebSocket(
        wssUrl: String,
        headers: Map<String, String>,
        callbacks: BridgeWsCallbacks,
    ): BridgeWsHandle {
        val reqBuilder = Request.Builder().url(wssUrl)
        headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) reqBuilder.header(k, v) }
        lateinit var handle: BridgeWsHandle
        val ws = httpClient.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                callbacks.onOpen(handle)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                callbacks.onMessage(text)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                callbacks.onClosed(code, reason)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                callbacks.onFailure(response?.code, t.message ?: t.javaClass.simpleName)
            }
        })
        handle = object : BridgeWsHandle {
            override fun send(text: String): Boolean = ws.send(text)
            override fun close(code: Int, reason: String) {
                ws.close(code, reason)
            }
            override fun cancel() {
                ws.cancel()
            }
        }
        return handle
    }

    private fun executeRawOkHttp(request: Request): Response {
        return try {
            httpClient.newCall(request).execute()
        } catch (_: SSLException) {
            throw BridgeFailure.NetworkError(
                "Error de certificado TLS/HTTPS. Verifica Tailscale Serve y los certificados del servidor.",
                kind = NetworkFailureKind.TLS_ERROR,
            )
        } catch (_: UnknownHostException) {
            throw BridgeFailure.NetworkError(
                "No se puede resolver el servidor. Comprueba que Tailscale esté activo y tengas datos móviles.",
                kind = NetworkFailureKind.DNS_UNRESOLVED,
            )
        } catch (_: SocketTimeoutException) {
            throw BridgeFailure.NetworkError(
                "Windows 11 no responde a tiempo. Comprueba que el ordenador esté encendido y conectado a Tailscale.",
                kind = NetworkFailureKind.TIMEOUT_OR_UNREACHABLE,
            )
        } catch (_: ConnectException) {
            throw BridgeFailure.NetworkError(
                "No se pudo conectar con Windows 11 o Nexus IA Bridge.",
                kind = NetworkFailureKind.TIMEOUT_OR_UNREACHABLE,
            )
        } catch (_: NoRouteToHostException) {
            throw BridgeFailure.NetworkError(
                "Sin ruta hacia Windows 11 en la red privada Tailscale.",
                kind = NetworkFailureKind.TIMEOUT_OR_UNREACHABLE,
            )
        } catch (io: IOException) {
            throw BridgeFailure.NetworkError(
                "Sin conexión con Nexus IA Bridge (${io.javaClass.simpleName}).",
                kind = NetworkFailureKind.GENERIC,
            )
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

@Serializable
internal data class TsnetHttpResponseDto(
    @SerialName("status_code") val statusCode: Int = 0,
    val body: String = "",
    @SerialName("latency_ms") val latencyMs: Long = 0L,
    val error: String = "",
    @SerialName("error_kind") val errorKind: String = "",
)

@Serializable
internal data class TsnetDownloadResultDto(
    val ok: Boolean = false,
    @SerialName("status_code") val statusCode: Int = 0,
    @SerialName("bytes_written") val bytesWritten: Long = 0L,
    val error: String = "",
    @SerialName("error_kind") val errorKind: String = "",
)

/**
 * Implementación sobre el motor tsnet embebido (userspace WireGuard + TLS 1.2+ estricto, sin VPN externa).
 */
class TsnetTransportClient(
    private val gateway: TsnetEngineGateway,
    private val tempDirProvider: () -> File,
) : BridgeTransportClient {
    override val transportId: String = "tsnet_standalone"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override fun executeHttp(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyJson: String?,
        timeoutSeconds: Int,
    ): TransportHttpResponse {
        ensureEngineReady()
        val headersJson = json.encodeToString(headers)
        val raw = gateway.httpRequest(
            method = method,
            url = url,
            headersJson = headersJson,
            bodyText = bodyJson ?: "",
            timeoutSeconds = timeoutSeconds,
        )
        val dto = try {
            json.decodeFromString<TsnetHttpResponseDto>(raw)
        } catch (_: Exception) {
            throw BridgeFailure.NetworkError("Respuesta inesperada del motor tsnet.", kind = NetworkFailureKind.GENERIC)
        }
        if (dto.error.isNotBlank() && dto.statusCode == 0) {
            throw mapTsnetError(dto.errorKind, dto.error)
        }
        return TransportHttpResponse(
            statusCode = dto.statusCode,
            body = dto.body,
            latencyMs = dto.latencyMs,
        )
    }

    override fun downloadBytes(
        url: String,
        headers: Map<String, String>,
        maxBytes: Long,
    ): ByteArray {
        ensureEngineReady()
        val headersJson = json.encodeToString(headers)
        return try {
            gateway.httpGetBytes(url, headersJson, maxBytes, 45)
        } catch (e: Exception) {
            val msg = e.message.orEmpty()
            if (msg.startsWith("HTTP_")) {
                val code = msg.substringAfter("HTTP_").substringBefore(":").toIntOrNull() ?: 500
                val body = msg.substringAfter(":", "").trim()
                throw mapHttpStatusFailure(code, body)
            }
            if (msg.startsWith("TOO_LARGE")) {
                throw BridgeFailure.ExecutionError("El archivo excede el límite de vista previa en memoria.")
            }
            val kind = msg.substringBefore(":", "GENERIC")
            throw mapTsnetError(kind, msg)
        }
    }

    override fun downloadToStream(
        url: String,
        headers: Map<String, String>,
        output: OutputStream,
        maxBytes: Long,
    ): Long {
        ensureEngineReady()
        val headersJson = json.encodeToString(headers)
        val tempFile = File(tempDirProvider(), "tsnet_dl_${UUID.randomUUID()}.tmp")
        try {
            val raw = gateway.downloadToFile(url, headersJson, tempFile.absolutePath, maxBytes, 180)
            val dto = json.decodeFromString<TsnetDownloadResultDto>(raw)
            if (!dto.ok) {
                if (dto.statusCode >= 400) {
                    throw mapHttpStatusFailure(dto.statusCode, dto.error)
                }
                throw mapTsnetError(dto.errorKind, dto.error)
            }
            tempFile.inputStream().use { input ->
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    total += n
                }
                output.flush()
                return total
            }
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    override fun openWebSocket(
        wssUrl: String,
        headers: Map<String, String>,
        callbacks: BridgeWsCallbacks,
    ): BridgeWsHandle {
        ensureEngineReady()
        val headersJson = json.encodeToString(headers)
        val handle = object : BridgeWsHandle {
            override fun send(text: String): Boolean = gateway.sendWebSocket(text)
            override fun close(code: Int, reason: String) = gateway.stopWebSocket()
            override fun cancel() = gateway.stopWebSocket()
        }
        gateway.startWebSocket(
            wssUrl = wssUrl,
            headersJson = headersJson,
            onOpen = { callbacks.onOpen(handle) },
            onMessage = { callbacks.onMessage(it) },
            onClosed = { code, reason -> callbacks.onClosed(code, reason) },
            onFailure = { code, detail -> callbacks.onFailure(if (code > 0) code else null, detail) },
        )
        return handle
    }

    private fun ensureEngineReady() {
        val status = gateway.currentStatus()
        if (!status.connected) {
            throw BridgeFailure.NetworkError(
                if (status.authUrl.isNotBlank()) {
                    "El motor Standalone requiere autenticar el nodo en Ajustes."
                } else {
                    "El motor Standalone aún no está conectado a la red privada (${status.state})."
                },
                kind = NetworkFailureKind.TIMEOUT_OR_UNREACHABLE,
            )
        }
    }

    private fun mapTsnetError(kind: String, detail: String): BridgeFailure {
        return when (kind) {
            "TLS_ERROR" -> BridgeFailure.NetworkError(
                "Error de certificado TLS/HTTPS sobre Standalone. Verifica Tailscale Serve en Windows 11.",
                kind = NetworkFailureKind.TLS_ERROR,
            )
            "DNS_UNRESOLVED" -> BridgeFailure.NetworkError(
                "No se puede resolver el servidor MagicDNS desde Standalone.",
                kind = NetworkFailureKind.DNS_UNRESOLVED,
            )
            "TIMEOUT_OR_UNREACHABLE", "NOT_STARTED" -> BridgeFailure.NetworkError(
                "Windows 11 no responde desde Standalone. Comprueba que el PC esté encendido y conectado.",
                kind = NetworkFailureKind.TIMEOUT_OR_UNREACHABLE,
            )
            else -> BridgeFailure.NetworkError(
                "Sin conexión por Standalone (${detail.take(120)}).",
                kind = NetworkFailureKind.GENERIC,
            )
        }
    }
}

/**
 * Enrutador dinámico que delega en el transporte activo (Standalone tsnet vs OkHttp clásico/Cloudflare)
 * sin duplicar lógica de negocio en repositorios, ViewModel ni servicios en segundo plano.
 */
class RoutingBridgeTransportClient(
    private val selector: () -> BridgeTransportClient,
) : BridgeTransportClient {
    override val transportId: String
        get() = selector().transportId

    override fun executeHttp(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyJson: String?,
        timeoutSeconds: Int,
    ): TransportHttpResponse = selector().executeHttp(method, url, headers, bodyJson, timeoutSeconds)

    override fun downloadBytes(url: String, headers: Map<String, String>, maxBytes: Long): ByteArray =
        selector().downloadBytes(url, headers, maxBytes)

    override fun downloadToStream(
        url: String,
        headers: Map<String, String>,
        output: OutputStream,
        maxBytes: Long,
    ): Long = selector().downloadToStream(url, headers, output, maxBytes)

    override fun openWebSocket(
        wssUrl: String,
        headers: Map<String, String>,
        callbacks: BridgeWsCallbacks,
    ): BridgeWsHandle = selector().openWebSocket(wssUrl, headers, callbacks)
}

internal fun mapHttpStatusFailure(code: Int, rawBody: String): BridgeFailure {
    val detail = runCatching {
        val j = Json { ignoreUnknownKeys = true; isLenient = true }
        j.decodeFromString<com.nexusia.mobile.data.model.ErrorDetailDto>(rawBody).detail?.takeIf { it.isNotBlank() }
    }.getOrNull()
    return when (code) {
        401 -> BridgeFailure.AuthError(detail ?: "Token inválido o revocado. Revísalo en Ajustes.")
        403 -> BridgeFailure.AuthorizationError(
            detail ?: "Acceso denegado: dispositivo, archivo o proyecto protegido por política de seguridad."
        )
        409 -> BridgeFailure.ConflictError(
            detail ?: "Ya existe un trabajo activo sobre este proyecto. Puedes añadirlo a la cola."
        )
        413 -> BridgeFailure.ExecutionError(
            detail ?: "Archivo demasiado grande para el límite de seguridad configurado."
        )
        429 -> BridgeFailure.AuthError(
            detail ?: "Demasiados intentos fallidos. Espera unos segundos antes de reintentar."
        )
        502, 503, 504 -> BridgeFailure.BridgeStoppedError(
            detail ?: "El túnel Tailscale responde (PC encendido), pero Nexus IA Bridge en Windows 11 está detenido. Si acabas de reiniciar el ordenador, inicia sesión en Windows 11 para arrancarlo (HTTP $code)."
        )
        else -> BridgeFailure.ExecutionError(detail ?: "Error del servidor (HTTP $code).")
    }
}
