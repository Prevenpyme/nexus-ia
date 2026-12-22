package com.nexusia.mobile.notifications

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nexusia.mobile.data.network.BridgeRestClient
import com.nexusia.mobile.data.network.OkHttpTransportClient
import com.nexusia.mobile.data.network.RoutingBridgeTransportClient
import com.nexusia.mobile.data.network.TsnetEngineManager
import com.nexusia.mobile.data.security.AndroidKeystoreCredentialStore
import com.nexusia.mobile.data.security.BridgeTransportKind
import java.util.concurrent.TimeUnit

/**
 * Respaldo periódico oficial mediante AndroidX WorkManager (intervalo mínimo 15 min)
 * para recuperar eventos pendientes si el servicio en primer plano no está activo.
 */
class BridgeEventSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val credStore = AndroidKeystoreCredentialStore(applicationContext)
        val saved = credStore.loadState()
        val token = credStore.readToken()
        if (saved.serverUrl.isBlank() || token.isNullOrBlank()) {
            return Result.success()
        }

        val notifStore = SharedPreferencesNotificationStore(applicationContext)
        val poster = AndroidSystemNotificationPoster(applicationContext)
        val okHttpTransport = OkHttpTransportClient()
        val tsnetManager = TsnetEngineManager.getInstance(applicationContext)
        if (saved.activeTransport == BridgeTransportKind.STANDALONE) {
            val ready = tsnetManager.ensureStartedBlocking(maxWaitMs = 12_000L)
            if (!ready) return Result.retry()
        }
        val restClient = BridgeRestClient(
            RoutingBridgeTransportClient {
                if (saved.activeTransport == BridgeTransportKind.STANDALONE) {
                    tsnetManager.transportClient
                } else {
                    okHttpTransport
                }
            }
        )
        val cfPair = credStore.readCfAccessHeadersFor(saved.activeTransport)
        restClient.setTransportHeadersProvider {
            if (cfPair != null) {
                mapOf("CF-Access-Client-Id" to cfPair.first, "CF-Access-Client-Secret" to cfPair.second)
            } else {
                emptyMap()
            }
        }

        return try {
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
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "nexus_ia_periodic_event_sync"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<BridgeEventSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req,
            )
        }
    }
}
