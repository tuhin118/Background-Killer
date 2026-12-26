@file:Suppress("DEPRECATION")

package com.example.backgroundkiller

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat

class CrosshairService : Service() {

    companion object {
        const val ACTION_STOP = "STOP"
        const val ACTION_UPDATE = "UPDATE"
        const val ACTION_LIVE_PREVIEW = "LIVE_PREVIEW"
        const val EXTRA_SIZE = "extra_size"
        const val EXTRA_OPACITY = "extra_opacity"
        private const val CHANNEL_ID = "CrosshairChannel"
        private const val NOTIFICATION_ID = 1
    }

    private lateinit var windowManager: WindowManager
    private var crosshairView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isListenerRegistered = false

    private var posXPercent = 0.5f
    private var posYPercent = 0.5f
    private var crosshairSize = 1.0f
    private var crosshairOpacity = 1.0f
    private var outerColor = android.graphics.Color.WHITE
    private var shape = 0

    // Pre-allocated drawing objects to avoid per-frame allocations in onDraw
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val shadowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK
        style = Paint.Style.FILL
    }
    private val drawPath = Path()

    private val mainHandler = Handler(Looper.getMainLooper())

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, _ ->
        loadSettingsFromPrefs(prefs)
        mainHandler.post {
            layoutParams?.let { updatePosition(it) }
            crosshairView?.invalidate()
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            stopCrosshairCleanly()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            LogManager.addLog("> Error: Overlay permission missing for Global Aim.")
            stopCrosshairCleanly()
            return START_NOT_STICKY
        }

        if (!startForegroundSafely()) {
            stopCrosshairCleanly()
            return START_NOT_STICKY
        }

        if (action == ACTION_LIVE_PREVIEW && crosshairView != null) {
            crosshairSize = intent.getFloatExtra(EXTRA_SIZE, crosshairSize)
            crosshairOpacity = intent.getFloatExtra(EXTRA_OPACITY, crosshairOpacity)
            crosshairView?.invalidate()
            return START_NOT_STICKY
        }

        val sharedPref = getSharedPreferences("CrosshairPrefs", Context.MODE_PRIVATE)
        loadSettingsFromPrefs(sharedPref)
        if (!isListenerRegistered) {
            sharedPref.registerOnSharedPreferenceChangeListener(prefsListener)
            isListenerRegistered = true
        }

        if (action == ACTION_UPDATE && crosshairView != null && layoutParams != null) {
            updatePosition(layoutParams!!)
            crosshairView?.invalidate()
            setRunningState(true)
            return START_NOT_STICKY
        }

        removeCrosshairView()
        val attached = createCrosshairView()
        setRunningState(attached)
        if (!attached) {
            stopCrosshairCleanly()
        }

        return START_NOT_STICKY
    }

    private fun loadSettingsFromPrefs(prefs: SharedPreferences) {
        posXPercent = prefs.getFloat("pos_x_pct", 0.5f).coerceIn(0f, 1f)
        posYPercent = prefs.getFloat("pos_y_pct", 0.5f).coerceIn(0f, 1f)
        crosshairSize = prefs.getFloat("crosshair_size", 1.0f).coerceIn(0.5f, 2.0f)
        crosshairOpacity = prefs.getFloat("crosshair_opacity", 1.0f).coerceIn(0.2f, 1.0f)
        outerColor = prefs.getInt("outer_color", android.graphics.Color.WHITE)
        shape = prefs.getInt("shape", 0)
    }

    private fun getBoxSizePx(): Int {
        val density = resources.displayMetrics.density
        return (64f * density).toInt().coerceAtLeast(96)
    }

    private fun getScreenBounds(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val dm = resources.displayMetrics
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    private fun createCrosshairView(): Boolean {
        val density = resources.displayMetrics.density
        val boxPx = getBoxSizePx()

        val view = object : View(this) {
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)

                val alpha = (crosshairOpacity * 255).toInt().coerceIn(0, 255)
                val shadowAlpha = (alpha * 0.6f).toInt().coerceIn(0, 255)

                shadowPaint.alpha = shadowAlpha
                shadowPaint.strokeWidth = 3f * density * crosshairSize

                outlinePaint.color = outerColor
                outlinePaint.alpha = alpha
                outlinePaint.strokeWidth = 1.6f * density * crosshairSize

                val cx = width / 2f
                val cy = height / 2f
                val r = 4.5f * density * crosshairSize
                val gap = 2.2f * density * crosshairSize
                val len = 5.5f * density * crosshairSize

                drawPath.reset()

                when (shape) {
                    0 -> {
                        canvas.drawLine(cx, cy - gap - len, cx, cy - gap, shadowPaint)
                        canvas.drawLine(cx, cy + gap, cx, cy + gap + len, shadowPaint)
                        canvas.drawLine(cx - gap - len, cy, cx - gap, cy, shadowPaint)
                        canvas.drawLine(cx + gap, cy, cx + gap + len, cy, shadowPaint)

                        canvas.drawLine(cx, cy - gap - len, cx, cy - gap, outlinePaint)
                        canvas.drawLine(cx, cy + gap, cx, cy + gap + len, outlinePaint)
                        canvas.drawLine(cx - gap - len, cy, cx - gap, cy, outlinePaint)
                        canvas.drawLine(cx + gap, cy, cx + gap + len, cy, outlinePaint)
                    }
                    1 -> {
                        canvas.drawCircle(cx, cy, r, shadowPaint)
                        canvas.drawCircle(cx, cy, r, outlinePaint)
                    }
                    2 -> {
                        drawPath.moveTo(cx, cy - r)
                        drawPath.lineTo(cx + r, cy + r)
                        drawPath.lineTo(cx - r, cy + r)
                        drawPath.close()
                        canvas.drawPath(drawPath, shadowPaint)
                        canvas.drawPath(drawPath, outlinePaint)
                    }
                    3 -> {
                        drawPath.moveTo(cx - r, cy - r)
                        drawPath.lineTo(cx + r, cy - r)
                        drawPath.lineTo(cx + r, cy + r)
                        drawPath.lineTo(cx - r, cy + r)
                        drawPath.close()
                        canvas.drawPath(drawPath, shadowPaint)
                        canvas.drawPath(drawPath, outlinePaint)
                    }
                    else -> {
                        shadowFillPaint.alpha = shadowAlpha
                        fillPaint.color = outerColor
                        fillPaint.alpha = alpha
                        canvas.drawCircle(cx, cy, r / 1.5f, shadowFillPaint)
                        canvas.drawCircle(cx, cy, r / 2f, fillPaint)
                    }
                }
            }
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            boxPx,
            boxPx,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            computeCoordinates(this, boxPx)
        }

        return try {
            windowManager.addView(view, params)
            crosshairView = view
            layoutParams = params
            true
        } catch (_: Throwable) {
            crosshairView = null
            layoutParams = null
            false
        }
    }

    private fun computeCoordinates(params: WindowManager.LayoutParams, boxPx: Int) {
        val (screenWidth, screenHeight) = getScreenBounds()
        val half = boxPx / 2
        val maxX = (screenWidth - boxPx).coerceAtLeast(0)
        val maxY = (screenHeight - boxPx).coerceAtLeast(0)
        params.x = ((screenWidth * posXPercent).toInt() - half).coerceIn(0, maxX)
        params.y = ((screenHeight * posYPercent).toInt() - half).coerceIn(0, maxY)
    }

    private fun updatePosition(params: WindowManager.LayoutParams) {
        val boxPx = getBoxSizePx()
        params.width = boxPx
        params.height = boxPx
        computeCoordinates(params, boxPx)
        crosshairView?.let { view ->
            if (view.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(view, params)
                } catch (_: Throwable) {
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        layoutParams?.let { updatePosition(it) }
    }

    private fun removeCrosshairView() {
        crosshairView?.let { view ->
            try {
                if (view.isAttachedToWindow) {
                    windowManager.removeView(view)
                }
            } catch (_: Throwable) {
            } finally {
                crosshairView = null
                layoutParams = null
            }
        }
    }

    private fun setRunningState(running: Boolean) {
        getSharedPreferences("ServiceState", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("crosshair_running", running)
            .apply()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Aim Overlay",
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
            .setContentTitle("Global Aim Active")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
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

    private fun stopCrosshairCleanly() {
        removeCrosshairView()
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

    override fun onDestroy() {
        removeCrosshairView()
        if (isListenerRegistered) {
            getSharedPreferences("CrosshairPrefs", Context.MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(prefsListener)
            isListenerRegistered = false
        }
        setRunningState(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
