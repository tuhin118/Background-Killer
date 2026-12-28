@file:Suppress("UsePropertyAccessSyntax", "DEPRECATION")

package com.example.backgroundkiller

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs

class ToolboxService : Service() {

    companion object {
        private const val CHANNEL_ID = "ToolboxChannel"
        private const val NOTIFICATION_ID = 3
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    private var floatingIcon: TextView? = null
    private var menuRootView: FrameLayout? = null
    private var layoutParamsIcon: WindowManager.LayoutParams? = null

    private var initialX = 0
    private var initialY = 0
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var isDragging = false

    private val bgColor = Color.parseColor("#F00A0A0A")
    private val cardColor = Color.parseColor("#1A1A1A")
    private val neonGreen = Color.parseColor("#39FF14")
    private val neonCyan = Color.parseColor("#00FFFF")
    private val neonRed = Color.parseColor("#FF3131")

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        ShellExecutor.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            LogManager.addLog("> Error: Overlay permission missing for Toolbox.")
            stopToolboxCleanly()
            return START_NOT_STICKY
        }

        if (!startForegroundSafely()) {
            stopToolboxCleanly()
            return START_NOT_STICKY
        }

        if (floatingIcon == null) {
            if (!createFloatingIcon()) {
                stopToolboxCleanly()
            }
        }

