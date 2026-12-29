package com.example.backgroundkiller

import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

private data class FreezeAppItem(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppFreezeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = LocalAppPalette.current

    val sharedPref = remember { context.getSharedPreferences("FreezePrefs", Context.MODE_PRIVATE) }

    var allApps by remember { mutableStateOf<List<FreezeAppItem>>(emptyList()) }
    var whitelist by remember {
        mutableStateOf<Set<String>>(
            HashSet(sharedPref.getStringSet("freeze_whitelist", emptySet()) ?: emptySet())
        )
    }
    var managedFrozenCount by remember { mutableStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var actionErrorMsg by remember { mutableStateOf<String?>(null) }

    val listState = rememberLazyListState()
    val opState by AppOperationService.uiState.collectAsState()
    val isThisScreenOp = opState.jobType == OperationType.FREEZE ||
        opState.jobType == OperationType.RESTORE_FREEZE

    suspend fun refreshData() {
        val loaded = withContext(Dispatchers.IO) {
            AppIconCache.init(context)
            OperationJournal.migrateLegacyPrefsIfNeeded(context)
            val eligible = AppOperationService.getEligibleFreezeCandidates(context).map { candidate ->
                FreezeAppItem(
                    packageName = candidate.appInfo.packageName,
                    label = candidate.label,
                    isSystemApp = candidate.isSystemCatalogEntry
                )
            }
            val frozenMap = OperationJournal.getManagedFrozenMap(context)
            Pair(eligible, frozenMap.size)
        }
        allApps = loaded.first
        managedFrozenCount = loaded.second
    }

    LaunchedEffect(Unit) {
        refreshData()
    }

    LaunchedEffect(opState.isDone) {
        if (opState.isDone && isThisScreenOp) {
            refreshData()
        }
    }

    val partitionedApps = remember(allApps, whitelist, searchQuery) {
        val q = searchQuery.trim().lowercase()
        val filtered = if (q.isEmpty()) {
            allApps
        } else {
            allApps.filter { item ->
                item.label.lowercase().contains(q) || item.packageName.lowercase().contains(q)
            }
        }
        val keepRunning = ArrayList<FreezeAppItem>()
        val others = ArrayList<FreezeAppItem>()
        for (item in filtered) {
            if (whitelist.contains(item.packageName)) {
                keepRunning.add(item)
            } else {
                others.add(item)
            }
        }
        Pair(keepRunning, others)
    }
    val keepRunningApps = partitionedApps.first
    val otherApps = partitionedApps.second

    fun startFreezeOperation(action: String) {
        actionErrorMsg = null
        scope.launch {
            val status = ShellExecutor.getPrivilegeStatus(context, forceRefreshRoot = true)
            when (status) {
                PrivilegeStatus.ROOT_ACTIVE, PrivilegeStatus.SHIZUKU_CONNECTED -> {
                    val intent = Intent(context, AppOperationService::class.java).apply {
                        this.action = action
                    }
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            context.startForegroundService(intent)
                        } else {
                            context.startService(intent)
                        }
                    } catch (e: Throwable) {
                        actionErrorMsg = "Failed to start service: ${e.message}"
                    }
                }
                PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED -> {
                    try {
                        if (ShellExecutor.isShizukuBinderAlive()) {
                            Shizuku.requestPermission(1)
                        }
                    } catch (_: Throwable) {
                    }
                    actionErrorMsg = "Please grant Shizuku permission and try again."
                }
                PrivilegeStatus.UNAVAILABLE -> {
                    actionErrorMsg = "Root or Shizuku is required to perform this operation."
                    Toast.makeText(context, actionErrorMsg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    if (isThisScreenOp && (opState.isRunning || opState.isDone)) {
        val isRestore = opState.jobType == OperationType.RESTORE_FREEZE
        val frostProgress = remember { Animatable(0f) }
        var frostTargetPkg by remember { mutableStateOf("") }

        // Trigger lightweight Frost/Ice animation ONLY when an item is genuinely verified SUCCEEDED
        LaunchedEffect(opState.lastOutcomeEventId, isRestore, opState.privilegeLost) {
            if (!isRestore &&
                opState.lastOutcomeEventId > 0L &&
                opState.lastOutcomeSuccess &&
                !opState.privilegeLost &&
                opState.lastOutcomePackage.isNotBlank()
            ) {
                frostTargetPkg = opState.lastOutcomePackage
                frostProgress.snapTo(0f)
                frostProgress.animateTo(1f, animationSpec = tween(durationMillis = 280))
            } else if (!opState.lastOutcomeSuccess || opState.privilegeLost) {
                frostTargetPkg = ""
                frostProgress.snapTo(0f)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background)
                .systemBarsPadding()
        ) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (opState.isRunning) {
                        Text(
                            text = if (isRestore) "Restoring Apps..." else "Freezing Apps...",
                            color = if (isRestore) palette.accentRed else palette.accentCyan,
                            fontFamily = palette.fontFamily,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(bottom = 18.dp)
                        )

                        val displayPkg = opState.currentPackage.ifBlank { frostTargetPkg }
                        val showFrostOnDisplay = !isRestore &&
                            displayPkg.isNotBlank() &&
                            displayPkg == frostTargetPkg &&
                            frostProgress.value > 0f

                        Box(
                            modifier = Modifier.size(108.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (displayPkg.isNotBlank()) {
                                val cachedIcon = rememberCachedAppIcon(displayPkg)
                                Image(
                                    bitmap = cachedIcon,
                                    contentDescription = null,
                                    modifier = Modifier.size(86.dp)
                                )
                            } else if (!isRestore) {
                                Image(
                                    painter = painterResource(id = R.drawable.ic_freeze_mascot),
                                    contentDescription = null,
                                    modifier = Modifier.size(86.dp)
                                )
                            }

                            if (showFrostOnDisplay) {
                                val iceColor = palette.accentCyan
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val p = frostProgress.value.coerceIn(0f, 1f)
                                    val cx = size.width / 2f
                                    val cy = size.height / 2f
                                    val pad = 4.dp.toPx()

                                    drawRoundRect(
                                        color = iceColor.copy(alpha = 0.16f * p),
                                        cornerRadius = CornerRadius(16.dp.toPx(), 16.dp.toPx())
                                    )
                                    drawArc(
                                        color = iceColor.copy(alpha = 0.85f * p),
                                        startAngle = -90f,
                                        sweepAngle = 360f * p,
                                        useCenter = false,
                                        topLeft = Offset(pad, pad),
                                        size = androidx.compose.ui.geometry.Size(
                                            size.width - pad * 2f,
                                            size.height - pad * 2f
                                        ),
                                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                                    )

                                    val shardLen = 10.dp.toPx() * p
                                    val edge = size.width / 2f - pad
                                    // Lightweight geometric frost facets without heavy blur or particle allocation
                                    drawLine(
                                        color = Color(0xFFE0F7FA).copy(alpha = 0.8f * p),
                                        start = Offset(cx, cy - edge),
                                        end = Offset(cx, cy - edge + shardLen),
                                        strokeWidth = 2.dp.toPx(),
                                        cap = StrokeCap.Round
                                    )
                                    drawLine(
                                        color = Color(0xFFE0F7FA).copy(alpha = 0.8f * p),
                                        start = Offset(cx, cy + edge),
                                        end = Offset(cx, cy + edge - shardLen),
                                        strokeWidth = 2.dp.toPx(),
                                        cap = StrokeCap.Round
                                    )
                                    drawLine(
                                        color = Color(0xFFE0F7FA).copy(alpha = 0.8f * p),
                                        start = Offset(cx - edge, cy),
                                        end = Offset(cx - edge + shardLen, cy),
                                        strokeWidth = 2.dp.toPx(),
                                        cap = StrokeCap.Round
                                    )
                                    drawLine(
                                        color = Color(0xFFE0F7FA).copy(alpha = 0.8f * p),
                                        start = Offset(cx + edge, cy),
                                        end = Offset(cx + edge - shardLen, cy),
                                        strokeWidth = 2.dp.toPx(),
                                        cap = StrokeCap.Round
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = opState.currentAppName.ifBlank { opState.currentPackage },
                            color = palette.textPrimary,
                            fontFamily = palette.fontFamily,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Progress: ${opState.processedCount}/${opState.totalCount} | Verified OK: ${opState.succeededCount} | Failed: ${opState.failedCount}",
                            color = palette.textSecondary,
                            fontFamily = palette.fontFamily,
                            fontSize = 12.sp
                        )
                    } else {
                        val allGood = opState.failedCount == 0 && !opState.privilegeLost && opState.succeededCount > 0
                        val headerText = when {
                            opState.privilegeLost -> "Operation Paused: Privilege Lost"
                            opState.failedCount > 0 && opState.succeededCount == 0 -> "Operation Failed"
                            opState.failedCount > 0 -> "Completed with Errors"
                            allGood && isRestore -> "Apps Restored"
                            allGood -> "Apps Frozen"
                            else -> "Operation Finished"
                        }
                        val headerColor = when {
                            opState.privilegeLost || opState.failedCount > 0 -> palette.accentRed
                            allGood -> palette.accentGreen
                            else -> palette.accentCyan
                        }

                        // Only show Frozen Mascot success visual if operation genuinely succeeded without errors
                        if (allGood && !isRestore) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_freeze_mascot),
                                contentDescription = "Apps Frozen",
                                modifier = Modifier.size(64.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                        }

                        Text(
                            text = headerText,
                            color = headerColor,
                            fontFamily = palette.fontFamily,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = opState.statusMessage,
                            color = palette.textPrimary,
                            fontFamily = palette.fontFamily,
                            fontSize = 12.sp
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        Button(
                            onClick = {
                                AppOperationService.resetUiState()
                                scope.launch { refreshData() }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.accentCyan,
                                contentColor = palette.onAccentCyan
                            )
                        ) {
                            Text("Back to List", fontFamily = palette.fontFamily, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            SharedCommandTerminal(
                modifier = Modifier.padding(16.dp),
                defaultExpanded = true
            )
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background)
                .systemBarsPadding()
                .padding(horizontal = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_freeze_mascot),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Freeze Apps ($managedFrozenCount frozen)",
                        color = palette.accentCyan,
                        fontFamily = palette.fontFamily,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Text(
                text = "Select apps to Keep Running (Launcher & Keyboard auto-protected)",
                color = palette.textSecondary,
                fontFamily = palette.fontFamily,
                fontSize = 11.sp,
                modifier = Modifier.padding(bottom = 8.dp)
            )

            actionErrorMsg?.let { err ->
                Text(
                    text = err,
                    color = palette.accentRed,
                    fontFamily = palette.fontFamily,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }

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
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
            )

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (keepRunningApps.isNotEmpty()) {
                    item(key = "header_keep_running") {
                        FreezeSectionHeader(
                            title = "Keep Running (${keepRunningApps.size})",
                            color = palette.accentCyan
                        )
                    }
                    items(items = keepRunningApps, key = { it.packageName }) { item ->
                        FreezeAppRow(
                            item = item,
                            isChecked = true,
                            modifier = Modifier.animateItem(),
                            onToggle = { checked ->
                                val newList = if (checked) {
                                    HashSet(whitelist).apply { add(item.packageName) }
                                } else {
                                    HashSet(whitelist).apply { remove(item.packageName) }
                                }
                                whitelist = newList
                                sharedPref.edit().putStringSet("freeze_whitelist", newList).apply()
                            }
                        )
                    }
                }

                if (otherApps.isNotEmpty()) {
                    item(key = "header_other_apps") {
                        FreezeSectionHeader(
                            title = "Other Apps (${otherApps.size})",
                            color = palette.textSecondary
                        )
                    }
                    items(items = otherApps, key = { it.packageName }) { item ->
                        FreezeAppRow(
                            item = item,
                            isChecked = false,
                            modifier = Modifier.animateItem(),
                            onToggle = { checked ->
                                val newList = if (checked) {
                                    HashSet(whitelist).apply { add(item.packageName) }
                                } else {
                                    HashSet(whitelist).apply { remove(item.packageName) }
                                }
                                whitelist = newList
                                sharedPref.edit().putStringSet("freeze_whitelist", newList).apply()
                            }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        startFreezeOperation(AppOperationService.ACTION_FREEZE)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan),
                    shape = RoundedCornerShape(palette.cardCorner),
                    modifier = Modifier.weight(1f).heightIn(min = 45.dp)
                ) {
                    Text(
                        text = "Freeze",
                        color = palette.onAccentCyan,
                        fontFamily = palette.fontFamily,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Button(
                    onClick = {
                        if (managedFrozenCount == 0) {
                            actionErrorMsg = "No managed frozen apps to restore."
                            LogManager.addLog("> No managed frozen apps to restore.")
                            Toast.makeText(context, "No frozen apps to restore", Toast.LENGTH_SHORT).show()
                        } else {
                            startFreezeOperation(AppOperationService.ACTION_RESTORE_FREEZE)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentRed),
                    shape = RoundedCornerShape(palette.cardCorner),
                    modifier = Modifier.weight(1f).heightIn(min = 45.dp)
                ) {
                    Text(
                        text = "Restore",
                        color = palette.onAccentRed,
                        fontFamily = palette.fontFamily,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            SharedCommandTerminal(
                modifier = Modifier.padding(bottom = 8.dp),
                defaultExpanded = false
            )
        }
    }
}

@Composable
private fun FreezeSectionHeader(title: String, color: Color) {
    val palette = LocalAppPalette.current
    Text(
        text = title,
        color = color,
        fontFamily = palette.fontFamily,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
    )
}

@Composable
private fun FreezeAppRow(
    item: FreezeAppItem,
    isChecked: Boolean,
    modifier: Modifier = Modifier,
    onToggle: (Boolean) -> Unit
) {
    val palette = LocalAppPalette.current
    val icon = rememberCachedAppIcon(item.packageName)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.surface, RoundedCornerShape(palette.cardCorner))
            .border(
                1.dp,
                if (isChecked) palette.accentCyan else palette.borderSubtle,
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
                modifier = Modifier.size(32.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = item.label,
                        color = palette.textPrimary,
                        fontFamily = palette.fontFamily,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (item.isSystemApp) {
                        Text(
                            text = "SYSTEM",
                            color = palette.accentOrange,
                            fontFamily = palette.fontFamily,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .background(palette.surfaceAlt, RoundedCornerShape(4.dp))
                                .border(1.dp, palette.accentOrange.copy(alpha = 0.45f), RoundedCornerShape(4.dp))
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = item.packageName,
                    color = palette.textSecondary,
                    fontFamily = palette.fontFamily,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = isChecked,
            onCheckedChange = onToggle,
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.onAccentCyan,
                checkedTrackColor = palette.accentCyan,
                uncheckedThumbColor = palette.textSecondary,
                uncheckedTrackColor = palette.surfaceAlt
            )
        )
    }
}
