package com.example.backgroundkiller

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val CHANNEL_ID = "RecoveryChannel"
        private const val RECOVERY_NOTIFICATION_ID = 2001
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return

        try {
            OperationJournal.migrateLegacyPrefsIfNeeded(context)
            OperationJournal.markInterruptedIfNotRunning(context, AppOperationService.isServiceRunning)

            val hasInterrupted = OperationJournal.hasPendingRecovery(context)
            val frozenCount = OperationJournal.getManagedFrozenMap(context).size
            val disabledCount = OperationJournal.getManagedDisabledMap(context).size

            if (!hasInterrupted && frozenCount == 0 && disabledCount == 0) {
                return
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val perm = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                if (perm != PackageManager.PERMISSION_GRANTED) return
            }

            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Operation Recovery",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
                manager.createNotificationChannel(channel)
            }

            val message = when {
                hasInterrupted -> "An interrupted Freeze/Disable/Restore job needs recovery. Open app to resume or restore."
                else -> "Managed apps after reboot: $frozenCount frozen, $disabledCount disabled. Open app to restore anytime."
            }

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                1,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Background Killer Recovery")
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .build()

            manager.notify(RECOVERY_NOTIFICATION_ID, notification)
        } catch (_: Throwable) {
        }
    }
}
