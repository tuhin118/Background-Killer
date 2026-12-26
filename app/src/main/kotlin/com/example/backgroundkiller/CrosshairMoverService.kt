@file:Suppress("DEPRECATION")

package com.example.backgroundkiller

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat

class CrosshairMoverService : Service() {

    companion object {
        const val ACTION_STOP = "STOP"
        private const val CHANNEL_ID = "MoverChannel"
        private const val NOTIFICATION_ID = 2
    }

    private lateinit var windowManager: WindowManager
    private var crosshairView: TextView? = null
    private var buttonLayout: LinearLayout? = null
    private var layoutParamsCrosshair: WindowManager.LayoutParams? = null

    private var initialX = 0
    private var initialY = 0
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var screenWidth = 0
    private var screenHeight = 0
    private var boxSizePx = 150
    private var shouldRestoreCrosshairOnCancel = false

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        refreshBounds()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopMoverCleanly()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            LogManager.addLog("> Error: Overlay permission missing for Aim Mover.")
            stopMoverCleanly()
            return START_NOT_STICKY
        }

        if (!startForegroundSafely()) {
            stopMoverCleanly()
            return START_NOT_STICKY
        }

        refreshBounds()
        removeOverlay()

        shouldRestoreCrosshairOnCancel = getSharedPreferences("ServiceState", Context.MODE_PRIVATE)
            .getBoolean("crosshair_running", false)

        if (shouldRestoreCrosshairOnCancel) {
            stopService(Intent(this, CrosshairService::class.java))
        }

        if (!showMoverOverlay()) {
            stopMoverCleanly()
        }

        return START_NOT_STICKY
    }

    private fun refreshBounds() {
        val density = resources.displayMetrics.density
        boxSizePx = (64f * density).toInt().coerceAtLeast(96)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            screenWidth = bounds.width().coerceAtLeast(1)
            screenHeight = bounds.height().coerceAtLeast(1)
        } else {
            val dm = resources.displayMetrics
            screenWidth = dm.widthPixels.coerceAtLeast(1)
            screenHeight = dm.heightPixels.coerceAtLeast(1)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshBounds()
        val params = layoutParamsCrosshair ?: return
        val view = crosshairView ?: return
        val sharedPref = getSharedPreferences("CrosshairPrefs", Context.MODE_PRIVATE)
        val posX = sharedPref.getFloat("pos_x_pct", 0.5f).coerceIn(0f, 1f)
        val posY = sharedPref.getFloat("pos_y_pct", 0.5f).coerceIn(0f, 1f)
        val half = boxSizePx / 2
        val maxX = (screenWidth - boxSizePx).coerceAtLeast(0)
        val maxY = (screenHeight - boxSizePx).coerceAtLeast(0)
        params.x = ((posX * screenWidth).toInt() - half).coerceIn(0, maxX)
        params.y = ((posY * screenHeight).toInt() - half).coerceIn(0, maxY)
        if (view.isAttachedToWindow) {
            try {
                windowManager.updateViewLayout(view, params)
            } catch (_: Throwable) {
            }
        }
    }

    private fun showMoverOverlay(): Boolean {
        val density = resources.displayMetrics.density
        val half = boxSizePx / 2

        val aimView = TextView(this).apply {
            text = "+"
            textSize = 36f
            setTextColor(Color.GREEN)
            setTypeface(Typeface.DEFAULT_BOLD)
            gravity = Gravity.CENTER
        }
        crosshairView = aimView

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            boxSizePx,
            boxSizePx,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        layoutParamsCrosshair = params

        val sharedPref = getSharedPreferences("CrosshairPrefs", Context.MODE_PRIVATE)
        val posX = (sharedPref.getFloat("pos_x_pct", 0.5f).coerceIn(0f, 1f) * screenWidth).toInt()
        val posY = (sharedPref.getFloat("pos_y_pct", 0.5f).coerceIn(0f, 1f) * screenHeight).toInt()

        val maxX = (screenWidth - boxSizePx).coerceAtLeast(0)
        val maxY = (screenHeight - boxSizePx).coerceAtLeast(0)
        params.x = (posX - half).coerceIn(0, maxX)
        params.y = (posY - half).coerceIn(0, maxY)

        aimView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    val curMaxX = (screenWidth - boxSizePx).coerceAtLeast(0)
                    val curMaxY = (screenHeight - boxSizePx).coerceAtLeast(0)
                    params.x = (initialX + dx).coerceIn(0, curMaxX)
                    params.y = (initialY + dy).coerceIn(0, curMaxY)
                    if (aimView.isAttachedToWindow) {
                        try {
                            windowManager.updateViewLayout(aimView, params)
                        } catch (_: Throwable) {
                        }
                    }
                    true
                }
                else -> false
            }
        }

        val btnContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        buttonLayout = btnContainer

        val padH = (16f * density).toInt()
        val padV = (10f * density).toInt()
        val marginH = (6f * density).toInt()

        val saveButton = TextView(this).apply {
            text = "SAVE"
            setTextColor(Color.BLACK)
            setBackgroundColor(Color.GREEN)
            textSize = 15f
            setTypeface(Typeface.DEFAULT_BOLD)
            setPadding(padH, padV, padH, padV)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(marginH, 0, marginH, 0)
            }
        }

        val cancelButton = TextView(this).apply {
            text = "CANCEL"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.RED)
            textSize = 15f
            setTypeface(Typeface.DEFAULT_BOLD)
            setPadding(padH, padV, padH, padV)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(marginH, 0, marginH, 0)
            }
        }

        btnContainer.addView(saveButton)
        btnContainer.addView(cancelButton)

        val btnParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (48f * density).toInt()
        }

        saveButton.setOnClickListener {
            val newXPercent = ((params.x + half).toFloat() / screenWidth).coerceIn(0f, 1f)
            val newYPercent = ((params.y + half).toFloat() / screenHeight).coerceIn(0f, 1f)

            sharedPref.edit()
                .putFloat("pos_x_pct", newXPercent)
                .putFloat("pos_y_pct", newYPercent)
                .apply()

            startCrosshairServiceSafely()
            stopMoverCleanly()
        }

        cancelButton.setOnClickListener {
            if (shouldRestoreCrosshairOnCancel) {
                startCrosshairServiceSafely()
            }
            stopMoverCleanly()
        }

        return try {
            windowManager.addView(aimView, params)
            windowManager.addView(btnContainer, btnParams)
            true
        } catch (_: Throwable) {
            removeOverlay()
            false
        }
    }

    private fun startCrosshairServiceSafely() {
        try {
            val intent = Intent(this, CrosshairService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (_: Throwable) {
        }
    }

    private fun removeOverlay() {
        crosshairView?.let { view ->
            try {
                if (view.isAttachedToWindow) {
                    windowManager.removeView(view)
                }
            } catch (_: Throwable) {
            }
            crosshairView = null
        }
        buttonLayout?.let { layout ->
            try {
                if (layout.isAttachedToWindow) {
                    windowManager.removeView(layout)
                }
            } catch (_: Throwable) {
            }
            buttonLayout = null
        }
        layoutParamsCrosshair = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Aim Mover",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Aim Mover Active")
            .setSmallIcon(android.R.drawable.ic_menu_myplaces)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun startForegroundSafely(): Boolean {
        return try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun stopMoverCleanly() {
        removeOverlay()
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

    override fun onDestroy() {
        removeOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
