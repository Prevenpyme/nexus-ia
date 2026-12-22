package com.nexusia.mobile.notifications

import kotlinx.serialization.Serializable

@Serializable
enum class NexusNotificationType(
    val labelEs: String,
    val channelId: String,
    val defaultEnabled: Boolean = true,
) {
    JOB_STARTED("Trabajo iniciado", "nexus_jobs_default", defaultEnabled = false),
    JOB_COMPLETED("Trabajo completado", "nexus_jobs_default", defaultEnabled = true),
    JOB_CANCELLED("Trabajo cancelado", "nexus_jobs_default", defaultEnabled = true),
    JOB_FAILED("Error de ejecución", "nexus_jobs_default", defaultEnabled = true),
    APPROVAL_PENDING("Autorización pendiente", "nexus_approvals_high", defaultEnabled = true),
    ACTIVITY_CONFLICT("Conflicto de actividad", "nexus_approvals_high", defaultEnabled = true),
    CONTEXT_UPDATED("Contexto actualizado", "nexus_jobs_default", defaultEnabled = true),
    CONNECTION_LOST("Pérdida de conexión", "nexus_connection_low", defaultEnabled = true),
    CONNECTION_RESTORED("Conexión recuperada", "nexus_connection_low", defaultEnabled = false),
    JOB_QUEUED("Trabajo en cola", "nexus_jobs_default", defaultEnabled = false);

    companion object {
        const val CHANNEL_APPROVALS = "nexus_approvals_high"
        const val CHANNEL_JOBS = "nexus_jobs_default"
        const val CHANNEL_CONNECTION = "nexus_connection_low"
        const val CHANNEL_MONITOR = "nexus_background_monitor"
    }
}

@Serializable
data class NexusNotificationItem(
    val id: String,
    val dedupKey: String,
    val type: NexusNotificationType,
    val title: String,
    val body: String,
    val projectId: String? = null,
    val projectName: String = "",
    val conversationId: String? = null,
    val jobId: String? = null,
    val approvalId: String? = null,
    val targetRoute: String = "activity",
    val createdAt: String = "",
    val read: Boolean = false,
)

@Serializable
enum class BatteryMonitoringMode(
    val labelEs: String,
    val pollIntervalMs: Long,
    val impactEs: String,
) {
    ACTIVE(
        labelEs = "Monitorización activa",
        pollIntervalMs = 20_000L,
        impactEs = "Consulta cada 20 s en primer plano; notificaciones más rápidas, mayor uso de batería.",
    ),
    BALANCED(
        labelEs = "Modo equilibrado",
        pollIntervalMs = 60_000L,
        impactEs = "Consulta cada 60 s en primer plano + WorkManager; equilibrio recomendado entre avisos y batería.",
    ),
    POWER_SAVER(
        labelEs = "Ahorro de batería",
        pollIntervalMs = 0L,
        impactEs = "Sin servicio continuo en primer plano; notificaciones solo vía WorkManager (~15 min) y al abrir la app.",
    ),
}

@Serializable
data class NotificationPreferences(
    val enabledTypes: Map<String, Boolean> = NexusNotificationType.entries.associate { it.name to it.defaultEnabled },
    val backgroundMonitorEnabled: Boolean = true,
    val hideSensitiveOnLockScreen: Boolean = true,
    val monitoringMode: BatteryMonitoringMode = BatteryMonitoringMode.BALANCED,
) {
    fun isTypeEnabled(type: NexusNotificationType): Boolean =
        enabledTypes[type.name] ?: type.defaultEnabled
}

data class NotificationDeepLink(
    val route: String,
    val projectId: String? = null,
    val conversationId: String? = null,
    val approvalId: String? = null,
)
