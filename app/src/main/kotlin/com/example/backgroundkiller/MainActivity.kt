package com.example.backgroundkiller

import android.Manifest
import android.app.Activity
import android.content.Context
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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {

    private var shizukuPermissionEvent = mutableStateOf(0)

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == 1) {
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                LogManager.addLog("> Shizuku permission granted.")
            } else {
                LogManager.addLog("> Shizuku permission denied.")
            }
            shizukuPermissionEvent.value++
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ShellExecutor.init(this)
        SettingsRepository.init(this)
        try {
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        } catch (_: Throwable) {
        }
        setContent {
            BackgroundKillerTheme {
                MainApp(shizukuEventTick = shizukuPermissionEvent.value)
            }
        }
    }

    override fun onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        } catch (_: Throwable) {
        }
        val killerRunning = getSharedPreferences("ServiceState", Context.MODE_PRIVATE)
            .getBoolean("killer_running", false)
        if (!killerRunning && !AppOperationService.isServiceRunning) {
            ShellExecutor.unbindShizukuService(this)
        }
        super.onDestroy()
    }
}

@Composable
fun MainApp(shizukuEventTick: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = LocalAppPalette.current

    var currentScreen by remember {
        mutableStateOf((context as? Activity)?.intent?.getStringExtra("OPEN_SCREEN") ?: "dashboard")
    }

    var showUpdateDialog by remember { mutableStateOf(false) }
    var newVersion by remember { mutableStateOf("") }
    var downloadUrl by remember { mutableStateOf("") }

    var privilegeStatus by remember { mutableStateOf(PrivilegeStatus.UNAVAILABLE) }
    var interruptedJob by remember { mutableStateOf<ActiveJobRecord?>(null) }
    var journalWarning by remember { mutableStateOf<String?>(null) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            LogManager.addLog("> Notification permission granted.")
        } else {
            LogManager.addLog("> Notification permission denied. Service notifications may be hidden.")
        }
    }

    LaunchedEffect(shizukuEventTick) {
        privilegeStatus = ShellExecutor.getPrivilegeStatus(context, forceRefreshRoot = true)
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        val startupCheck = withContext(Dispatchers.IO) {
            OperationJournal.migrateLegacyPrefsIfNeeded(context)
            OperationJournal.markInterruptedIfNotRunning(context, AppOperationService.isServiceRunning)
            val warning = OperationJournal.consumeCorruptionWarning()
            val pending = if (OperationJournal.hasPendingRecovery(context)) {
                OperationJournal.getActiveJob(context)
            } else {
                null
            }
            Pair(pending, warning)
        }
        interruptedJob = startupCheck.first
        journalWarning = startupCheck.second

        UpdateChecker.checkForUpdate(context) { version, url ->
            newVersion = version
            downloadUrl = url
            showUpdateDialog = true
        }
    }

    BackHandler(enabled = currentScreen != "dashboard") {
        currentScreen = "dashboard"
    }

    fun launchInterruptedAction(actionName: String, targetScreen: String, actionLabel: String) {
        scope.launch {
            val priv = ShellExecutor.getPrivilegeStatus(context, forceRefreshRoot = true)
            when (priv) {
                PrivilegeStatus.ROOT_ACTIVE, PrivilegeStatus.SHIZUKU_CONNECTED -> {
                    val intent = Intent(context, AppOperationService::class.java).apply {
                        action = actionName
                    }
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            context.startForegroundService(intent)
                        } else {
                            context.startService(intent)
                        }
                        currentScreen = targetScreen
                    } catch (e: Throwable) {
                        Toast.makeText(context, "Failed to start service: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
                PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED -> {
                    try {
                        if (ShellExecutor.isShizukuBinderAlive()) {
                            Shizuku.requestPermission(1)
                        }
                    } catch (_: Throwable) {
                    }
                    Toast.makeText(
                        context,
                        "Grant Shizuku permission to $actionLabel",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                PrivilegeStatus.UNAVAILABLE -> {
                    Toast.makeText(
                        context,
                        "Root or Shizuku required to $actionLabel",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    journalWarning?.let { warnText ->
        AlertDialog(
            onDismissRequest = { journalWarning = null },
            title = {
                Text(
                    text = "Journal Recovery Notice",
                    color = palette.accentRed,
                    fontFamily = palette.fontFamily,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = warnText,
                    color = palette.textPrimary,
                    fontFamily = palette.fontFamily,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = { journalWarning = null },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan)
                ) {
                    Text("OK", color = palette.onAccentCyan, fontWeight = FontWeight.Bold)
                }
            },
            containerColor = palette.surface
        )
    }

    interruptedJob?.let { job ->
        val pendingCount = job.items.count { it.status == ItemOpStatus.PENDING }
        val completedCount = job.items.count { it.status == ItemOpStatus.SUCCEEDED }
        val targetScreen = when (job.jobType) {
            OperationType.FREEZE, OperationType.RESTORE_FREEZE -> "freeze"
            OperationType.DISABLE, OperationType.RESTORE_DISABLE -> "disable"
        }
        AlertDialog(
            onDismissRequest = { interruptedJob = null },
            title = {
                Text(
                    text = "Interrupted ${job.jobType.name} Detected",
                    color = palette.accentCyan,
                    fontFamily = palette.fontFamily,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Previous operation was interrupted ($completedCount done, $pendingCount pending). Resume remaining items or dismiss to keep managed restore list intact?",
                    color = palette.textPrimary,
                    fontFamily = palette.fontFamily,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        interruptedJob = null
                        launchInterruptedAction(
                            actionName = AppOperationService.ACTION_RESUME_JOB,
                            targetScreen = targetScreen,
                            actionLabel = "resume"
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentGreen)
                ) {
                    Text("RESUME", color = palette.onAccentGreen, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (job.jobType == OperationType.FREEZE || job.jobType == OperationType.DISABLE) {
                        TextButton(
                            onClick = {
                                interruptedJob = null
                                val restoreAction = if (job.jobType == OperationType.FREEZE) {
                                    AppOperationService.ACTION_RESTORE_FREEZE
                                } else {
                                    AppOperationService.ACTION_RESTORE_DISABLE
                                }
                                launchInterruptedAction(
                                    actionName = restoreAction,
                                    targetScreen = targetScreen,
                                    actionLabel = "restore"
                                )
                            }
                        ) {
                            Text("RESTORE", color = palette.accentRed)
                        }
                    }
                    TextButton(
                        onClick = {
                            OperationJournal.clearActiveJob(context)
                            interruptedJob = null
                        }
                    ) {
                        Text("DISMISS", color = palette.textSecondary)
                    }
                }
            },
            containerColor = palette.surface
        )
    }

    if (showUpdateDialog) {
        AlertDialog(
            onDismissRequest = { showUpdateDialog = false },
            title = {
                Text(
                    text = "New Update Available!",
                    color = palette.accentGreen,
                    fontFamily = palette.fontFamily,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Version $newVersion is available.",
                    color = palette.textPrimary,
                    fontFamily = palette.fontFamily,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(downloadUrl)))
                        } catch (_: Throwable) {
                        }
                        showUpdateDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentGreen)
                ) {
                    Text("UPDATE NOW", color = palette.onAccentGreen, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showUpdateDialog = false }) {
                    Text("LATER", color = palette.textSecondary)
                }
            },
            containerColor = palette.surface
        )
    }

    when (currentScreen) {
        "dashboard" -> MainDashboard(
            privilegeStatus = privilegeStatus,
            onNavigateToFreeze = { currentScreen = "freeze" },
            onNavigateToDisable = { currentScreen = "disable" },
            onNavigateToSelector = { currentScreen = "selector" },
            onNavigateToFps = { currentScreen = "fps" },
            onNavigateToSettings = { currentScreen = "settings" },
            onNavigateToCrosshair = {
                if (Settings.canDrawOverlays(context)) {
                    currentScreen = "crosshair"
                } else {
                    try {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + context.packageName)
                            )
                        )
                    } catch (_: Throwable) {
                    }
                }
            },
            onPrivilegeAction = {
                scope.launch {
                    val refreshed = ShellExecutor.getPrivilegeStatus(context, forceRefreshRoot = true)
                    privilegeStatus = refreshed
                    when (refreshed) {
                        PrivilegeStatus.ROOT_ACTIVE -> {
                            LogManager.addLog("> Root access is active. Shizuku is not required.")
                            Toast.makeText(context, "Root access active", Toast.LENGTH_SHORT).show()
                        }
                        PrivilegeStatus.SHIZUKU_CONNECTED -> {
                            LogManager.addLog("> Shizuku is connected and authorized.")
                            Toast.makeText(context, "Shizuku connected", Toast.LENGTH_SHORT).show()
                        }
                        PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED -> {
                            LogManager.addLog("> Requesting Shizuku permission...")
                            try {
                                if (ShellExecutor.isShizukuBinderAlive()) {
                                    Shizuku.requestPermission(1)
                                }
                            } catch (e: Throwable) {
                                LogManager.addLog("> Error requesting Shizuku: ${e.message}")
                            }
                        }
                        PrivilegeStatus.UNAVAILABLE -> {
                            LogManager.addLog("> Root unavailable and Shizuku service not running.")
                            Toast.makeText(
                                context,
                                "Root not found. Start Shizuku app first.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        )
        "freeze" -> AppFreezeScreen(onBack = { currentScreen = "dashboard" })
        "disable" -> AppDisableScreen(onBack = { currentScreen = "dashboard" })
        "selector" -> AppSelectorScreen(onBack = { currentScreen = "dashboard" })
        "fps" -> FpsBoostScreen(onBack = { currentScreen = "dashboard" })
        "crosshair" -> CrosshairSettingsScreen(onBack = { currentScreen = "dashboard" })
        "settings" -> SettingsScreen(onBack = { currentScreen = "dashboard" })
    }
}

@Composable
fun MainDashboard(
    privilegeStatus: PrivilegeStatus,
    onNavigateToFreeze: () -> Unit,
    onNavigateToDisable: () -> Unit,
    onNavigateToSelector: () -> Unit,
    onNavigateToFps: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToCrosshair: () -> Unit,
    onPrivilegeAction: () -> Unit
) {
    val context = LocalContext.current
    val palette = LocalAppPalette.current
    val versionName = remember { UpdateChecker.getCurrentVersion(context) }

    val privButtonText = when (privilegeStatus) {
        PrivilegeStatus.ROOT_ACTIVE -> "ROOT ACCESS ACTIVE"
        PrivilegeStatus.SHIZUKU_CONNECTED -> "SHIZUKU CONNECTED"
        PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED -> "GRANT SHIZUKU PERMISSION"
        PrivilegeStatus.UNAVAILABLE -> "CHECK ROOT / CONNECT SHIZUKU"
    }
    val privButtonColor = when (privilegeStatus) {
        PrivilegeStatus.ROOT_ACTIVE -> palette.accentGreen
        PrivilegeStatus.SHIZUKU_CONNECTED, PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED -> palette.accentCyan
        PrivilegeStatus.UNAVAILABLE -> palette.accentOrange
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (palette.isDeveloper) "BACKGROUND KILLER //" else "BACKGROUND KILLER",
                    color = palette.accentGreen,
                    fontFamily = palette.fontFamily,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "v$versionName | ${palette.mode.title}",
                    color = palette.textSecondary,
                    fontFamily = palette.fontFamily,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier
                    .background(palette.surface, RoundedCornerShape(palette.cardCorner))
                    .border(1.dp, palette.accentCyan.copy(alpha = 0.7f), RoundedCornerShape(palette.cardCorner))
                    .clickable { onNavigateToSettings() }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "SETTINGS",
                    color = palette.accentCyan,
                    fontFamily = palette.fontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }

        if (palette.isDeveloper) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surfaceAlt, RoundedCornerShape(6.dp))
                    .border(1.dp, palette.borderSubtle, RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "HUD::ACTIVE",
                    color = palette.accentPurple,
                    fontFamily = palette.fontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "PRIV::${privilegeStatus.name}",
                    color = privButtonColor,
                    fontFamily = palette.fontFamily,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Button(
            onClick = { onPrivilegeAction() },
            colors = ButtonDefaults.buttonColors(containerColor = palette.surfaceAlt),
            shape = RoundedCornerShape(palette.cardCorner),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 42.dp)
                .border(1.dp, privButtonColor, RoundedCornerShape(palette.cardCorner))
        ) {
            Text(
                text = privButtonText,
                color = privButtonColor,
                fontFamily = palette.fontFamily,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DashboardCard(
                title = "FREEZE APPS",
                icon = "🧊",
                color = palette.accentCyan,
                modifier = Modifier.weight(1f),
                onClick = onNavigateToFreeze
            )
            DashboardCard(
                title = "DISABLE APPS",
                icon = "🚫",
                color = palette.accentRed,
                modifier = Modifier.weight(1f),
                onClick = onNavigateToDisable
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DashboardCard(
                title = "RAM CLEANER",
                icon = "🧹",
                color = palette.accentGreen,
                modifier = Modifier.weight(1f),
                onClick = onNavigateToSelector
            )
            DashboardCard(
                title = "FPS BOOST",
                icon = "🔥",
                color = palette.accentOrange,
                modifier = Modifier.weight(1f),
                onClick = onNavigateToFps
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        DashboardCard(
            title = "AIM SETTINGS",
            icon = "🎯",
            color = palette.accentPurple,
            modifier = Modifier.fillMaxWidth(),
            onClick = onNavigateToCrosshair
        )

        Spacer(modifier = Modifier.height(10.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DashboardCard(
                title = "START TOOLBOX",
                icon = "⚙️",
                color = palette.accentBlue,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (Settings.canDrawOverlays(context)) {
                        try {
                            val intent = Intent(context, ToolboxService::class.java)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                context.startForegroundService(intent)
                            } else {
                                context.startService(intent)
                            }
                            LogManager.addLog("> Toolbox Started.")
                            Toast.makeText(context, "Toolbox Started", Toast.LENGTH_SHORT).show()
                        } catch (e: Throwable) {
                            Toast.makeText(context, "Failed: ${e.message}", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Toast.makeText(context, "Please grant Overlay Permission", Toast.LENGTH_SHORT).show()
                        try {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:" + context.packageName)
                                )
                            )
                        } catch (_: Throwable) {
                        }
                    }
                }
            )
            DashboardCard(
                title = "STOP TOOLBOX",
                icon = "🛑",
                color = palette.accentRed,
                modifier = Modifier.weight(1f),
                onClick = {
                    context.stopService(Intent(context, ToolboxService::class.java))
                    LogManager.addLog("> Toolbox Stopped.")
                    Toast.makeText(context, "Toolbox Stopped", Toast.LENGTH_SHORT).show()
                }
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        LiveTerminalBox()

        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "Developer: tuhin118 | TikTok: @error_game_ar",
            color = palette.textSecondary,
            fontFamily = palette.fontFamily,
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
    val palette = LocalAppPalette.current
    Card(
        modifier = modifier
            .heightIn(min = 90.dp)
            .clickable { onClick() },
        colors = CardDefaults.cardColors(containerColor = palette.surface),
        shape = RoundedCornerShape(palette.cardCorner),
        border = BorderStroke(1.dp, color.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(text = icon, fontSize = 24.sp)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = title,
                color = color,
                fontFamily = palette.fontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
