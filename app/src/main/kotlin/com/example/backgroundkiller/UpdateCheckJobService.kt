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

class UpdateCheckJobService : JobService() {

    private class JobRunState(
        val params: JobParameters?,
        val cancelToken: UpdateChecker.RequestCancelToken = UpdateChecker.RequestCancelToken()
    ) {
        var cancelled: Boolean = false
        var lifecycleEnded: Boolean = false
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

    private val jobLock = Any()
    private var activeRun: JobRunState? = null
    private val runsByParams = ArrayList<JobRunState>(4)

    override fun onStartJob(params: JobParameters?): Boolean {
        val newRun = JobRunState(params = params)
        val previousToCancel: JobRunState?

        synchronized(jobLock) {
            previousToCancel = activeRun
            if (previousToCancel != null) {
                previousToCancel.cancelled = true
                previousToCancel.lifecycleEnded = true
            }
            activeRun = newRun
            runsByParams.add(newRun)
        }

        previousToCancel?.cancelToken?.cancel()

        val worker = Thread {
            var reschedule = false
            try {
                val metadata = UpdateChecker.checkBlockingForBackgroundJob(
                    context = this@UpdateCheckJobService,
                    cancelToken = newRun.cancelToken
                )
                // Atomic check + notification post under jobLock prevents onStopJob interleaving
                synchronized(jobLock) {
                    if (!newRun.cancelled &&
                        !newRun.lifecycleEnded &&
                        activeRun === newRun &&
                        metadata != null
                    ) {
                        postUpdateAvailableNotification(metadata)
                    }
                }
            } catch (_: Throwable) {
                synchronized(jobLock) {
                    if (!newRun.cancelled && !newRun.lifecycleEnded) {
                        reschedule = true
                    }
                }
            } finally {
                newRun.cancelToken.cancel()
                // Atomic completion transition + jobFinished avoids race with onStopJob
                synchronized(jobLock) {
                    if (!newRun.cancelled && !newRun.lifecycleEnded) {
                        newRun.lifecycleEnded = true
                        try {
                            jobFinished(params, reschedule)
                        } catch (_: Throwable) {
                        }
                    }
                    runsByParams.remove(newRun)
                    if (activeRun === newRun) {
                        activeRun = null
                    }
                }
            }
        }
        worker.isDaemon = true
        worker.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        var shouldReschedule = false
        val matchingRun: JobRunState? = synchronized(jobLock) {
            val target = if (params != null) {
                runsByParams.firstOrNull { it.params === params }
            } else {
                activeRun
            }
            if (target == null || target.lifecycleEnded) {
                // Already completed or unknown stale callback: do not affect newer jobs or reschedule
                null
            } else {
                target.cancelled = true
                target.lifecycleEnded = true
                runsByParams.remove(target)
                if (activeRun === target) {
                    activeRun = null
                }
                shouldReschedule = true
                target
            }
        }
        matchingRun?.cancelToken?.cancel()
        return shouldReschedule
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
