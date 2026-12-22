package com.nexusia.mobile.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Reprograma WorkManager de forma segura tras reiniciar el dispositivo Android. */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            BridgeEventSyncWorker.schedule(context.applicationContext)
        }
    }
}
