package com.example.backgroundkiller

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ThermalRestoreReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_RESTORE_PER_GAME = "com.example.backgroundkiller.action.RESTORE_PER_GAME"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_RESTORE_PER_GAME) return
        val pendingResult = goAsync()
        val appCtx = context.applicationContext

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                ShellExecutor.init(appCtx)
                val result = ThermalPolicyEngine.restoreAllPerGame(appCtx)
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(appCtx, result.message, Toast.LENGTH_SHORT).show()
                }
            } catch (_: Throwable) {
            } finally {
                try {
                    pendingResult.finish()
                } catch (_: Throwable) {
                }
            }
        }
    }
}
