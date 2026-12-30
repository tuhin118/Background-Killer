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

    private data class OverlayThemeColors(
        val panelBg: Int,
        val cardBg: Int,
        val border: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val accentGreen: Int,
        val accentCyan: Int,
        val accentRed: Int,
        val fontScale: Float,
        val typeface: Typeface
    )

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

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        ShellExecutor.init(this)
        SettingsRepository.init(this)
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

    private fun currentOverlayTheme(): OverlayThemeColors {
        SettingsRepository.init(this)
        val settings = SettingsRepository.state.value
        val scale = settings.fontScale.scale
        return when (settings.themeMode) {
            AppThemeMode.DEVELOPER -> OverlayThemeColors(
                panelBg = Color.parseColor("#F0060913"),
                cardBg = Color.parseColor("#FF0D1322"),
                border = Color.parseColor("#FF1E293B"),
                textPrimary = Color.parseColor("#FFE6F1FF"),
                textSecondary = Color.parseColor("#FF94A3B8"),
                accentGreen = Color.parseColor("#FF39FF14"),
                accentCyan = Color.parseColor("#FF00FFFF"),
                accentRed = Color.parseColor("#FFFF3131"),
                fontScale = scale,
                typeface = Typeface.MONOSPACE
            )
            AppThemeMode.DARK -> OverlayThemeColors(
                panelBg = Color.parseColor("#F0121212"),
                cardBg = Color.parseColor("#FF1E1E1E"),
                border = Color.parseColor("#FF323232"),
                textPrimary = Color.parseColor("#FFECECEC"),
                textSecondary = Color.parseColor("#FFA8A8A8"),
                accentGreen = Color.parseColor("#FF4ADE80"),
                accentCyan = Color.parseColor("#FF38BDF8"),
                accentRed = Color.parseColor("#FFF87171"),
                fontScale = scale,
                typeface = Typeface.SANS_SERIF
            )
            AppThemeMode.LIGHT -> OverlayThemeColors(
                panelBg = Color.parseColor("#F5F4F6F9"),
                cardBg = Color.parseColor("#FFFFFFFF"),
                border = Color.parseColor("#FFCBD5E1"),
                textPrimary = Color.parseColor("#FF111827"),
                textSecondary = Color.parseColor("#FF4B5563"),
                accentGreen = Color.parseColor("#FF15803D"),
                accentCyan = Color.parseColor("#FF0369A1"),
                accentRed = Color.parseColor("#FFDC2626"),
                fontScale = scale,
                typeface = Typeface.SANS_SERIF
            )
        }
    }

    private fun scaledSp(baseSp: Float, fontScale: Float): Float {
        return (baseSp * fontScale).coerceIn(9f, 20f)
    }

    private fun getRoundedBackground(
        color: Int,
        radiusPx: Float,
        strokeColor: Int? = null,
        strokeWidthPx: Int = 0
    ): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusPx
            if (strokeColor != null && strokeWidthPx > 0) {
                setStroke(strokeWidthPx, strokeColor)
            }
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

    private fun applyFloatingIconStyle(icon: TextView, theme: OverlayThemeColors) {
        icon.setTextColor(theme.accentGreen)
        icon.textSize = scaledSp(12f, theme.fontScale)
        icon.setTypeface(theme.typeface, Typeface.BOLD)
        icon.background = getRoundedBackground(
            color = theme.panelBg,
            radiusPx = dpToPx(22f).toFloat(),
            strokeColor = theme.accentGreen,
            strokeWidthPx = dpToPx(1.2f).coerceAtLeast(1)
        )
    }

    private fun createFloatingIcon(): Boolean {
        val theme = currentOverlayTheme()
        val icon = TextView(this).apply {
            text = "TB"
            contentDescription = "Gaming Toolbox"
            gravity = Gravity.CENTER
            val padH = dpToPx(11f)
            val padV = dpToPx(9f)
            setPadding(padH, padV, padH, padV)
        }
        applyFloatingIconStyle(icon, theme)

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
                        if (menuRootView != null) {
                            closeMenu()
                        } else {
                            applyFloatingIconStyle(icon, currentOverlayTheme())
                            openToolboxMenu()
                        }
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

    private fun formatGlobalButtonState(info: GlobalOemInfo, theme: OverlayThemeColors): Pair<String, Int> {
        return when {
            !info.isSupported -> Pair("Global Freeze: Unsupported", theme.accentRed)
            info.isCurrentlySuspended && info.isOwnedByApp -> Pair("Global Freeze: On", theme.accentGreen)
            info.isCurrentlySuspended -> Pair("Global Freeze: External", theme.accentCyan)
            else -> Pair("Global Freeze: Off", theme.accentCyan)
        }
    }

    private fun openToolboxMenu() {
        if (menuRootView != null || !Settings.canDrawOverlays(this)) return
        val theme = currentOverlayTheme()

        val rootView = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#40000000"))
            isClickable = true
            setOnClickListener { closeMenu() }
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getRoundedBackground(
                color = theme.panelBg,
                radiusPx = dpToPx(12f).toFloat(),
                strokeColor = theme.border,
                strokeWidthPx = dpToPx(1f).coerceAtLeast(1)
            )
            val pad = dpToPx(14f)
            setPadding(pad, pad, pad, pad)
            isClickable = true
        }

        val panelParams = FrameLayout.LayoutParams(
            getPanelWidthPx(260f),
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
        }
        panel.layoutParams = panelParams

        val headerTitle = TextView(this).apply {
            text = "Gaming Toolbox"
            setTextColor(theme.accentGreen)
            textSize = scaledSp(13f, theme.fontScale)
            setTypeface(theme.typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dpToPx(6f))
        }
        panel.addView(headerTitle)

        val aimBtn = createMenuButton("Aim Settings", theme.accentGreen, theme)
        aimBtn.setOnClickListener {
            closeMenu()
            openAimSettingsMenu()
        }
        panel.addView(aimBtn)

        val moveAimBtn = createMenuButton("Move Aim Position", theme.accentCyan, theme)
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
        val (initialLabel, initialColor) = formatGlobalButtonState(initialInfo, theme)
        val globalFreezeBtn = createMenuButton(initialLabel, initialColor, theme)
        var toggleRunning = false

        globalFreezeBtn.setOnClickListener {
            if (toggleRunning) return@setOnClickListener
            toggleRunning = true
            globalFreezeBtn.text = "Global Freeze: Working..."
            serviceScope.launch {
                val res = ThermalPolicyEngine.toggleGlobalOemFreeze(this@ToolboxService)
                val latestTheme = currentOverlayTheme()
                val updatedInfo = ThermalPolicyEngine.inspectGlobalOemState(this@ToolboxService)
                val (newLabel, newColor) = formatGlobalButtonState(updatedInfo, latestTheme)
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

        val closeBtn = createMenuButton("Close Menu", theme.accentRed, theme)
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
        val theme = currentOverlayTheme()

        val rootView = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#80000000"))
            isClickable = true
            setOnClickListener { closeMenu() }
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getRoundedBackground(
                color = theme.panelBg,
                radiusPx = dpToPx(12f).toFloat(),
                strokeColor = theme.border,
                strokeWidthPx = dpToPx(1f).coerceAtLeast(1)
            )
            val pad = dpToPx(14f)
            setPadding(pad, pad, pad, pad)
            isClickable = true
        }

        val panelParams = FrameLayout.LayoutParams(
            getPanelWidthPx(290f),
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
        }
        panel.layoutParams = panelParams

        val sharedPref = getSharedPreferences("CrosshairPrefs", Context.MODE_PRIVATE)
        var currentSize = sharedPref.getFloat("crosshair_size", 1.0f).coerceIn(0.5f, 2.0f)
        var currentOpacity = sharedPref.getFloat("crosshair_opacity", 1.0f).coerceIn(0.2f, 1.0f)

        val headerTitle = TextView(this).apply {
            text = "Aim Customizer"
            setTextColor(theme.accentCyan)
            textSize = scaledSp(13f, theme.fontScale)
            setTypeface(theme.typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dpToPx(6f))
        }
        panel.addView(headerTitle)

        val isAimRunning = isCrosshairRunning()
        val globalBtn = createMenuButton(
            if (isAimRunning) "Global Aim: On" else "Global Aim: Off",
            if (isAimRunning) theme.accentGreen else theme.accentRed,
            theme
        )
        globalBtn.setOnClickListener {
            if (isCrosshairRunning()) {
                stopService(Intent(this, CrosshairService::class.java))
                globalBtn.text = "Global Aim: Off"
                globalBtn.setTextColor(theme.accentRed)
            } else {
                try {
                    val startIntent = Intent(this, CrosshairService::class.java)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(startIntent)
                    } else {
                        startService(startIntent)
                    }
                    globalBtn.text = "Global Aim: On"
                    globalBtn.setTextColor(theme.accentGreen)
                } catch (_: Throwable) {
                }
            }
        }
        panel.addView(globalBtn)

        val sizeLabel = TextView(this).apply {
            text = "Size: ${(currentSize * 100).toInt()}%"
            setTextColor(theme.textPrimary)
            textSize = scaledSp(11f, theme.fontScale)
            setTypeface(theme.typeface, Typeface.NORMAL)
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
            setTextColor(theme.textPrimary)
            textSize = scaledSp(11f, theme.fontScale)
            setTypeface(theme.typeface, Typeface.NORMAL)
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

        val closeBtn = createMenuButton("Apply & Close", theme.accentGreen, theme)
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

    private fun createMenuButton(
        text: String,
        textColor: Int,
        theme: OverlayThemeColors
    ): TextView {
        val btn = TextView(this).apply {
            this.text = text
            setTextColor(textColor)
            textSize = scaledSp(11.5f, theme.fontScale)
            setTypeface(theme.typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dpToPx(10f), dpToPx(9f), dpToPx(10f), dpToPx(9f))
            background = getRoundedBackground(
                color = theme.cardBg,
                radiusPx = dpToPx(6f).toFloat(),
                strokeColor = theme.border,
                strokeWidthPx = dpToPx(1f).coerceAtLeast(1)
            )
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
