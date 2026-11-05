@file:Suppress("UsePropertyAccessSyntax", "DEPRECATION")

package com.example.backgroundkiller

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import rikka.shizuku.Shizuku
import kotlin.math.abs

class ToolboxService : Service() {

    private lateinit var windowManager: WindowManager
    private var floatingIcon: TextView? = null
    private var menuRootView: FrameLayout? = null
    private var layoutParamsIcon: WindowManager.LayoutParams? = null

    private var initialX = 0
    private var initialY = 0
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var isDragging = false
    private var isRooted: Boolean? = null

    private val CHANNEL_ID = "ToolboxChannel"

    private val bgColor = Color.parseColor("#F00A0A0A")
    private val cardColor = Color.parseColor("#1A1A1A")
    private val neonGreen = Color.parseColor("#39FF14")
    private val neonCyan = Color.parseColor("#00FFFF")
    private val neonRed = Color.parseColor("#FF3131")

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Gaming Toolbox Active")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .build()
        startForeground(3, notification)
        
        if (floatingIcon == null) {
            createFloatingIcon()
        }
        
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        checkRootAsync()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Gaming Toolbox", NotificationManager.IMPORTANCE_LOW)
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun getRoundedBackground(color: Int, radius: Float): GradientDrawable {
        val drawable = GradientDrawable()
        drawable.setColor(color)
        drawable.cornerRadius = radius
        return drawable
    }

    private fun checkRootAsync() {
        Thread {
            isRooted = try {
                Runtime.getRuntime().exec("su -c id").waitFor() == 0
            } catch (e: Exception) { false }
        }.start()
    }

    private fun isCrosshairRunning(): Boolean {
        return getSharedPreferences("ServiceState", Context.MODE_PRIVATE).getBoolean("crosshair_running", false)
    }

    private fun createFloatingIcon() {
        val icon = TextView(this).apply {
            text = "⚙️"
            textSize = 18f
            setTextColor(neonGreen)
            background = getRoundedBackground(Color.parseColor("#E6000000"), 50f)
            setPadding(16, 12, 16, 12)
            setTypeface(Typeface.DEFAULT_BOLD)
        }
        floatingIcon = icon

        layoutParamsIcon = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 100
            y = 200
        }

        icon.setOnTouchListener { _, event ->
            val params = layoutParamsIcon!!
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) isDragging = true
                    params.x = initialX + dx
                    params.y = initialY + dy
                    windowManager.updateViewLayout(icon, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        if (menuRootView != null) closeMenu() else openToolboxMenu()
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(icon, layoutParamsIcon)
    }

    private fun openToolboxMenu() {
        if (menuRootView != null) return

        val rootView = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#40000000"))
            isClickable = true
            setOnClickListener { closeMenu() }
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getRoundedBackground(bgColor, 20f)
            setPadding(20, 20, 20, 20)
            isClickable = true
        }

        val panelWidth = (resources.displayMetrics.widthPixels * 0.45).toInt()
        val panelParams = FrameLayout.LayoutParams(panelWidth, FrameLayout.LayoutParams.WRAP_CONTENT)
        panelParams.gravity = Gravity.CENTER
        panel.layoutParams = panelParams

        val headerTitle = TextView(this).apply {
            text = "GAMING TOOLBOX"
            setTextColor(neonGreen)
            textSize = 12f
            setTypeface(Typeface.DEFAULT_BOLD)
            setPadding(0, 0, 0, 10)
        }
        panel.addView(headerTitle)

        val aimBtn = createMenuButton("🎯  AIM SETTINGS", neonGreen)
        aimBtn.setOnClickListener {
            closeMenu()
            openAimSettingsMenu()
        }
        panel.addView(aimBtn)

