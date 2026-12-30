package com.example.backgroundkiller

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

private data class GameHudState(
    val item: SelectorAppItem,
    val actionResult: ThermalActionResult,
    val telemetry: GameTelemetrySnapshot,
    val isRefreshingTelemetry: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FpsBoostScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = LocalAppPalette.current

    var privilegeStatus by remember { mutableStateOf(PrivilegeStatus.UNAVAILABLE) }
    var globalInfo by remember { mutableStateOf<GlobalOemInfo?>(null) }
    var gamesList by remember { mutableStateOf<List<SelectorAppItem>>(emptyList()) }
    var moreAppsList by remember { mutableStateOf<List<SelectorAppItem>>(emptyList()) }

    var selectedTab by remember { mutableStateOf(0) } // 0 = Games, 1 = More Apps
    var searchQuery by remember { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }
    var globalCardExpanded by remember { mutableStateOf(true) }
    var lastGlobalResult by remember { mutableStateOf<ThermalActionResult?>(null) }
    var lastGameResult by remember { mutableStateOf<ThermalActionResult?>(null) }
    var activeHudState by remember { mutableStateOf<GameHudState?>(null) }

    val coordinatorRecords by ThermalPolicyCoordinator.records.collectAsState()
    val activeGameCount = remember(coordinatorRecords) {
        coordinatorRecords.values.count {
            it.ownerFeature == ThermalOwnerFeature.PER_GAME_MODE &&
                it.status == ThermalRecordStatus.ACTIVE
        }
    }

    suspend fun reloadAllState() {
        val loaded = withContext(Dispatchers.IO) {
            AppIconCache.init(context)
            ThermalPolicyCoordinator.refreshInMemory(context)
            val prefs = context.getSharedPreferences("FpsPrefs", Context.MODE_PRIVATE)
            if (prefs.getBoolean("fps_boost", false)) {
                prefs.edit().putBoolean("fps_boost", false).apply()
            }
            val priv = ShellExecutor.getPrivilegeStatus(context, forceRefreshRoot = true)
            val global = ThermalPolicyEngine.inspectGlobalOemState(context)
            val selector = ThermalPolicyEngine.getSelectorApps(context)
            Triple(priv, global, selector)
        }
        privilegeStatus = loaded.first
        globalInfo = loaded.second
        gamesList = loaded.third.first
        moreAppsList = loaded.third.second
    }

    LaunchedEffect(Unit) {
        reloadAllState()
    }

    val displayedItems = remember(selectedTab, gamesList, moreAppsList, searchQuery) {
        val base = if (selectedTab == 0) gamesList else moreAppsList
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            base
        } else {
            base.filter {
                it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
        }
    }

    fun handlePermissionPromptIfNeeded() {
        if (privilegeStatus == PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED) {
            try {
                if (ShellExecutor.isShizukuBinderAlive()) {
                    Shizuku.requestPermission(1)
                }
            } catch (_: Throwable) {
            }
        }
    }

    activeHudState?.let { hud ->
        GameBoosterHudDialog(
            hudState = hud,
            onRefreshTelemetry = {
                if (!hud.isRefreshingTelemetry) {
                    activeHudState = hud.copy(isRefreshingTelemetry = true)
                    scope.launch {
                        val updatedSnap = try {
                            GameTelemetryReader.readTelemetry(
                                context = context,
                                targetPackage = hud.item.packageName,
                                forceRefresh = false
                            )
                        } catch (_: Throwable) {
                            GameTelemetrySnapshot("N/A", "N/A", "N/A", "Telemetry read error", 0L)
                        }
                        val latest = activeHudState
                        if (latest != null && latest.item.packageName == hud.item.packageName) {
                            activeHudState = latest.copy(
                                telemetry = updatedSnap,
                                isRefreshingTelemetry = false
                            )
                        }
                    }
                }
            },
            onClose = { activeHudState = null }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .systemBarsPadding()
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "< Back",
                color = palette.accentCyan,
                fontFamily = palette.fontFamily,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable { onBack() }
            )
            Text(
                text = "Thermal & Game Control",
                color = palette.accentGreen,
                fontFamily = palette.fontFamily,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        val privText = when (privilegeStatus) {
            PrivilegeStatus.ROOT_ACTIVE -> "Privilege: Root Active"
            PrivilegeStatus.SHIZUKU_CONNECTED -> "Privilege: Shizuku Connected"
            PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED -> "Privilege: Grant Shizuku Permission"
            PrivilegeStatus.UNAVAILABLE -> "Privilege: Unavailable (Root/Shizuku required)"
        }
        val privColor = when (privilegeStatus) {
            PrivilegeStatus.ROOT_ACTIVE, PrivilegeStatus.SHIZUKU_CONNECTED -> palette.accentGreen
            PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED -> palette.accentCyan
            PrivilegeStatus.UNAVAILABLE -> palette.accentRed
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.surfaceAlt, RoundedCornerShape(palette.cardCorner))
                .border(1.dp, privColor.copy(alpha = 0.45f), RoundedCornerShape(palette.cardCorner))
                .clickable {
                    scope.launch {
                        reloadAllState()
                        handlePermissionPromptIfNeeded()
                    }
                }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = privText,
                color = privColor,
                fontFamily = palette.fontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (privilegeStatus == PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED) "Grant" else "Refresh",
                color = palette.accentCyan,
                fontFamily = palette.fontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Section 1: Global OEM Freeze Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = palette.surface),
            shape = RoundedCornerShape(palette.cardCorner),
            border = BorderStroke(1.dp, palette.borderSubtle)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { globalCardExpanded = !globalCardExpanded },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Global OEM Freeze",
                        color = palette.accentOrange,
                        fontFamily = palette.fontFamily,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (globalCardExpanded) "Hide" else "Show",
                        color = palette.accentCyan,
                        fontFamily = palette.fontFamily,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (globalCardExpanded) {
                    Spacer(modifier = Modifier.height(8.dp))
                    val info = globalInfo
                    if (info == null) {
                        Text(
                            text = "Detecting device brand & OEM service...",
                            color = palette.textSecondary,
                            fontFamily = palette.fontFamily,
                            fontSize = 11.sp
                        )
                    } else {
                        Text(
                            text = "Detected: ${info.brandTitle} | Target: ${info.targetPackage ?: "None"}",
                            color = palette.textPrimary,
                            fontFamily = palette.fontFamily,
                            fontSize = 11.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))

                        val currentStateLabel = when {
                            !info.isSupported -> "State: Unsupported (${info.unsupportedReason})"
                            info.isCurrentlySuspended && info.isOwnedByApp -> "State: ON (Suspended by App)"
                            info.isCurrentlySuspended -> "State: Suspended Externally (Preserved)"
                            else -> "State: OFF (Active)"
                        }
                        val stateColor = when {
                            !info.isSupported -> palette.accentRed
                            info.isCurrentlySuspended && info.isOwnedByApp -> palette.accentGreen
                            info.isCurrentlySuspended -> palette.accentOrange
                            else -> palette.textSecondary
                        }
                        Text(
                            text = currentStateLabel,
                            color = stateColor,
                            fontFamily = palette.fontFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )

                        lastGlobalResult?.let { res ->
                            Spacer(modifier = Modifier.height(4.dp))
                            val resColor = if (res.outcome == ThermalOutcome.SUCCESSFUL) {
                                palette.accentGreen
                            } else {
                                palette.accentRed
                            }
                            Text(
                                text = "${res.outcome.label}: ${res.message}",
                                color = resColor,
                                fontFamily = palette.fontFamily,
                                fontSize = 11.sp
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                enabled = !isBusy && info.isSupported && !info.isCurrentlySuspended,
                                onClick = {
                                    isBusy = true
                                    scope.launch {
                                        val res = ThermalPolicyEngine.enableGlobalOemFreeze(context)
                                        lastGlobalResult = res
                                        if (res.outcome == ThermalOutcome.PERMISSION_REQUIRED) {
                                            handlePermissionPromptIfNeeded()
                                        }
                                        reloadAllState()
                                        isBusy = false
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = palette.accentGreen),
                                shape = RoundedCornerShape(palette.cardCorner),
                                modifier = Modifier.weight(1f).heightIn(min = 38.dp)
                            ) {
                                Text(
                                    text = "Turn ON",
                                    color = palette.onAccentGreen,
                                    fontFamily = palette.fontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp
                                )
                            }

                            Button(
                                enabled = !isBusy && info.isSupported && info.isOwnedByApp,
                                onClick = {
                                    isBusy = true
                                    scope.launch {
                                        val res = ThermalPolicyEngine.disableGlobalOemFreeze(context)
                                        lastGlobalResult = res
                                        if (res.outcome == ThermalOutcome.PERMISSION_REQUIRED) {
                                            handlePermissionPromptIfNeeded()
                                        }
                                        reloadAllState()
                                        isBusy = false
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = palette.accentRed),
                                shape = RoundedCornerShape(palette.cardCorner),
                                modifier = Modifier.weight(1f).heightIn(min = 38.dp)
                            ) {
                                Text(
                                    text = "Turn OFF",
                                    color = palette.onAccentRed,
                                    fontFamily = palette.fontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Section 2: Per-Game Mode Selector (Games | More Apps)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val gamesSelected = selectedTab == 0
            Box(
                modifier = Modifier
                    .weight(1f)
                    .background(
                        if (gamesSelected) palette.accentCyan else palette.surface,
                        RoundedCornerShape(palette.cardCorner)
                    )
                    .border(
                        1.dp,
                        if (gamesSelected) palette.accentCyan else palette.borderSubtle,
                        RoundedCornerShape(palette.cardCorner)
                    )
                    .clickable { selectedTab = 0 }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Games (${gamesList.size})",
                    color = if (gamesSelected) palette.onAccentCyan else palette.textPrimary,
                    fontFamily = palette.fontFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            val moreSelected = selectedTab == 1
            Box(
                modifier = Modifier
                    .weight(1f)
                    .background(
                        if (moreSelected) palette.accentCyan else palette.surface,
                        RoundedCornerShape(palette.cardCorner)
                    )
                    .border(
                        1.dp,
                        if (moreSelected) palette.accentCyan else palette.borderSubtle,
                        RoundedCornerShape(palette.cardCorner)
                    )
                    .clickable { selectedTab = 1 }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "More Apps (${moreAppsList.size})",
                    color = if (moreSelected) palette.onAccentCyan else palette.textPrimary,
                    fontFamily = palette.fontFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (activeGameCount > 0) {
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                enabled = !isBusy,
                onClick = {
                    isBusy = true
                    scope.launch {
                        val res = ThermalPolicyEngine.restoreAllPerGame(context)
                        lastGameResult = res
                        reloadAllState()
                        isBusy = false
                    }
                },
                shape = RoundedCornerShape(palette.cardCorner),
                border = BorderStroke(1.dp, palette.accentRed),
                modifier = Modifier.fillMaxWidth().heightIn(min = 38.dp)
            ) {
                Text(
                    text = "Restore All Active Boosts ($activeGameCount)",
                    color = palette.accentRed,
                    fontFamily = palette.fontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
        }

        lastGameResult?.let { res ->
            Spacer(modifier = Modifier.height(6.dp))
            val resColor = if (res.outcome == ThermalOutcome.SUCCESSFUL) {
                palette.accentGreen
            } else {
                palette.accentRed
            }
            Text(
                text = "${res.outcome.label}: ${res.message}",
                color = resColor,
                fontFamily = palette.fontFamily,
                fontSize = 11.sp
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = {
                Text(
                    text = "Search by app name or package...",
                    color = palette.textSecondary,
                    fontFamily = palette.fontFamily,
                    fontSize = 12.sp
                )
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = palette.accentCyan,
                unfocusedBorderColor = palette.borderSubtle,
                focusedTextColor = palette.textPrimary,
                unfocusedTextColor = palette.textPrimary,
                cursorColor = palette.accentCyan
            ),
            shape = RoundedCornerShape(palette.cardCorner),
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (displayedItems.isEmpty()) {
                item(key = "empty_selector") {
                    Text(
                        text = if (selectedTab == 0) {
                            "No installed CATEGORY_GAME apps detected."
                        } else {
                            "No other installed user apps found."
                        },
                        color = palette.textSecondary,
                        fontFamily = palette.fontFamily,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                }
            } else {
                items(items = displayedItems, key = { it.packageName }) { item ->
                    SelectorAppRow(
                        item = item,
                        isBusy = isBusy,
                        onBoostClick = {
                            isBusy = true
                            scope.launch {
                                val res = ThermalPolicyEngine.boostGame(context, item)
                                lastGameResult = res

                                // Telemetry failure must never break or override Boost operation handling
                                if (res.outcome == ThermalOutcome.SUCCESSFUL) {
                                    val snap = try {
                                        GameTelemetryReader.readTelemetry(
                                            context = context,
                                            targetPackage = item.packageName,
                                            forceRefresh = false
                                        )
                                    } catch (_: Throwable) {
                                        GameTelemetrySnapshot("N/A", "N/A", "N/A", "Telemetry unavailable", 0L)
                                    }
                                    activeHudState = GameHudState(
                                        item = item.copy(isBoostedByApp = true, currentModeLabel = "Boost Active (performance)"),
                                        actionResult = res,
                                        telemetry = snap
                                    )
                                } else {
                                    if (res.outcome == ThermalOutcome.PERMISSION_REQUIRED) {
                                        handlePermissionPromptIfNeeded()
                                    }
                                    Toast.makeText(
                                        context,
                                        "${res.outcome.label}: ${res.message}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }

                                reloadAllState()
                                isBusy = false
                            }
                        },
                        onRestoreClick = {
                            isBusy = true
                            scope.launch {
                                val res = ThermalPolicyEngine.restoreGame(context, item.packageName)
                                lastGameResult = res
                                if (res.outcome == ThermalOutcome.PERMISSION_REQUIRED) {
                                    handlePermissionPromptIfNeeded()
                                }
                                Toast.makeText(
                                    context,
                                    "${res.outcome.label}: ${res.message}",
                                    Toast.LENGTH_SHORT
                                ).show()
                                reloadAllState()
                                isBusy = false
                            }
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
    }
}

@Composable
private fun GameBoosterHudDialog(
    hudState: GameHudState,
    onRefreshTelemetry: () -> Unit,
    onClose: () -> Unit
) {
    val palette = LocalAppPalette.current
    val radarProgress = remember { Animatable(0f) }

    // Bounded finite 1.7-second Radar/Pulse animation (no infinite redraws, no blur/particles)
    LaunchedEffect(hudState.item.packageName) {
        radarProgress.snapTo(0f)
        radarProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 1700, easing = LinearEasing)
        )
    }

    val isScanComplete = radarProgress.value >= 0.99f
    val cachedIcon = rememberCachedAppIcon(hudState.item.packageName)

    AlertDialog(
        onDismissRequest = onClose,
        title = {
            Column {
                Text(
                    text = if (isScanComplete) "Performance Mode Verified" else "Applying Game Boost HUD",
                    color = palette.accentGreen,
                    fontFamily = palette.fontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                Text(
                    text = hudState.item.label,
                    color = palette.textPrimary,
                    fontFamily = palette.fontFamily,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier.size(128.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val p = radarProgress.value.coerceIn(0f, 1f)
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val maxRadius = (size.minDimension / 2f) - 4.dp.toPx()

                        // Static radar rings
                        val ringStroke = Stroke(width = 1.2.dp.toPx())
                        drawCircle(palette.borderSubtle, radius = maxRadius, center = Offset(cx, cy), style = ringStroke)
                        drawCircle(palette.borderSubtle.copy(alpha = 0.7f), radius = maxRadius * 0.66f, center = Offset(cx, cy), style = ringStroke)
                        drawCircle(palette.borderSubtle.copy(alpha = 0.5f), radius = maxRadius * 0.33f, center = Offset(cx, cy), style = ringStroke)

                        // Crosshair grid lines
                        drawLine(palette.borderSubtle.copy(alpha = 0.5f), Offset(cx - maxRadius, cy), Offset(cx + maxRadius, cy), strokeWidth = 1.dp.toPx())
                        drawLine(palette.borderSubtle.copy(alpha = 0.5f), Offset(cx, cy - maxRadius), Offset(cx, cy + maxRadius), strokeWidth = 1.dp.toPx())

                        if (p < 0.99f) {
                            // Expanding pulse ring (2 pulses during 1.7s)
                            val pulseFraction = (p * 2f) % 1f
                            val pulseRadius = maxRadius * (0.28f + 0.72f * pulseFraction)
                            drawCircle(
                                color = palette.accentCyan.copy(alpha = (1f - pulseFraction) * 0.7f),
                                radius = pulseRadius,
                                center = Offset(cx, cy),
                                style = Stroke(width = 2.dp.toPx())
                            )

                            // Rotating radar sweep arc
                            val sweepStart = (p * 720f) - 90f
                            drawArc(
                                color = palette.accentGreen.copy(alpha = 0.45f),
                                startAngle = sweepStart,
                                sweepAngle = 60f,
                                useCenter = true,
                                topLeft = Offset(cx - maxRadius, cy - maxRadius),
                                size = Size(maxRadius * 2f, maxRadius * 2f)
                            )
                        } else {
                            // Settled verified outer indicator ring
                            drawCircle(
                                color = palette.accentGreen.copy(alpha = 0.85f),
                                radius = maxRadius,
                                center = Offset(cx, cy),
                                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                            )
                        }
                    }

                    Image(
                        bitmap = cachedIcon,
                        contentDescription = null,
                        modifier = Modifier.size(46.dp)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = hudState.actionResult.message,
                    color = palette.accentGreen,
                    fontFamily = palette.fontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Honest Telemetry Readout (RAM, Battery Temp, SurfaceFlinger Interval FPS or N/A)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.surfaceAlt, RoundedCornerShape(palette.cardCorner))
                        .border(1.dp, palette.borderSubtle, RoundedCornerShape(palette.cardCorner))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TelemetryRow(label = "RAM", value = hudState.telemetry.ramText)
                    TelemetryRow(label = "Battery Temp", value = hudState.telemetry.batteryTempText)
                    TelemetryRow(
                        label = "SurfaceFlinger FPS",
                        value = hudState.telemetry.fpsText,
                        highlight = hudState.telemetry.fpsText != "N/A"
                    )
                    Text(
                        text = hudState.telemetry.fpsDetail,
                        color = palette.textSecondary,
                        fontFamily = palette.fontFamily,
                        fontSize = 10.sp
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onClose,
                colors = ButtonDefaults.buttonColors(containerColor = palette.accentGreen)
            ) {
                Text("Done", color = palette.onAccentGreen, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(
                enabled = !hudState.isRefreshingTelemetry,
                onClick = onRefreshTelemetry
            ) {
                Text(
                    text = if (hudState.isRefreshingTelemetry) "Reading..." else "Refresh Stats",
                    color = palette.accentCyan
                )
            }
        },
        containerColor = palette.surface
    )
}

@Composable
private fun TelemetryRow(
    label: String,
    value: String,
    highlight: Boolean = false
) {
    val palette = LocalAppPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = palette.textSecondary,
            fontFamily = palette.fontFamily,
            fontSize = 11.sp
        )
        Text(
            text = value,
            color = if (highlight) palette.accentGreen else palette.textPrimary,
            fontFamily = palette.fontFamily,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SelectorAppRow(
    item: SelectorAppItem,
    isBusy: Boolean,
    onBoostClick: () -> Unit,
    onRestoreClick: () -> Unit
) {
    val palette = LocalAppPalette.current
    val icon = rememberCachedAppIcon(item.packageName)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.surface, RoundedCornerShape(palette.cardCorner))
            .border(
                1.dp,
                if (item.isBoostedByApp) palette.accentGreen else palette.borderSubtle,
                RoundedCornerShape(palette.cardCorner)
            )
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Image(
                bitmap = icon,
                contentDescription = null,
                modifier = Modifier.size(34.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.label,
                    color = palette.textPrimary,
                    fontFamily = palette.fontFamily,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = item.packageName,
                    color = palette.textSecondary,
                    fontFamily = palette.fontFamily,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (item.isSupportedForBoost) item.currentModeLabel else item.unsupportedReason,
                    color = when {
                        item.isBoostedByApp -> palette.accentGreen
                        !item.isSupportedForBoost -> palette.accentRed
                        else -> palette.textSecondary
                    },
                    fontFamily = palette.fontFamily,
                    fontSize = 10.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        if (!item.isSupportedForBoost) {
            Text(
                text = "Unsupported",
                color = palette.accentRed,
                fontFamily = palette.fontFamily,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .background(palette.surfaceAlt, RoundedCornerShape(6.dp))
                    .border(1.dp, palette.accentRed.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            )
        } else if (item.isBoostedByApp) {
            Button(
                enabled = !isBusy,
                onClick = onRestoreClick,
                colors = ButtonDefaults.buttonColors(containerColor = palette.accentRed),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.heightIn(min = 36.dp)
            ) {
                Text(
                    text = "Restore",
                    color = palette.onAccentRed,
                    fontFamily = palette.fontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
            }
        } else {
            Button(
                enabled = !isBusy,
                onClick = onBoostClick,
                colors = ButtonDefaults.buttonColors(containerColor = palette.accentGreen),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.heightIn(min = 36.dp)
            ) {
                Text(
                    text = "Boost",
                    color = palette.onAccentGreen,
                    fontFamily = palette.fontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
            }
        }
    }
}
