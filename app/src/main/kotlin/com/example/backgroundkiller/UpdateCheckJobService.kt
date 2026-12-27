package com.example.backgroundkiller

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class UpdateCheckJobService : JobService() {

    private class JobRunState(
        val jobId: Int
    ) {
        val cancelled = AtomicBoolean(false)
        val finished = AtomicBoolean(false)
        val activeConnection = AtomicReference<HttpURLConnection?>(null)
    }

    companion object {
        private const val JOB_ID = 4101
        private const val INTERVAL_24H_MS = 24L * 60L * 60L * 1000L
        private const val CHANNEL_ID = "AppUpdateChannel"
        private const val NOTIFICATION_ID = 4102

        fun schedulePeriodic(context: Context) {
            try {
                val appCtx = context.applicationContext
                val scheduler = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
                    ?: return
                val existing = scheduler.getPendingJob(JOB_ID)
                if (existing != null) {
                    return
                }
                val component = ComponentName(appCtx, UpdateCheckJobService::class.java)
                val jobInfo = JobInfo.Builder(JOB_ID, component)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(INTERVAL_24H_MS)
                    .setPersisted(true)
                    .build()
                scheduler.schedule(jobInfo)
            } catch (_: Throwable) {
            }
        }
    }

    private val activeRun = AtomicReference<JobRunState?>(null)

    override fun onStartJob(params: JobParameters?): Boolean {
        val runState = JobRunState(params?.jobId ?: JOB_ID)
        val previousRun = activeRun.getAndSet(runState)
        if (previousRun != null) {
            previousRun.cancelled.set(true)
            previousRun.finished.set(true)
            disconnectQuietlyAsync(previousRun.activeConnection.getAndSet(null))
        }

        val worker = Thread {
            var reschedule = false
            try {
                val metadata = UpdateChecker.checkBlockingForBackgroundJob(
                    context = this@UpdateCheckJobService,
                    isCancelled = { runState.cancelled.get() },
                    activeConnectionRef = runState.activeConnection
                )
                if (!runState.cancelled.get() && activeRun.get() === runState && metadata != null) {
                    postUpdateAvailableNotification(metadata)
                }
            } catch (_: Throwable) {
                if (!runState.cancelled.get()) {
                    reschedule = true
                }
            } finally {
                disconnectQuietlyAsync(runState.activeConnection.getAndSet(null))
                activeRun.compareAndSet(runState, null)
                if (!runState.cancelled.get() && runState.finished.compareAndSet(false, true)) {
                    try {
                        jobFinished(params, reschedule)
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        worker.isDaemon = true
        worker.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        val runState = activeRun.getAndSet(null)
        if (runState != null) {
            runState.cancelled.set(true)
            runState.finished.set(true)
            disconnectQuietlyAsync(runState.activeConnection.getAndSet(null))
        }
        return true
    }

    private fun disconnectQuietlyAsync(connection: HttpURLConnection?) {
        if (connection == null) return
        Thread {
            try {
                connection.disconnect()
            } catch (_: Throwable) {
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    private fun postUpdateAvailableNotification(metadata: UpdateMetadata) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val perm = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                if (perm != PackageManager.PERMISSION_GRANTED) return
            }

            val manager = getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "App Updates",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
                manager.createNotificationChannel(channel)
            }

            val currentVersion = UpdateChecker.getCurrentVersion(this)
            val openIntent = Intent(this, MainActivity::class.java).apply {
                putExtra("OPEN_SCREEN", "settings")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                this,
                JOB_ID,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Background Killer Update Available")
                .setContentText("v$currentVersion -> v${metadata.versionName}")
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .build()

            manager.notify(NOTIFICATION_ID, notification)
        } catch (_: Throwable) {
        }
    }
}