        val moveAimBtn = createMenuButton("✥  MOVE AIM POSITION", neonCyan)
        moveAimBtn.setOnClickListener {
            val intent = Intent(this, CrosshairMoverService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            closeMenu()
        }
        panel.addView(moveAimBtn)

        val fpsPref = getSharedPreferences("FpsPrefs", Context.MODE_PRIVATE)
        var isFpsOn = fpsPref.getBoolean("fps_boost", false)
        val fpsBtn = createMenuButton(if (isFpsOn) "🔥 FPS BOOST: ON" else "🔥 FPS BOOST: OFF", neonGreen)
        fpsBtn.setOnClickListener {
            isFpsOn = !isFpsOn
            val cmd = if (isFpsOn) "settings put global thermal_throttling_enabled 0" else "settings put global thermal_throttling_enabled 1"
            executeShellCommand(cmd,
                onSuccess = {
                    fpsPref.edit().putBoolean("fps_boost", isFpsOn).apply()
                    fpsBtn.text = if (isFpsOn) "🔥 FPS BOOST: ON" else "🔥 FPS BOOST: OFF"
                    Toast.makeText(this, "FPS Boost: ${if (isFpsOn) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
                },
                onError = { Toast.makeText(this, "❌ Failed: $it", Toast.LENGTH_SHORT).show() }
            )
        }
        panel.addView(fpsBtn)

        val closeBtn = createMenuButton("❌  CLOSE MENU", neonRed)
        closeBtn.setOnClickListener { closeMenu() }
        panel.addView(closeBtn)

        rootView.addView(panel)
        menuRootView = rootView

        val paramsMenu = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        windowManager.addView(menuRootView, paramsMenu)
    }

    private fun openAimSettingsMenu() {
        val rootView = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#80000000"))
            isClickable = true
            setOnClickListener { closeMenu() }
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getRoundedBackground(bgColor, 20f)
            setPadding(20, 20, 20, 20)
            isClickable = true
        }

        val panelWidth = (resources.displayMetrics.widthPixels * 0.65).toInt()
        val panelParams = FrameLayout.LayoutParams(panelWidth, FrameLayout.LayoutParams.WRAP_CONTENT)
        panelParams.gravity = Gravity.CENTER
        panel.layoutParams = panelParams

        val sharedPref = getSharedPreferences("CrosshairPrefs", Context.MODE_PRIVATE)
        var currentSize = sharedPref.getFloat("crosshair_size", 1.0f)
        var currentOpacity = sharedPref.getFloat("crosshair_opacity", 1.0f)

        val headerTitle = TextView(this).apply {
            text = "AIM CUSTOMIZER"
            setTextColor(neonCyan)
            textSize = 12f
            setTypeface(Typeface.DEFAULT_BOLD)
            setPadding(0, 0, 0, 10)
        }
        panel.addView(headerTitle)

        val isAimRunning = isCrosshairRunning()
        val globalBtn = createMenuButton(if (isAimRunning) "🟢 GLOBAL AIM: ON" else "🔴 GLOBAL AIM: OFF", neonGreen)
        globalBtn.setOnClickListener {
            if (isCrosshairRunning()) {
                val stopIntent = Intent(this, CrosshairService::class.java).apply { action = "STOP" }
                startService(stopIntent)
                globalBtn.text = "🔴 GLOBAL AIM: OFF"
            } else {
                val startIntent = Intent(this, CrosshairService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(startIntent) else startService(startIntent)
                globalBtn.text = "🟢 GLOBAL AIM: ON"
            }
        }
        panel.addView(globalBtn)

        val sizeLabel = TextView(this).apply {
            text = "Size: ${(currentSize * 100).toInt()}%"
            setTextColor(Color.WHITE)
            textSize = 10f
            setPadding(0, 10, 0, 0)
        }
        panel.addView(sizeLabel)

        val sizeSeekBar = SeekBar(this).apply {
            max = 150
            progress = ((currentSize - 0.5f) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    currentSize = (progress / 100f) + 0.5f
                    sizeLabel.text = "Size: ${(currentSize * 100).toInt()}%"
                    // লাইভ আপডেটের জন্য শুধু প্রেফারেন্স আপডেট
                    sharedPref.edit().putFloat("crosshair_size", currentSize).apply()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        panel.addView(sizeSeekBar)

        val opLabel = TextView(this).apply {
            text = "Opacity: ${(currentOpacity * 100).toInt()}%"
            setTextColor(Color.WHITE)
            textSize = 10f
            setPadding(0, 10, 0, 0)
        }
        panel.addView(opLabel)

        val opSeekBar = SeekBar(this).apply {
            max = 80
            progress = ((currentOpacity - 0.2f) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    currentOpacity = (progress / 100f) + 0.2f
                    opLabel.text = "Opacity: ${(currentOpacity * 100).toInt()}%"
                    sharedPref.edit().putFloat("crosshair_opacity", currentOpacity).apply()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        panel.addView(opSeekBar)

        val closeBtn = createMenuButton("✅  APPLY & CLOSE", neonGreen)
        closeBtn.setOnClickListener { closeMenu() }
        panel.addView(closeBtn)

        rootView.addView(panel)
        menuRootView = rootView

        val paramsMenu = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        windowManager.addView(menuRootView, paramsMenu)
    }

    private fun createMenuButton(text: String, textColor: Int): TextView {
        val btn = TextView(this).apply {
            this.text = text
            setTextColor(textColor)
            textSize = 11f
            setTypeface(Typeface.DEFAULT_BOLD)
            gravity = Gravity.CENTER
            setPadding(15, 12, 15, 12)
            background = getRoundedBackground(cardColor, 10f)
        }
        
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        params.setMargins(0, 8, 0, 0)
        btn.layoutParams = params
        
        return btn
    }

    private fun executeShellCommand(cmd: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        Thread {
            try {
                var process: Process? = null
                if (isRooted == true) {
                    process = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
                } else {
                    if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                        val method = Shizuku::class.java.getDeclaredMethod(
                            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
                        )
                        method.isAccessible = true
                        process = method.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
                    } else {
                        Handler(Looper.getMainLooper()).post { onError("Shizuku Permission Denied") }
                        return@Thread
                    }
                }
                if (process != null) {
                    val exitCode = process.waitFor()
                    Handler(Looper.getMainLooper()).post {
                        if (exitCode == 0) onSuccess() else onError("Exit code: $exitCode")
                    }
                }
            } catch (e: Exception) {
                Handler(Looper.getMainLooper()).post { onError(e.message ?: "Unknown error") }
            }
        }.start()
    }

    private fun closeMenu() {
        menuRootView?.let {
            try {
                if (it.isAttachedToWindow) {
                    windowManager.removeView(it)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
            menuRootView = null
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        floatingIcon?.let { if (it.isAttachedToWindow) windowManager.removeView(it) }
        closeMenu()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            stopForeground(true)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}