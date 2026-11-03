@file:Suppress("DEPRECATION")

package com.example.backgroundkiller

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat

class CrosshairMoverService : Service() {

    private lateinit var windowManager: WindowManager
    private var crosshairView: TextView? = null
    private var buttonLayout: LinearLayout? = null
    
    private var initialX = 0
    private var initialY = 0
    private var initialTouchX = 0f
    private var initialTouchY = 0f

    private lateinit var layoutParamsCrosshair: WindowManager.LayoutParams
    private var screenWidth = 0
    private var screenHeight = 0

    private val CHANNEL_ID = "MoverChannel"

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        screenWidth = resources.displayMetrics.widthPixels
        screenHeight = resources.displayMetrics.heightPixels
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // ১. STOP অ্যাকশন আসলে সরাসরি বন্ধ
        if (intent?.action == "STOP") {
            removeOverlay()
            stopSelf()
            return START_NOT_STICKY
        }
        
        // ২. নতুন করে চালু করার সময় তবেই ফোরগ্রাউন্ড সার্ভিস শুরু
        createNotificationChannel()
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Aim Mover Active")
            .setSmallIcon(android.R.drawable.ic_menu_myplaces)
            .build()
        startForeground(2, notification)
        
        removeOverlay()
        stopService(Intent(this, CrosshairService::class.java))
        showMoverOverlay()
        
        return START_NOT_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Aim Mover", NotificationManager.IMPORTANCE_LOW)
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun removeOverlay() {
        crosshairView?.let {
            try { windowManager.removeView(it) } catch (e: Exception) {}
            crosshairView = null
        }
        buttonLayout?.let {
            try { windowManager.removeView(it) } catch (e: Exception) {}
            buttonLayout = null
        }
    }

    private fun showMoverOverlay() {
        crosshairView = TextView(this).apply {
            text = "+"
            textSize = 40f
            setTextColor(Color.GREEN)
            setTypeface(Typeface.DEFAULT_BOLD)
            gravity = Gravity.CENTER
        }

        layoutParamsCrosshair = WindowManager.LayoutParams(
            150, 150,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        val sharedPref = getSharedPreferences("CrosshairPrefs", Context.MODE_PRIVATE)
        val posX = (sharedPref.getFloat("pos_x_pct", 0.5f) * screenWidth).toInt()
        val posY = (sharedPref.getFloat("pos_y_pct", 0.5f) * screenHeight).toInt()

        layoutParamsCrosshair.x = posX - 75
        layoutParamsCrosshair.y = posY - 75

        crosshairView?.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParamsCrosshair.x
                    initialY = layoutParamsCrosshair.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    layoutParamsCrosshair.x = initialX + dx
                    layoutParamsCrosshair.y = initialY + dy
                    windowManager.updateViewLayout(crosshairView, layoutParamsCrosshair)
                    true
                }
                else -> false
            }
        }

        val btnContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        buttonLayout = btnContainer

        val saveButton = TextView(this).apply {
            text = "SAVE"
            setTextColor(Color.BLACK)
            setBackgroundColor(Color.GREEN)
            textSize = 16f
            setPadding(40, 20, 40, 20)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(10, 0, 10, 0)
            }
        }

        val cancelButton = TextView(this).apply {
            text = "CANCEL"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.RED)
            textSize = 16f
            setPadding(40, 20, 40, 20)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(10, 0, 10, 0)
            }
        }

        btnContainer.addView(saveButton)
        btnContainer.addView(cancelButton)

        val btnParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = 150
        }

        saveButton.setOnClickListener {
            val newXPercent = (layoutParamsCrosshair.x + 75).toFloat() / screenWidth
            val newYPercent = (layoutParamsCrosshair.y + 75).toFloat() / screenHeight
            
            sharedPref.edit()
                .putFloat("pos_x_pct", newXPercent)
                .putFloat("pos_y_pct", newYPercent)
                .apply()

            startService(Intent(this, CrosshairService::class.java))
            stopSelf()
        }

        cancelButton.setOnClickListener {
            startService(Intent(this, CrosshairService::class.java))
            stopSelf()
        }

        try {
            windowManager.addView(crosshairView, layoutParamsCrosshair)
            windowManager.addView(buttonLayout, btnParams)
        } catch (e: Exception) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        removeOverlay()
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            stopForeground(true)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}