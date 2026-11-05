package com.example.backgroundkiller

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {
    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == 1 && grantResult == PackageManager.PERMISSION_GRANTED) {
            LogManager.addLog("> Shizuku permission granted.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
        setContent { MainApp() }
    }

    override fun onResume() {
        super.onResume()
        val stopIntent = Intent(this, CrosshairService::class.java).apply { action = "STOP" }
        startService(stopIntent)
        val stopMoverIntent = Intent(this, CrosshairMoverService::class.java).apply { action = "STOP" }
        startService(stopMoverIntent)
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
    }
}

@Composable
fun MainApp() {
    val context = LocalContext.current
    var currentScreen by remember { 
        mutableStateOf((context as Activity).intent.getStringExtra("OPEN_SCREEN") ?: "dashboard") 
    }

    val cardColor = Color(0xFF151515)
    val neonGreen = Color(0xFF39FF14)
    
    var showUpdateDialog by remember { mutableStateOf(false) }
    var newVersion by remember { mutableStateOf("") }
    var downloadUrl by remember { mutableStateOf("") }

    // 🔔 নোটিফিকেশন পারমিশন লঞ্চার (Android 13+)
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            LogManager.addLog("> Notification permission granted.")
        } else {
            LogManager.addLog("> Notification permission denied. Some features may not work.")
        }
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        UpdateChecker.checkForUpdate(context) { version, url ->
            newVersion = version
            downloadUrl = url
            showUpdateDialog = true
        }
    }

    // 📱 ফোনের সিস্টেম ব্যাক বাটন হ্যান্ডলার
    // currentScreen যদি "dashboard" না হয়, তবে ব্যাক বাটনে চাপ দিলে ড্যাশবোর্ডে ফিরে আসবে
    BackHandler(enabled = currentScreen != "dashboard") {
        currentScreen = "dashboard"
    }

    if (showUpdateDialog) {
        AlertDialog(
            onDismissRequest = { showUpdateDialog = false },
            title = { Text(text = "🚀 New Update Available!", color = neonGreen, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold) },
            text = { Text(text = "Version $newVersion is now available on GitHub.", color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 14.sp) },
            confirmButton = {
                Button(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(downloadUrl)))
                    showUpdateDialog = false
                }, colors = ButtonDefaults.buttonColors(containerColor = neonGreen)) {
                    Text("UPDATE NOW", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showUpdateDialog = false }) { Text("LATER", color = Color.Gray) }
            },
            containerColor = cardColor
        )
    }

    when (currentScreen) {
        "dashboard" -> MainDashboard(
            onNavigateToFreeze = { currentScreen = "freeze" },
            onNavigateToDisable = { currentScreen = "disable" },
            onNavigateToSelector = { currentScreen = "selector" },
            onNavigateToFps = { currentScreen = "fps" },
            onNavigateToCrosshair = { 
                if (Settings.canDrawOverlays(context)) currentScreen = "crosshair" 
                else context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName)))
            },
            onShizukuConnect = {
                if (Shizuku.isPreV11() || Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    LogManager.addLog("> Shizuku already connected.")
                } else {
                    LogManager.addLog("> Requesting Shizuku permission...")
                    Shizuku.requestPermission(1)
                }
            }
        )
        "freeze" -> AppFreezeScreen(onBack = { currentScreen = "dashboard" })
        "disable" -> AppDisableScreen(onBack = { currentScreen = "dashboard" })
        "selector" -> AppSelectorScreen(onBack = { currentScreen = "dashboard" }) 
        "fps" -> FpsBoostScreen(onBack = { currentScreen = "dashboard" })
        "crosshair" -> CrosshairSettingsScreen(onBack = { currentScreen = "dashboard" })
    }
}

@Composable
fun MainDashboard(
    onNavigateToFreeze: () -> Unit,
    onNavigateToDisable: () -> Unit,
    onNavigateToSelector: () -> Unit,
    onNavigateToFps: () -> Unit,
    onNavigateToCrosshair: () -> Unit,
    onShizukuConnect: () -> Unit
) {
    val context = LocalContext.current
    val bgColor = Color(0xFF0A0A0A)
    val neonGreen = Color(0xFF39FF14)
    val neonCyan = Color(0xFF00FFFF)
    val neonRed = Color(0xFFFF3131)
    val neonPurple = Color(0xFFBF00FF)
    val neonOrange = Color(0xFFFFA500)
    val neonBlue = Color(0xFF1E90FF)
    val textColor = Color(0xFFAAAAAA)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "BACKGROUND KILLER",
            color = neonGreen,
            fontFamily = FontFamily.Monospace,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
        )
        Text(
            text = "v1.4.0 Pro Edition",
            color = textColor,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            modifier = Modifier.padding(bottom = 20.dp)
        )

        Button(
            onClick = { onShizukuConnect() },
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF001A1A)),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .border(1.dp, neonCyan, RoundedCornerShape(8.dp))
        ) {
            Text("CONNECT SHIZUKU", color = neonCyan, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(15.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DashboardCard(
                title = "FREEZE APPS",
                icon = "🧊",
                color = neonCyan,
                modifier = Modifier.weight(1f),
                onClick = onNavigateToFreeze
            )
            DashboardCard(
                title = "DISABLE APPS",
                icon = "🚫",
                color = neonRed,
                modifier = Modifier.weight(1f),
                onClick = onNavigateToDisable
            )
        }
        
        Spacer(modifier = Modifier.height(10.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DashboardCard(
                title = "RAM CLEANER",
                icon = "🧹",
                color = neonGreen,
                modifier = Modifier.weight(1f),
                onClick = onNavigateToSelector
            )
            DashboardCard(
                title = "FPS BOOST",
                icon = "🔥",
                color = neonOrange,
                modifier = Modifier.weight(1f),
                onClick = onNavigateToFps
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        DashboardCard(
            title = "AIM SETTINGS",
            icon = "🎯",
            color = neonPurple,
            modifier = Modifier.fillMaxWidth(),
            onClick = onNavigateToCrosshair
        )
        
        Spacer(modifier = Modifier.height(10.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DashboardCard(
                title = "START TOOLBOX",
                icon = "⚙️",
                color = neonBlue,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (Settings.canDrawOverlays(context)) {
                        val intent = Intent(context, ToolboxService::class.java)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            context.startForegroundService(intent)
                        } else {
                            context.startService(intent)
                        }
                        LogManager.addLog("> Toolbox Started.")
                        Toast.makeText(context, "Toolbox Started", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Please grant Overlay Permission", Toast.LENGTH_SHORT).show()
                        context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName)))
                    }
                }
            )
            DashboardCard(
                title = "STOP TOOLBOX",
                icon = "🛑",
                color = neonRed,
                modifier = Modifier.weight(1f),
                onClick = {
                    context.stopService(Intent(context, ToolboxService::class.java))
                    LogManager.addLog("> Toolbox Stopped.")
                    Toast.makeText(context, "Toolbox Stopped", Toast.LENGTH_SHORT).show()
                }
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        LiveTerminalBox()

        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "Developer: tuhin118 | TikTok: @error_game_ar",
            color = textColor,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp,
            modifier = Modifier.padding(bottom = 5.dp)
        )
    }
}

@Composable
fun DashboardCard(
    title: String,
    icon: String,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        modifier = modifier
            .height(90.dp)
            .clickable { onClick() },
        colors = CardDefaults.cardColors(containerColor = Color(0xFF151515)),
        shape = RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, color.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(text = icon, fontSize = 24.sp)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = title,
                color = color,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}