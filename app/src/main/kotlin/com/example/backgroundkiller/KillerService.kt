package com.example.backgroundkiller

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class KillerService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var killerLoopJob: Job? = null

    private val channelId = "BackgroundKillerChannel"
    private val notificationId = 1001

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        ShellExecutor.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            stopServiceCleanly()
            return START_NOT_STICKY
        }

        if (!startForegroundSafely()) {
            setRunningState(false)
            LogManager.addLog("> Error: KillerService failed to start foreground.")
            stopSelf()
            return START_NOT_STICKY
        }

        if (killerLoopJob?.isActive == true) {
            LogManager.addLog("> Boost Engine already running (duplicate loop prevented).")
            return START_STICKY
        }

        setRunningState(true)
        LogManager.addLog("> Boost Engine Online.")
        startKillerLoop()

        return START_STICKY
    }

    private fun startKillerLoop() {
        killerLoopJob?.cancel()
        killerLoopJob = serviceScope.launch {
            while (isActive) {
                try {
                    val provider = ShellExecutor.detectProvider(this@KillerService)
                    if (provider == PrivilegeProvider.NONE) {
                        LogManager.addLog("> Boost Engine paused/stopped: Root or Shizuku unavailable.")
                        stopServiceCleanly()
                        break
                    }

                    val whitelist = HashSet(
                        getSharedPreferences("WhitelistPrefs", MODE_PRIVATE)
                            .getStringSet("whitelist", emptySet()) ?: emptySet()
                    )

                    val runningApps = ShellExecutor.getRunningThirdPartyPackages(this@KillerService)
                    var killedCount = 0

                    for (pkg in runningApps) {
                        if (!isActive) break
                        if (!whitelist.contains(pkg) && !ProtectedPackages.isProtected(this@KillerService, pkg)) {
                            val result = ShellExecutor.forceStopPackage(this@KillerService, pkg)
                            if (result.privilegeLost) {
                                LogManager.addLog("> Privilege lost during RAM clean. Stopping KillerService.")
                                stopServiceCleanly()
                                return@launch
                            }
                            if (result.success) {
                                killedCount++
                            }
                        }
                    }

                    if (killedCount > 0) {
                        LogManager.addLog("> RAM Cleaner cycle finished: $killedCount running app(s) stopped.")
                    }
                } catch (e: Throwable) {
                    LogManager.addLog("> KillerService error: ${e.message ?: "Unknown"}")
                }

                delay(30_000L)
            }
        }
    }

    private fun setRunningState(running: Boolean) {
        getSharedPreferences("ServiceState", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("killer_running", running)
            .apply()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel(
                channelId,
                "Background Killer Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(serviceChannel)
        }
    }

    private fun createNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Background Killer is Active")
            .setContentText("Monitoring and stopping background third-party processes.")
            .setSmallIcon(android.R.drawable.ic_menu_close_clear_cancel)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
    }

    private fun startForegroundSafely(): Boolean {
        return try {
            val notification = createNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    notificationId,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(notificationId, notification)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun stopServiceCleanly() {
        killerLoopJob?.cancel()
        killerLoopJob = null
        setRunningState(false)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Throwable) {
        }
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        killerLoopJob?.cancel()
        killerLoopJob = null
        setRunningState(false)
        serviceScope.cancel()
        LogManager.addLog("> Boost Engine Offline.")
        super.onDestroy()
    }
}
