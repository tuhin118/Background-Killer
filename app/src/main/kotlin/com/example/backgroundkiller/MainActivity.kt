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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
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

private enum class DashboardCardIcon {
    FREEZE_MASCOT,
    DISABLE_PROHIBITED,
    RAM_CLEANER,
    THERMAL_BOOST,
    AIM_TARGET,
    TOOLBOX_START,
    TOOLBOX_STOP
}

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
        LogManager.init(this)
        AppIconCache.init(this)
        ShellExecutor.init(this)
        ShellExecutor.cancelPendingUnbind()
        SettingsRepository.init(this)
        UpdateChecker.init(this)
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

    override fun onResume() {
        super.onResume()
        UpdateChecker.refreshInstallPermissionState(this)
    }

    override fun onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        } catch (_: Throwable) {
        }
        val killerRunning = getSharedPreferences("ServiceState", Context.MODE_PRIVATE)
            .getBoolean("killer_running", false)
        ShellExecutor.requestUnbindWhenIdle(
            context = this,
            forceKeepBound = killerRunning || AppOperationService.isServiceRunning
        )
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

    var privilegeStatus by remember { mutableStateOf(PrivilegeStatus.UNAVAILABLE) }
    var interruptedJob by remember { mutableStateOf<ActiveJobRecord?>(null) }
    var journalWarnings by remember { mutableStateOf<List<String>>(emptyList()) }

    val updateState by UpdateChecker.uiState.collectAsState()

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
            ThermalPolicyCoordinator.reconcileOnStartup(context)

            val warningsList = ArrayList<String>(2)
            OperationJournal.consumeCorruptionWarning()?.let { opWarn ->
                warningsList.add("App Operation Journal: $opWarn")
            }
            if (ThermalPolicyCoordinator.isJournalLockedDueToCorruption()) {
                warningsList.add(
                    "Thermal Policy Journal: Both primary and backup files are invalid. Thermal operations are locked and halted for safety to preserve your existing state."
                )
            }

            val pending = if (OperationJournal.hasPendingRecovery(context)) {
                OperationJournal.getActiveJob(context)
            } else {
                null
            }
            Pair(pending, warningsList.toList())
        }
        interruptedJob = startupCheck.first
        journalWarnings = startupCheck.second

        UpdateChecker.checkOnAppLaunchIfDue(context)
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

    if (journalWarnings.isNotEmpty()) {
        val combinedMessage = journalWarnings.joinToString(separator = "\n\n")
        AlertDialog(
            onDismissRequest = { journalWarnings = emptyList() },
            title = {
                Text(
                    text = "Journal Recovery Notice",
                    color = palette.accentRed,
                    fontFamily = palette.fontFamily,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = combinedMessage,
                        color = palette.textPrimary,
                        fontFamily = palette.fontFamily,
                        fontSize = 13.sp
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { journalWarnings = emptyList() },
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
        val jobLabel = when (job.jobType) {
            OperationType.FREEZE -> "Freeze"
            OperationType.DISABLE -> "Disable"
            OperationType.RESTORE_FREEZE -> "Freeze Restore"
            OperationType.RESTORE_DISABLE -> "Disable Restore"
        }
        AlertDialog(
            onDismissRequest = { interruptedJob = null },
            title = {
                Text(
                    text = "Interrupted $jobLabel Detected",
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
                    Text("Resume", color = palette.onAccentGreen, fontWeight = FontWeight.Bold)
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
                            Text("Restore", color = palette.accentRed)
                        }
                    }
                    TextButton(
                        onClick = {
                            OperationJournal.clearActiveJob(context)
                            interruptedJob = null
                        }
                    ) {
                        Text("Dismiss", color = palette.textSecondary)
                    }
                }
            },
            containerColor = palette.surface
        )
    }

    val showOverlayUpdateModal = currentScreen != "settings" && (
        updateState is UpdateUiState.Available ||
            updateState is UpdateUiState.Downloading ||
            updateState is UpdateUiState.Verifying ||
            updateState is UpdateUiState.ReadyToInstall ||
            updateState is UpdateUiState.DeferredByOperation ||
            updateState is UpdateUiState.PermissionRequired ||
            updateState is UpdateUiState.InstallerLaunched ||
            (updateState is UpdateUiState.Error && (updateState as UpdateUiState.Error).metadata != null)
        )

    if (showOverlayUpdateModal) {
        UpdateActionDialog(
            state = updateState,
            onDownload = { meta -> UpdateChecker.startDownloadAndVerify(context, meta) },
            onCancelDownload = { UpdateChecker.cancelDownload() },
            onInstall = { UpdateChecker.launchInstallerIfSafe(context) },
            onGrantPermission = { UpdateChecker.openUnknownAppSourcesSettings(context) },
            onRetryConflictCheck = { UpdateChecker.refreshInstallPermissionState(context) },
            onDismiss = { UpdateChecker.dismissUpdateUi(context) }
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
private fun UpdateActionDialog(
    state: UpdateUiState,
    onDownload: (UpdateMetadata) -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
    onGrantPermission: () -> Unit,
    onRetryConflictCheck: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalAppPalette.current
    val title = when (state) {
        is UpdateUiState.Available -> "Update Available"
        is UpdateUiState.Downloading -> "Downloading Update"
        is UpdateUiState.Verifying -> "Verifying Package"
        is UpdateUiState.ReadyToInstall -> "Ready to Install"
        is UpdateUiState.DeferredByOperation -> "Installation Paused"
        is UpdateUiState.PermissionRequired -> "Permission Required"
        is UpdateUiState.InstallerLaunched -> "Installer Opened"
        is UpdateUiState.Error -> "Update Error"
        else -> "App Update"
    }

    AlertDialog(
        onDismissRequest = {
            if (state !is UpdateUiState.Downloading && state !is UpdateUiState.Verifying) {
                onDismiss()
            }
        },
        title = {
            Text(
                text = title,
                color = if (state is UpdateUiState.Error) palette.accentRed else palette.accentCyan,
                fontFamily = palette.fontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                when (state) {
                    is UpdateUiState.Available -> {
                        val meta = state.metadata
                        Text(
                            text = "v${state.currentVersion} -> v${meta.versionName} (Build ${meta.versionCode})",
                            color = palette.accentGreen,
                            fontFamily = palette.fontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Download size: ${UpdateChecker.formatMb(meta.apkSizeBytes)}",
                            color = palette.textSecondary,
                            fontFamily = palette.fontFamily,
                            fontSize = 12.sp
                        )
                        if (meta.releaseNotes.isNotBlank()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = meta.releaseNotes,
                                color = palette.textPrimary,
                                fontFamily = palette.fontFamily,
                                fontSize = 12.sp
                            )
                        }
                    }
                    is UpdateUiState.Downloading -> {
                        Text(
                            text = "${UpdateChecker.formatMb(state.downloadedBytes)} / ${UpdateChecker.formatMb(state.totalBytes)} (${state.progressPercent}%)",
                            color = palette.textPrimary,
                            fontFamily = palette.fontFamily,
                            fontSize = 12.sp
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                            color = palette.accentCyan,
                            trackColor = palette.surfaceAlt
                        )
                    }
                    is UpdateUiState.Verifying -> {
                        Text(
                            text = state.stage,
                            color = palette.textPrimary,
                            fontFamily = palette.fontFamily,
                            fontSize = 12.sp
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = palette.accentGreen,
                            trackColor = palette.surfaceAlt
                        )
                    }
                    is UpdateUiState.ReadyToInstall -> {
                        Text(
                            text = "Package v${state.metadata.versionName} passed SHA-256 and signature checks.",
                            color = palette.textPrimary,
                            fontFamily = palette.fontFamily,
                            fontSize = 13.sp
                        )
                    }
                    is UpdateUiState.DeferredByOperation -> {
                        Text(
                            text = "Update is verified, but cannot install now: ${state.reason}",
                            color = palette.accentOrange,
                            fontFamily = palette.fontFamily,
                            fontSize = 13.sp
                        )
                    }
                    is UpdateUiState.PermissionRequired -> {
                        Text(
                            text = "Grant 'Install unknown apps' permission in Android Settings to continue installation.",
                            color = palette.textPrimary,
                            fontFamily = palette.fontFamily,
                            fontSize = 13.sp
                        )
                    }
                    is UpdateUiState.InstallerLaunched -> {
                        Text(
                            text = "System package installer opened. Confirm or cancel installation there.",
                            color = palette.textPrimary,
                            fontFamily = palette.fontFamily,
                            fontSize = 13.sp
                        )
                    }
                    is UpdateUiState.Error -> {
                        Text(
                            text = state.message,
                            color = palette.accentRed,
                            fontFamily = palette.fontFamily,
                            fontSize = 13.sp
                        )
                    }
                    else -> {}
                }
            }
        },
        confirmButton = {
            when (state) {
                is UpdateUiState.Available -> {
                    Button(
                        onClick = { onDownload(state.metadata) },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentGreen)
                    ) {
                        Text("Download", color = palette.onAccentGreen, fontWeight = FontWeight.Bold)
                    }
                }
                is UpdateUiState.ReadyToInstall -> {
                    Button(
                        onClick = onInstall,
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentGreen)
                    ) {
                        Text("Install", color = palette.onAccentGreen, fontWeight = FontWeight.Bold)
                    }
                }
                is UpdateUiState.DeferredByOperation -> {
                    Button(
                        onClick = onRetryConflictCheck,
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan)
                    ) {
                        Text("Recheck", color = palette.onAccentCyan, fontWeight = FontWeight.Bold)
                    }
                }
                is UpdateUiState.PermissionRequired -> {
                    Button(
                        onClick = onGrantPermission,
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan)
                    ) {
                        Text("Grant Permission", color = palette.onAccentCyan, fontWeight = FontWeight.Bold)
                    }
                }
                is UpdateUiState.InstallerLaunched -> {
                    Button(
                        onClick = onInstall,
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan)
                    ) {
                        Text("Open Again", color = palette.onAccentCyan, fontWeight = FontWeight.Bold)
                    }
                }
                is UpdateUiState.Error -> {
                    val meta = state.metadata
                    if (state.canRetryDownload && meta != null) {
                        Button(
                            onClick = { onDownload(meta) },
                            colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan)
                        ) {
                            Text("Retry", color = palette.onAccentCyan, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Button(
                            onClick = onDismiss,
                            colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan)
                        ) {
                            Text("Close", color = palette.onAccentCyan, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                else -> {}
            }
        },
        dismissButton = {
            when (state) {
                is UpdateUiState.Downloading -> {
                    TextButton(onClick = onCancelDownload) {
                        Text("Cancel", color = palette.accentRed)
                    }
                }
                is UpdateUiState.Verifying -> {}
                else -> {
                    TextButton(onClick = onDismiss) {
                        Text(
                            text = if (state is UpdateUiState.Available) "Later" else "Close",
                            color = palette.textSecondary
                        )
                    }
                }
            }
        },
        containerColor = palette.surface
    )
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
        PrivilegeStatus.ROOT_ACTIVE -> "Root Access Active"
        PrivilegeStatus.SHIZUKU_CONNECTED -> "Shizuku Connected"
        PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED -> "Grant Shizuku Permission"
        PrivilegeStatus.UNAVAILABLE -> "Check Root / Connect Shizuku"
    }
    val privStatusLabel = when (privilegeStatus) {
        PrivilegeStatus.ROOT_ACTIVE -> "Privilege: Root"
        PrivilegeStatus.SHIZUKU_CONNECTED -> "Privilege: Shizuku"
        PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED -> "Privilege: Permission Required"
        PrivilegeStatus.UNAVAILABLE -> "Privilege: Unavailable"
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
                    text = "Background Killer",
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
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Settings",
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
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Profile: Developer HUD",
                    color = palette.accentPurple,
                    fontFamily = palette.fontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = privStatusLabel,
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
                title = "Freeze Apps",
                iconType = DashboardCardIcon.FREEZE_MASCOT,
                color = palette.accentCyan,
                modifier = Modifier.weight(1f),
                onClick = onNavigateToFreeze
            )
            DashboardCard(
                title = "Disable Apps",
                iconType = DashboardCardIcon.DISABLE_PROHIBITED,
                color = palette.accentRed,
                modifier = Modifier.weight(1f),
                onClick = onNavigateToDisable
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DashboardCard(
                title = "RAM Cleaner",
                iconType = DashboardCardIcon.RAM_CLEANER,
                color = palette.accentGreen,
                modifier = Modifier.weight(1f),
                onClick = onNavigateToSelector
            )
            DashboardCard(
                title = "Thermal & Game",
                iconType = DashboardCardIcon.THERMAL_BOOST,
                color = palette.accentOrange,
                modifier = Modifier.weight(1f),
                onClick = onNavigateToFps
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        DashboardCard(
            title = "Aim Settings",
            iconType = DashboardCardIcon.AIM_TARGET,
            color = palette.accentPurple,
            modifier = Modifier.fillMaxWidth(),
            onClick = onNavigateToCrosshair
        )

        Spacer(modifier = Modifier.height(10.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DashboardCard(
                title = "Start Toolbox",
                iconType = DashboardCardIcon.TOOLBOX_START,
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
                title = "Stop Toolbox",
                iconType = DashboardCardIcon.TOOLBOX_STOP,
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

        SharedCommandTerminal(defaultExpanded = true)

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
private fun DashboardCard(
    title: String,
    iconType: DashboardCardIcon,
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
            DashboardVectorIcon(iconType = iconType, tint = color)
            Spacer(modifier = Modifier.height(7.dp))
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

@Composable
private fun DashboardVectorIcon(
    iconType: DashboardCardIcon,
    tint: Color
) {
    if (iconType == DashboardCardIcon.FREEZE_MASCOT) {
        Image(
            painter = painterResource(id = R.drawable.ic_freeze_mascot),
            contentDescription = "Freeze Apps",
            modifier = Modifier.size(32.dp)
        )
        return
    }

    // Zero-allocation primitive Canvas vectors replace emoji clutter consistently across all ROMs
    Box(
        modifier = Modifier.size(28.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h / 2f
            val strokeW = 2.dp.toPx()

            when (iconType) {
                DashboardCardIcon.DISABLE_PROHIBITED -> {
                    val r = (w.coerceAtMost(h) / 2f) - strokeW
                    drawCircle(color = tint, radius = r, center = Offset(cx, cy), style = Stroke(width = strokeW))
                    val offset = r * 0.65f
                    drawLine(
                        color = tint,
                        start = Offset(cx - offset, cy - offset),
                        end = Offset(cx + offset, cy + offset),
                        strokeWidth = strokeW,
                        cap = StrokeCap.Round
                    )
                }
                DashboardCardIcon.RAM_CLEANER -> {
                    val boxSize = w * 0.56f
                    val left = cx - boxSize / 2f
                    val top = cy - boxSize / 2f
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(left, top),
                        size = Size(boxSize, boxSize),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                        style = Stroke(width = strokeW)
                    )
                    val pinLen = 3.dp.toPx()
                    drawLine(tint, Offset(cx - 4.dp.toPx(), top - pinLen), Offset(cx - 4.dp.toPx(), top), strokeW, StrokeCap.Round)
                    drawLine(tint, Offset(cx + 4.dp.toPx(), top - pinLen), Offset(cx + 4.dp.toPx(), top), strokeW, StrokeCap.Round)
                    drawLine(tint, Offset(cx - 4.dp.toPx(), top + boxSize), Offset(cx - 4.dp.toPx(), top + boxSize + pinLen), strokeW, StrokeCap.Round)
                    drawLine(tint, Offset(cx + 4.dp.toPx(), top + boxSize), Offset(cx + 4.dp.toPx(), top + boxSize + pinLen), strokeW, StrokeCap.Round)
                    drawLine(tint, Offset(cx - 3.dp.toPx(), cy), Offset(cx + 3.dp.toPx(), cy), strokeW, StrokeCap.Round)
                }
                DashboardCardIcon.THERMAL_BOOST -> {
                    val r = (w.coerceAtMost(h) / 2f) - strokeW
                    drawCircle(color = tint.copy(alpha = 0.3f), radius = r, center = Offset(cx, cy), style = Stroke(width = 1.4.dp.toPx()))
                    drawLine(tint, Offset(cx + 2.dp.toPx(), cy - r * 0.65f), Offset(cx - 3.5.dp.toPx(), cy + 1.dp.toPx()), strokeW, StrokeCap.Round)
                    drawLine(tint, Offset(cx - 3.5.dp.toPx(), cy + 1.dp.toPx()), Offset(cx + 2.5.dp.toPx(), cy + 1.dp.toPx()), strokeW, StrokeCap.Round)
                    drawLine(tint, Offset(cx + 2.5.dp.toPx(), cy + 1.dp.toPx()), Offset(cx - 2.dp.toPx(), cy + r * 0.65f), strokeW, StrokeCap.Round)
                }
                DashboardCardIcon.AIM_TARGET -> {
                    val r = (w.coerceAtMost(h) / 2f) - strokeW
                    drawCircle(color = tint, radius = r * 0.8f, center = Offset(cx, cy), style = Stroke(width = strokeW))
                    drawCircle(color = tint, radius = 2.dp.toPx(), center = Offset(cx, cy))
                    drawLine(tint, Offset(cx, cy - r), Offset(cx, cy - r * 0.45f), strokeW, StrokeCap.Round)
                    drawLine(tint, Offset(cx, cy + r * 0.45f), Offset(cx, cy + r), strokeW, StrokeCap.Round)
                    drawLine(tint, Offset(cx - r, cy), Offset(cx - r * 0.45f, cy), strokeW, StrokeCap.Round)
                    drawLine(tint, Offset(cx + r * 0.45f, cy), Offset(cx + r, cy), strokeW, StrokeCap.Round)
                }
                DashboardCardIcon.TOOLBOX_START -> {
                    val r = (w.coerceAtMost(h) / 2f) - 3.dp.toPx()
                    drawCircle(color = tint, radius = r, center = Offset(cx, cy), style = Stroke(width = strokeW))
                    drawCircle(color = tint, radius = r * 0.35f, center = Offset(cx, cy), style = Stroke(width = strokeW))
                    val tooth = 2.5.dp.toPx()
                    drawLine(tint, Offset(cx, cy - r - tooth), Offset(cx, cy - r), strokeW, StrokeCap.Round)
                    drawLine(tint, Offset(cx, cy + r), Offset(cx, cy + r + tooth), strokeW, StrokeCap.Round)
                    drawLine(tint, Offset(cx - r - tooth, cy), Offset(cx - r, cy), strokeW, StrokeCap.Round)
                    drawLine(tint, Offset(cx + r, cy), Offset(cx + r + tooth, cy), strokeW, StrokeCap.Round)
                }
                DashboardCardIcon.TOOLBOX_STOP -> {
                    val r = (w.coerceAtMost(h) / 2f) - strokeW
                    drawCircle(color = tint, radius = r, center = Offset(cx, cy), style = Stroke(width = strokeW))
                    val sq = r * 0.72f
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(cx - sq / 2f, cy - sq / 2f),
                        size = Size(sq, sq),
                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                    )
                }
                DashboardCardIcon.FREEZE_MASCOT -> {}
            }
        }
    }
}
