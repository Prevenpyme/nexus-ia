package com.nexusia.mobile.notifications

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nexusia.mobile.MainActivity
import com.nexusia.mobile.R
import com.nexusia.mobile.data.network.BridgeRestClient
import com.nexusia.mobile.data.network.OkHttpTransportClient
import com.nexusia.mobile.data.network.RoutingBridgeTransportClient
import com.nexusia.mobile.data.network.TsnetEngineManager
import com.nexusia.mobile.data.security.AndroidKeystoreCredentialStore
import com.nexusia.mobile.data.security.BridgeTransportKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Servicio oficial en primer plano (`dataSync`) para recibir eventos de Nexus IA Bridge
 * con pantalla apagada o app minimizada.
 * - Jamás activa ni escucha el micrófono.
 * - Respeta las políticas de Android/HyperOS y se detiene limpiamente si el usuario desactiva la opción.
 */
class BridgeMonitorService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val poster = AndroidSystemNotificationPoster(applicationContext)
        poster.ensureChannels()

        val openIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val ongoing = NotificationCompat.Builder(this, NexusNotificationType.CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("Nexus IA conectado en segundo plano")
            .setContentText("Supervisando trabajos y autorizaciones de Antigravity (sin micrófono).")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pi)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(ONGOING_ID, ongoing, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(ONGOING_ID, ongoing)
        }

        startEventSyncLoop(poster)
        return START_STICKY
    }

    private fun startEventSyncLoop(poster: AndroidSystemNotificationPoster) {
        if (pollJob?.isActive == true) return
        val credStore = AndroidKeystoreCredentialStore(applicationContext)
        val notifStore = SharedPreferencesNotificationStore(applicationContext)
        val okHttpTransport = OkHttpTransportClient()
        val tsnetManager = TsnetEngineManager.getInstance(applicationContext)
        val restClient = BridgeRestClient(
            RoutingBridgeTransportClient {
                if (credStore.loadState().activeTransport == BridgeTransportKind.STANDALONE) {
                    tsnetManager.transportClient
                } else {
                    okHttpTransport
                }
            }
        )

        pollJob = serviceScope.launch {
            while (isActive) {
                val mode = notifStore.preferences.value.monitoringMode
                if (mode == BatteryMonitoringMode.POWER_SAVER || !notifStore.preferences.value.backgroundMonitorEnabled) {
                    stopSelf()
                    return@launch
                }
                try {
                    val saved = credStore.loadState()
                    val token = credStore.readToken()
                    if (saved.serverUrl.isNotBlank() && !token.isNullOrBlank()) {
                        if (saved.activeTransport == BridgeTransportKind.STANDALONE) {
                            tsnetManager.ensureStartedBlocking(maxWaitMs = 10_000L)
                        }
                        val cfPair = credStore.readCfAccessHeadersFor(saved.activeTransport)
                        restClient.setTransportHeadersProvider {
                            if (cfPair != null) {
                                mapOf("CF-Access-Client-Id" to cfPair.first, "CF-Access-Client-Secret" to cfPair.second)
                            } else {
                                emptyMap()
                            }
                        }
                        val events = restClient.getEventsSince(saved.serverUrl, token, saved.lastEventSeq)
                        val prefs = notifStore.preferences.value
                        var maxSeq = saved.lastEventSeq
                        for (ev in events) {
                            if (ev.seq > maxSeq) maxSeq = ev.seq
                            val item = NotificationEventMapper.fromBridgeEvent(ev) ?: continue
                            val isNew = notifStore.addIfNotDuplicate(item)
                            if (isNew && prefs.isTypeEnabled(item.type)) {
                                poster.post(item, prefs.hideSensitiveOnLockScreen)
                            }
                        }
                        if (maxSeq > saved.lastEventSeq) {
                            credStore.saveLastEventSeq(maxSeq)
                        }
                    }
                } catch (_: Exception) {
                    // Resiliente ante pérdidas temporales de cobertura o Doze
                }
                delay(mode.pollIntervalMs.coerceAtLeast(20_000L))
            }
        }
    }

    /**
     * Obligatorio en Android 15/16 (API 35+): cuando se alcanza el límite oficial de 6 h / 24 h
     * de un ForegroundService de tipo dataSync, se detiene limpiamente el servicio sin eludir
     * las restricciones del sistema operativo.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        pollJob?.cancel()
        stopSelf(startId)
    }

    override fun onDestroy() {
        pollJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val ONGOING_ID = 10042
        private const val ACTION_STOP = "com.nexusia.mobile.STOP_MONITOR"

        fun start(context: Context) {
            val intent = Intent(context, BridgeMonitorService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, BridgeMonitorService::class.java).apply { action = ACTION_STOP }
            runCatching { context.stopService(intent) }
        }
    }
}
