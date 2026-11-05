@file:Suppress("DEPRECATION")

package com.example.backgroundkiller

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat

class CrosshairService : Service() {

    private lateinit var windowManager: WindowManager
    private var crosshairView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var posXPercent = 0.5f
    private var posYPercent = 0.5f
    
    // লাইভ আপডেটের জন্য মেম্বার ভেরিয়েবল
    private var crosshairSize = 1.0f
    private var crosshairOpacity = 1.0f
    private var outerColor = android.graphics.Color.WHITE
    private var shape = 0

    private val CHANNEL_ID = "CrosshairChannel"

    // SharedPreferences লিসেনার
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, _ ->
        crosshairSize = prefs.getFloat("crosshair_size", 1.0f)
        crosshairOpacity = prefs.getFloat("crosshair_opacity", 1.0f)
        outerColor = prefs.getInt("outer_color", android.graphics.Color.WHITE)
        shape = prefs.getInt("shape", 0)
        
        Handler(Looper.getMainLooper()).post {
            crosshairView?.invalidate() // আঁকা আপডেট করবে
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        getSharedPreferences("ServiceState", Context.MODE_PRIVATE).edit().putBoolean("crosshair_running", true).apply()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            removeCrosshairView()
            stopSelf()
            return START_NOT_STICKY
        }
        
        createNotificationChannel()
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Global Aim Active")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()
        startForeground(1, notification)
        
        // আগের ভিউ সরিয়ে নতুন তৈরি
        removeCrosshairView()
        
        val sharedPref = getSharedPreferences("CrosshairPrefs", Context.MODE_PRIVATE)
        posXPercent = sharedPref.getFloat("pos_x_pct", 0.5f)
        posYPercent = sharedPref.getFloat("pos_y_pct", 0.5f)
        crosshairSize = sharedPref.getFloat("crosshair_size", 1.0f)
        crosshairOpacity = sharedPref.getFloat("crosshair_opacity", 1.0f)
        outerColor = sharedPref.getInt("outer_color", android.graphics.Color.WHITE)
        shape = sharedPref.getInt("shape", 0)
        
        // লিসেনার রেজিস্টার
        sharedPref.registerOnSharedPreferenceChangeListener(prefsListener)
        
        createCrosshairView()
        
        return START_NOT_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Aim Overlay", NotificationManager.IMPORTANCE_LOW)
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun removeCrosshairView() {
        crosshairView?.let {
            try {
                windowManager.removeView(it)
            } catch (e: Exception) {
            } finally {
                crosshairView = null
            }
        }
    }

    private fun createCrosshairView() {
        crosshairView = object : View(this) {
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                
                val alpha = (crosshairOpacity * 255).toInt()
                val shadowPaint = Paint().apply {
                    color = android.graphics.Color.BLACK
                    this.alpha = (alpha * 0.6).toInt()
                    style = Paint.Style.STROKE
                    strokeWidth = 6f * crosshairSize
                    strokeCap = Paint.Cap.ROUND
                    isAntiAlias = true
                }

                val outlinePaint = Paint().apply {
                    color = outerColor
                    this.alpha = alpha
                    style = Paint.Style.STROKE
                    strokeWidth = 3f * crosshairSize
                    strokeCap = Paint.Cap.ROUND
                    isAntiAlias = true
                }

                val cx = width / 2f
                val cy = height / 2f
                val r = 8f * crosshairSize
                val path = Path()
                val gap = 4f * crosshairSize
                val len = 10f * crosshairSize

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
                        path.moveTo(cx, cy - r); path.lineTo(cx + r, cy + r); path.lineTo(cx - r, cy + r); path.close()
                        canvas.drawPath(path, shadowPaint)
                        canvas.drawPath(path, outlinePaint)
                    }
                    3 -> {
                        path.moveTo(cx - r, cy - r); path.lineTo(cx + r, cy - r)
                        path.lineTo(cx + r, cy + r); path.lineTo(cx - r, cy + r); path.close()
                        canvas.drawPath(path, shadowPaint)
                        canvas.drawPath(path, outlinePaint)
                    }
                    4 -> {
                        val fillPaint = Paint().apply { color = outerColor; this.alpha = alpha; style = Paint.Style.FILL; isAntiAlias = true }
                        val shadowFill = Paint().apply { color = android.graphics.Color.BLACK; this.alpha = (alpha * 0.6).toInt(); style = Paint.Style.FILL; isAntiAlias = true }
                        canvas.drawCircle(cx, cy, r/1.5f, shadowFill)
                        canvas.drawCircle(cx, cy, r/2, fillPaint)
                    }
                }
            }
        }.apply { visibility = View.VISIBLE }

        layoutParams = WindowManager.LayoutParams(
            150, 150,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            updatePosition(this)
        }

        try {
            windowManager.addView(crosshairView, layoutParams)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun updatePosition(params: WindowManager.LayoutParams) {
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        params.x = (screenWidth * posXPercent).toInt() - 75
        params.y = (screenHeight * posYPercent).toInt() - 75
        crosshairView?.let {
            if (it.isAttachedToWindow) windowManager.updateViewLayout(it, params)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        layoutParams?.let { updatePosition(it) }
    }

    override fun onDestroy() {
        super.onDestroy()
        removeCrosshairView()
        getSharedPreferences("CrosshairPrefs", Context.MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefsListener)
        getSharedPreferences("ServiceState", Context.MODE_PRIVATE).edit().putBoolean("crosshair_running", false).apply()
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            stopForeground(true)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}