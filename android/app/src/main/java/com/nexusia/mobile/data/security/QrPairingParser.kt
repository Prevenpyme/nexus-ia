package com.nexusia.mobile.data.security

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class QrPairingPayload(
    val v: Int = 1,
    val url: String = "",
    val code: String = "",
    val transport: String = "standalone",
)

/**
 * Valida el payload QR generado por Nexus IA para Windows (un solo uso, caducidad 5 min).
 * Jamás acepta URLs HTTP en claro ni credenciales incrustadas.
 */
object QrPairingParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(rawQr: String): Result<QrPairingPayload> {
        val text = rawQr.trim()
        if (text.isEmpty()) {
            return Result.failure(IllegalArgumentException("Código QR vacío."))
        }
        val parsed = runCatching { json.decodeFromString<QrPairingPayload>(text) }
            .getOrElse {
                return Result.failure(IllegalArgumentException("El código QR no corresponde a Nexus IA para Windows."))
            }
        val normUrl = ServerUrlValidator.normalizeHttpsUrl(parsed.url)
        if (normUrl.isFailure) {
            return Result.failure(
                IllegalArgumentException(normUrl.exceptionOrNull()?.message ?: "URL HTTPS inválida en el código QR.")
            )
        }
        if (parsed.code.trim().length < 16) {
            return Result.failure(IllegalArgumentException("Código de emparejamiento inválido o incompleto en el QR."))
        }
        return Result.success(
            parsed.copy(
                url = normUrl.getOrThrow(),
                code = parsed.code.trim(),
            )
        )
    }
}
