package com.nexusia.mobile.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nexusia.mobile.MainActivity
import com.nexusia.mobile.R
import com.nexusia.mobile.data.model.BridgeEventDto
import java.time.Instant
import java.util.UUID

interface SystemNotificationPoster {
    fun ensureChannels()
    fun post(item: NexusNotificationItem, hideSensitiveOnLockScreen: Boolean)
}

object NoOpSystemNotificationPoster : SystemNotificationPoster {
    override fun ensureChannels() = Unit
    override fun post(item: NexusNotificationItem, hideSensitiveOnLockScreen: Boolean) = Unit
}

class AndroidSystemNotificationPoster(
    private val context: Context,
) : SystemNotificationPoster {

    override fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val channels = listOf(
            NotificationChannel(
                NexusNotificationType.CHANNEL_APPROVALS,
                "Autorizaciones y conflictos",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Solicitudes de autorización de Antigravity y conflictos de actividad Desktop/móvil."
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            },
            NotificationChannel(
                NexusNotificationType.CHANNEL_JOBS,
                "Trabajos y contexto",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Inicio, finalización, cancelación, errores y actualizaciones de contexto."
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            },
            NotificationChannel(
                NexusNotificationType.CHANNEL_CONNECTION,
                "Estado de conexión",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Pérdida y recuperación de conectividad con Nexus IA Bridge."
            },
            NotificationChannel(
                NexusNotificationType.CHANNEL_MONITOR,
                "Monitorización en segundo plano",
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = "Mantiene sincronizados los eventos de Nexus IA Bridge con pantalla apagada."
                setShowBadge(false)
            },
        )
        channels.forEach { mgr.createNotificationChannel(it) }
    }

    override fun post(item: NexusNotificationItem, hideSensitiveOnLockScreen: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        ensureChannels()

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_TARGET_ROUTE, item.targetRoute)
            item.projectId?.let { putExtra(EXTRA_PROJECT_ID, it) }
            item.conversationId?.let { putExtra(EXTRA_CONVERSATION_ID, it) }
            item.approvalId?.let { putExtra(EXTRA_APPROVAL_ID, it) }
            putExtra(EXTRA_NOTIFICATION_ID, item.id)
        }
        val reqCode = item.dedupKey.hashCode()
        val pendingIntent = PendingIntent.getActivity(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val publicFallback = NotificationCompat.Builder(context, item.type.channelId)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("Nexus IA")
            .setContentText("Tienes un aviso pendiente (${item.type.labelEs}). Desbloquea para verlo.")
            .build()

        // Jamás añadimos botones de aprobación directa en la notificación para evitar aprobaciones accidentales en pantalla bloqueada
        val builder = NotificationCompat.Builder(context, item.type.channelId)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(item.title)
            .setContentText(item.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(item.body))
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setVisibility(
                if (hideSensitiveOnLockScreen) NotificationCompat.VISIBILITY_PRIVATE
                else NotificationCompat.VISIBILITY_PUBLIC
            )
            .setPublicVersion(publicFallback)
            .setPriority(
                if (item.type == NexusNotificationType.APPROVAL_PENDING ||
                    item.type == NexusNotificationType.ACTIVITY_CONFLICT
                ) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT
            )

        runCatching {
            NotificationManagerCompat.from(context).notify(reqCode, builder.build())
        }
    }

    companion object {
        const val EXTRA_TARGET_ROUTE = "nexus_target_route"
        const val EXTRA_PROJECT_ID = "nexus_project_id"
        const val EXTRA_CONVERSATION_ID = "nexus_conversation_id"
        const val EXTRA_APPROVAL_ID = "nexus_approval_id"
        const val EXTRA_NOTIFICATION_ID = "nexus_notification_id"

        fun extractDeepLink(intent: Intent?): NotificationDeepLink? {
            if (intent == null) return null
            val route = intent.getStringExtra(EXTRA_TARGET_ROUTE) ?: return null
            return NotificationDeepLink(
                route = route,
                projectId = intent.getStringExtra(EXTRA_PROJECT_ID),
                conversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID),
                approvalId = intent.getStringExtra(EXTRA_APPROVAL_ID),
            )
        }
    }
}

/** Convierte eventos reales de Nexus IA Bridge en notificaciones deduplicadas y seguras. */
object NotificationEventMapper {
    fun fromBridgeEvent(
        ev: BridgeEventDto,
        projectNameLookup: (String?) -> String = { it ?: "" },
    ): NexusNotificationItem? {
        val type = when (ev.eventType) {
            "job_started" -> NexusNotificationType.JOB_STARTED
            "job_queued" -> NexusNotificationType.JOB_QUEUED
            "job_completed" -> NexusNotificationType.JOB_COMPLETED
            "job_cancelled" -> NexusNotificationType.JOB_CANCELLED
            "job_failed" -> NexusNotificationType.JOB_FAILED
            "approval_requested" -> NexusNotificationType.APPROVAL_PENDING
            "activity_conflict" -> NexusNotificationType.ACTIVITY_CONFLICT
            "context_updated" -> NexusNotificationType.CONTEXT_UPDATED
            else -> return null
        }

        val projId = ev.payload["project_id"]?.toString()?.trim('"')
        val projName = ev.payload["project_name"]?.toString()?.trim('"')?.ifBlank { null }
            ?: projectNameLookup(projId).ifBlank { "Proyecto" }

        val targetRoute = when (type) {
            NexusNotificationType.APPROVAL_PENDING -> "activity"
            NexusNotificationType.ACTIVITY_CONFLICT, NexusNotificationType.CONTEXT_UPDATED -> "project_summary"
            NexusNotificationType.JOB_COMPLETED,
            NexusNotificationType.JOB_FAILED,
            NexusNotificationType.JOB_CANCELLED,
            NexusNotificationType.JOB_STARTED -> if (!ev.conversationId.isNullOrBlank()) "conversation" else "activity"
            else -> "activity"
        }

        val safeBody = ev.compactSummary.ifBlank { type.labelEs }.take(180)
        val title = "$projName · ${type.labelEs}"

        return NexusNotificationItem(
            id = UUID.randomUUID().toString(),
            dedupKey = "seq:${ev.seq}:${ev.eventType}",
            type = type,
            title = title,
            body = safeBody,
            projectId = projId,
            projectName = projName,
            conversationId = ev.conversationId,
            jobId = ev.jobId,
            targetRoute = targetRoute,
            createdAt = ev.createdAt.ifBlank { Instant.now().toString() },
            read = false,
        )
    }
}