        return START_STICKY
    }

    private fun getRoundedBackground(color: Int, radius: Float): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius
        }
    }

    private fun isCrosshairRunning(): Boolean {
        return getSharedPreferences("ServiceState", Context.MODE_PRIVATE)
            .getBoolean("crosshair_running", false)
    }

    private fun dpToPx(dp: Float): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    private fun getPanelWidthPx(preferredDp: Float): Int {
        val screenWidth = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds.width()
        } else {
            resources.displayMetrics.widthPixels
        }
        val maxAllowed = (screenWidth * 0.85f).toInt()
        return dpToPx(preferredDp).coerceAtMost(maxAllowed).coerceAtLeast(dpToPx(220f))
    }

    private fun createFloatingIcon(): Boolean {
        val icon = TextView(this).apply {
            text = "⚙️"
            textSize = 18f
            setTextColor(neonGreen)
            background = getRoundedBackground(Color.parseColor("#E6000000"), dpToPx(24f).toFloat())
            val padH = dpToPx(10f)
            val padV = dpToPx(8f)
            setPadding(padH, padV, padH, padV)
            setTypeface(Typeface.DEFAULT_BOLD)
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dpToPx(32f)
            y = dpToPx(80f)
        }

        icon.setOnTouchListener { _, event ->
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
                    if (icon.isAttachedToWindow) {
                        try {
                            windowManager.updateViewLayout(icon, params)
                        } catch (_: Throwable) {
                        }
                    }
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

        return try {
            windowManager.addView(icon, params)
            floatingIcon = icon
            layoutParamsIcon = params
            true
        } catch (_: Throwable) {
            floatingIcon = null
            layoutParamsIcon = null
            false
        }
    }

    private fun formatGlobalButtonState(info: GlobalOemInfo): Pair<String, Int> {
        return when {
            !info.isSupported -> Pair("GLOBAL FREEZE: UNSUPPORTED", neonRed)
            info.isCurrentlySuspended && info.isOwnedByApp -> Pair("GLOBAL FREEZE: ON", neonGreen)
            info.isCurrentlySuspended -> Pair("GLOBAL FREEZE: EXTERNAL", neonCyan)
            else -> Pair("GLOBAL FREEZE: OFF", neonCyan)
        }
    }

    private fun openToolboxMenu() {
        if (menuRootView != null || !Settings.canDrawOverlays(this)) return

        val rootView = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#40000000"))
            isClickable = true
            setOnClickListener { closeMenu() }
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getRoundedBackground(bgColor, dpToPx(12f).toFloat())
            val pad = dpToPx(14f)
            setPadding(pad, pad, pad, pad)
            isClickable = true
        }

        val panelParams = FrameLayout.LayoutParams(
            getPanelWidthPx(250f),
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
        }
        panel.layoutParams = panelParams

        val headerTitle = TextView(this).apply {
            text = "GAMING TOOLBOX"
            setTextColor(neonGreen)
            textSize = 12f
            setTypeface(Typeface.DEFAULT_BOLD)
            setPadding(0, 0, 0, dpToPx(6f))
        }
        panel.addView(headerTitle)

        val aimBtn = createMenuButton("Aim Settings", neonGreen)
        aimBtn.setOnClickListener {
            closeMenu()
            openAimSettingsMenu()
        }
        panel.addView(aimBtn)

        val moveAimBtn = createMenuButton("Move Aim Position", neonCyan)
        moveAimBtn.setOnClickListener {
            try {
                val intent = Intent(this, CrosshairMoverService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            } catch (_: Throwable) {
            }
            closeMenu()
        }
        panel.addView(moveAimBtn)

        val initialInfo = ThermalPolicyEngine.inspectGlobalOemState(this)
        val (initialLabel, initialColor) = formatGlobalButtonState(initialInfo)
        val globalFreezeBtn = createMenuButton(initialLabel, initialColor)
        var toggleRunning = false

        globalFreezeBtn.setOnClickListener {
            if (toggleRunning) return@setOnClickListener
            toggleRunning = true
            globalFreezeBtn.text = "GLOBAL FREEZE: WORKING..."
            serviceScope.launch {
                val res = ThermalPolicyEngine.toggleGlobalOemFreeze(this@ToolboxService)
                val updatedInfo = ThermalPolicyEngine.inspectGlobalOemState(this@ToolboxService)
                val (newLabel, newColor) = formatGlobalButtonState(updatedInfo)
                globalFreezeBtn.text = newLabel
                globalFreezeBtn.setTextColor(newColor)
                Toast.makeText(
                    this@ToolboxService,
                    "${res.outcome.label}: ${res.message}",
                    Toast.LENGTH_SHORT
                ).show()
                toggleRunning = false
            }
        }
        panel.addView(globalFreezeBtn)

        val closeBtn = createMenuButton("Close Menu", neonRed)
        closeBtn.setOnClickListener { closeMenu() }
        panel.addView(closeBtn)

        rootView.addView(panel)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val paramsMenu = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )

        try {
            windowManager.addView(rootView, paramsMenu)
            menuRootView = rootView
        } catch (_: Throwable) {
            menuRootView = null
        }
    }

    private fun openAimSettingsMenu() {
        if (menuRootView != null || !Settings.canDrawOverlays(this)) return

        val rootView = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#80000000"))
            isClickable = true
            setOnClickListener { closeMenu() }
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getRoundedBackground(bgColor, dpToPx(12f).toFloat())
            val pad = dpToPx(14f)
            setPadding(pad, pad, pad, pad)
            isClickable = true
        }

        val panelParams = FrameLayout.LayoutParams(
            getPanelWidthPx(280f),
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
        }
        panel.layoutParams = panelParams

        val sharedPref = getSharedPreferences("CrosshairPrefs", Context.MODE_PRIVATE)
        var currentSize = sharedPref.getFloat("crosshair_size", 1.0f).coerceIn(0.5f, 2.0f)
        var currentOpacity = sharedPref.getFloat("crosshair_opacity", 1.0f).coerceIn(0.2f, 1.0f)

        val headerTitle = TextView(this).apply {
            text = "AIM CUSTOMIZER"
            setTextColor(neonCyan)
            textSize = 12f
            setTypeface(Typeface.DEFAULT_BOLD)
            setPadding(0, 0, 0, dpToPx(6f))
        }
        panel.addView(headerTitle)

        val isAimRunning = isCrosshairRunning()
        val globalBtn = createMenuButton(
            if (isAimRunning) "Global Aim: ON" else "Global Aim: OFF",
            if (isAimRunning) neonGreen else neonRed
        )
        globalBtn.setOnClickListener {
            if (isCrosshairRunning()) {
                stopService(Intent(this, CrosshairService::class.java))
                globalBtn.text = "Global Aim: OFF"
                globalBtn.setTextColor(neonRed)
            } else {
                try {
                    val startIntent = Intent(this, CrosshairService::class.java)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(startIntent)
                    } else {
                        startService(startIntent)
                    }
                    globalBtn.text = "Global Aim: ON"
                    globalBtn.setTextColor(neonGreen)
                } catch (_: Throwable) {
                }
            }
        }
        panel.addView(globalBtn)

        val sizeLabel = TextView(this).apply {
            text = "Size: ${(currentSize * 100).toInt()}%"
            setTextColor(Color.WHITE)
            textSize = 11f
            setPadding(0, dpToPx(8f), 0, 0)
        }
        panel.addView(sizeLabel)

        val sizeSeekBar = SeekBar(this).apply {
            max = 150
            progress = ((currentSize - 0.5f) * 100).toInt().coerceIn(0, 150)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    currentSize = (progress / 100f) + 0.5f
                    sizeLabel.text = "Size: ${(currentSize * 100).toInt()}%"
                    sendLivePreview(currentSize, currentOpacity)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    sharedPref.edit().putFloat("crosshair_size", currentSize).apply()
                }
            })
        }
        panel.addView(sizeSeekBar)

        val opLabel = TextView(this).apply {
            text = "Opacity: ${(currentOpacity * 100).toInt()}%"
            setTextColor(Color.WHITE)
            textSize = 11f
            setPadding(0, dpToPx(8f), 0, 0)
        }
        panel.addView(opLabel)

        val opSeekBar = SeekBar(this).apply {
            max = 80
            progress = ((currentOpacity - 0.2f) * 100).toInt().coerceIn(0, 80)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    currentOpacity = (progress / 100f) + 0.2f
                    opLabel.text = "Opacity: ${(currentOpacity * 100).toInt()}%"
                    sendLivePreview(currentSize, currentOpacity)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    sharedPref.edit().putFloat("crosshair_opacity", currentOpacity).apply()
                }
            })
        }
        panel.addView(opSeekBar)

        val closeBtn = createMenuButton("Apply & Close", neonGreen)
        closeBtn.setOnClickListener {
            sharedPref.edit()
                .putFloat("crosshair_size", currentSize)
                .putFloat("crosshair_opacity", currentOpacity)
                .apply()
            closeMenu()
        }
        panel.addView(closeBtn)

        rootView.addView(panel)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val paramsMenu = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )

        try {
            windowManager.addView(rootView, paramsMenu)
            menuRootView = rootView
        } catch (_: Throwable) {
            menuRootView = null
        }
    }

    private fun sendLivePreview(size: Float, opacity: Float) {
        if (!isCrosshairRunning()) return
        try {
            val intent = Intent(this, CrosshairService::class.java).apply {
                action = CrosshairService.ACTION_LIVE_PREVIEW
                putExtra(CrosshairService.EXTRA_SIZE, size)
                putExtra(CrosshairService.EXTRA_OPACITY, opacity)
            }
            startService(intent)
        } catch (_: Throwable) {
        }
    }

    private fun createMenuButton(text: String, textColor: Int): TextView {
        val btn = TextView(this).apply {
            this.text = text
            setTextColor(textColor)
            textSize = 11f
            setTypeface(Typeface.DEFAULT_BOLD)
            gravity = Gravity.CENTER
            setPadding(dpToPx(10f), dpToPx(8f), dpToPx(10f), dpToPx(8f))
            background = getRoundedBackground(cardColor, dpToPx(6f).toFloat())
        }

        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, dpToPx(6f), 0, 0)
        }
        btn.layoutParams = params

        return btn
    }

    private fun closeMenu() {
        menuRootView?.let { root ->
            try {
                if (root.isAttachedToWindow) {
                    windowManager.removeView(root)
                }
            } catch (_: Throwable) {
            }
            menuRootView = null
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Gaming Toolbox",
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
            .setContentTitle("Gaming Toolbox Active")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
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

    private fun stopToolboxCleanly() {
        floatingIcon?.let { icon ->
            try {
                if (icon.isAttachedToWindow) {
                    windowManager.removeView(icon)
                }
            } catch (_: Throwable) {
            }
            floatingIcon = null
        }
        closeMenu()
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
        floatingIcon?.let { icon ->
            try {
                if (icon.isAttachedToWindow) {
                    windowManager.removeView(icon)
                }
            } catch (_: Throwable) {
            }
            floatingIcon = null
        }
        closeMenu()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
