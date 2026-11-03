@file:Suppress("UsePropertyAccessSyntax", "DEPRECATION")

package com.example.backgroundkiller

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

    private val bgColor = Color.parseColor("#F00A0A0A")
    private val cardColor = Color.parseColor("#1A1A1A")
    private val neonGreen = Color.parseColor("#39FF14")
    private val neonCyan = Color.parseColor("#00FFFF")
    private val neonRed = Color.parseColor("#FF3131")

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        checkRootAsync()
        createFloatingIcon()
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
            } catch (e: Exception) {
                false
            }
        }.start()
    }

    private fun isServiceRunning(serviceClass: Class<*>): Boolean {
        // SharedPreferences থেকে চেক করা হচ্ছে সার্ভিস চালু আছে কি না
        val prefName = when (serviceClass) {
            CrosshairService::class.java -> "crosshair_running"
            KillerService::class.java -> "killer_running"
            else -> return false
        }
        return getSharedPreferences("ServiceState", Context.MODE_PRIVATE).getBoolean(prefName, false)
    }

    private fun createFloatingIcon() {
        val icon = TextView(this).apply {
            text = "⚙️ ON"
            textSize = 12f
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
        floatingIcon?.text = "❌ OFF"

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

        val panelWidth = (resources.displayMetrics.widthPixels * 0.55).toInt()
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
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

        val appSelectBtn = createMenuButton("🛡️  SELECT APPS", neonCyan)
        appSelectBtn.setOnClickListener {
            val intent = Intent(this@ToolboxService, MainActivity::class.java)
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            intent.putExtra("OPEN_SCREEN", "selector")
            startActivity(intent)
            closeMenu()
        }
        panel.addView(appSelectBtn)

        // ৩. KILL APPS (RAM) টগল বাটন
        val isKillerRunning = isServiceRunning(KillerService::class.java)
        val killBtn = createMenuButton(if (isKillerRunning) "🧹  RAM CLEANER: ON" else "🧹  RAM CLEANER: OFF", neonGreen)
        killBtn.setOnClickListener {
            if (isServiceRunning(KillerService::class.java)) {
                // STOP ইন্টেন্ট পাঠানো
                val stopIntent = Intent(this, KillerService::class.java).apply { action = "STOP" }
                startService(stopIntent)
                killBtn.text = "🧹  RAM CLEANER: OFF"
                Toast.makeText(this, "RAM Cleaner Stopped", Toast.LENGTH_SHORT).show()
            } else {
                // START ইন্টেন্ট পাঠানো
                val startIntent = Intent(this, KillerService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(startIntent) else startService(startIntent)
                killBtn.text = "🧹  RAM CLEANER: ON"
                Toast.makeText(this, "RAM Cleaner Started", Toast.LENGTH_SHORT).show()
            }
        }
        panel.addView(killBtn)

        val stopToolboxBtn = createMenuButton("🛑  STOP TOOLBOX", neonRed)
        stopToolboxBtn.setOnClickListener {
            Toast.makeText(this, "Toolbox Disabled", Toast.LENGTH_SHORT).show()
            stopSelf()
        }
        panel.addView(stopToolboxBtn)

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
        // ... (এইম সেটিংস মেনুর কোড আগের মতোই থাকবে, কোনো পরিবর্তন নেই)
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
            setPadding(0, 0, 0, 5)
        }
        panel.addView(headerTitle)

        val warningText = TextView(this).apply {
            text = "⚠️ Warning: Global aim may cause lag on low-end phones."
            setTextColor(neonRed)
            textSize = 9f
            setPadding(0, 0, 0, 10)
        }
        panel.addView(warningText)

        val isAimRunning = isServiceRunning(CrosshairService::class.java)
        val globalBtn = createMenuButton(if (isAimRunning) "🟢 GLOBAL AIM: ON" else "🔴 GLOBAL AIM: OFF", neonGreen)
        globalBtn.setOnClickListener {
            if (isServiceRunning(CrosshairService::class.java)) {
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
        }
        panel.addView(sizeLabel)

        val sizeSeekBar = SeekBar(this).apply {
            max = 150
            progress = ((currentSize - 0.5f) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    currentSize = (progress / 100f) + 0.5f
                    sizeLabel.text = "Size: ${(currentSize * 100).toInt()}%"
                    saveAimSettings(currentSize, currentOpacity, sharedPref)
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
                    saveAimSettings(currentSize, currentOpacity, sharedPref)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        panel.addView(opSeekBar)

        val colorLabel = TextView(this).apply {
            text = "Color:"
            setTextColor(Color.WHITE)
            textSize = 10f
            setPadding(0, 10, 0, 5)
        }
        panel.addView(colorLabel)

        val colorLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val colors = listOf(Color.GREEN, Color.RED, Color.CYAN, Color.WHITE, Color.BLACK)
        colors.forEach { colorInt ->
            val colorBtn = View(this).apply {
                background = getRoundedBackground(colorInt, 15f)
                setOnClickListener {
                    sharedPref.edit().putInt("outer_color", colorInt).apply()
                    restartCrosshairService()
                }
            }
            val params = LinearLayout.LayoutParams(30, 30)
            params.setMargins(8, 0, 8, 0)
            colorBtn.layoutParams = params
            colorLayout.addView(colorBtn)
        }
        panel.addView(colorLayout)

        val shapeLabel = TextView(this).apply {
            text = "Shape:"
            setTextColor(Color.WHITE)
            textSize = 10f
            setPadding(0, 10, 0, 5)
        }
        panel.addView(shapeLabel)

        val shapeLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val shapes = listOf("+", "O", "△", "□")
        shapes.forEachIndexed { index, shape ->
            val shapeBtn = TextView(this).apply {
                text = shape
                textSize = 16f
                setTextColor(neonGreen)
                gravity = Gravity.CENTER
                setPadding(10, 5, 10, 5)
                background = getRoundedBackground(cardColor, 10f)
                setOnClickListener {
                    sharedPref.edit().putInt("shape", index).apply()
                    restartCrosshairService()
                }
            }
            val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            params.setMargins(5, 0, 5, 0)
            shapeBtn.layoutParams = params
            shapeLayout.addView(shapeBtn)
        }
        panel.addView(shapeLayout)

        val closeBtn = createMenuButton("✅  APPLY & CLOSE", neonGreen)
        closeBtn.setOnClickListener { 
            closeMenu() 
        }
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

    private fun saveAimSettings(size: Float, opacity: Float, sharedPref: android.content.SharedPreferences) {
        sharedPref.edit()
            .putFloat("crosshair_size", size)
            .putFloat("crosshair_opacity", opacity)
            .apply()
        restartCrosshairService()
    }

    private fun restartCrosshairService() {
        if (isServiceRunning(CrosshairService::class.java)) {
            val stopIntent = Intent(this, CrosshairService::class.java).apply { action = "STOP" }
            startService(stopIntent)
            
            Handler(Looper.getMainLooper()).postDelayed({
                val startIntent = Intent(this, CrosshairService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(startIntent) else startService(startIntent)
            }, 100)
        }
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
            floatingIcon?.text = "⚙️ ON"
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        floatingIcon?.let { if (it.isAttachedToWindow) windowManager.removeView(it) }
        closeMenu()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}