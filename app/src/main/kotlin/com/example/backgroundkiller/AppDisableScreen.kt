package com.example.backgroundkiller

import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

private data class DisableAppItem(
    val packageName: String,
    val label: String,
    val isCurrentlyDisabled: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppDisableScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = LocalAppPalette.current

    val sharedPref = remember { context.getSharedPreferences("DisablePrefs", Context.MODE_PRIVATE) }

    var allApps by remember { mutableStateOf<List<DisableAppItem>>(emptyList()) }
    var blacklist by remember {
        mutableStateOf<Set<String>>(
            HashSet(sharedPref.getStringSet("disable_blacklist", emptySet()) ?: emptySet())
        )
    }
    var managedDisabledCount by remember { mutableStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var actionErrorMsg by remember { mutableStateOf<String?>(null) }

    val listState = rememberLazyListState()
    val opState by AppOperationService.uiState.collectAsState()
    val isThisScreenOp = opState.jobType == OperationType.DISABLE ||
        opState.jobType == OperationType.RESTORE_DISABLE

    suspend fun refreshData() {
        val loaded = withContext(Dispatchers.IO) {
            AppIconCache.init(context)
            OperationJournal.migrateLegacyPrefsIfNeeded(context)
            val pm = context.packageManager
            val eligible = AppOperationService.getEligibleDisableApps(context).map { app ->
                val label = try {
                    pm.getApplicationLabel(app).toString().trim().ifEmpty { app.packageName }
                } catch (_: Throwable) {
                    app.packageName
                }
                DisableAppItem(
                    packageName = app.packageName,
                    label = label,
                    isCurrentlyDisabled = !app.enabled
                )
            }
            val disabledMap = OperationJournal.getManagedDisabledMap(context)
            Pair(eligible, disabledMap.size)
        }
        allApps = loaded.first
        managedDisabledCount = loaded.second
    }

    LaunchedEffect(Unit) {
        refreshData()
    }

    LaunchedEffect(opState.isDone) {
        if (opState.isDone && isThisScreenOp) {
            refreshData()
        }
    }

    val partitionedApps = remember(allApps, blacklist, searchQuery) {
        val q = searchQuery.trim().lowercase()
        val filtered = if (q.isEmpty()) {
            allApps
        } else {
            allApps.filter { item ->
                item.label.lowercase().contains(q) || item.packageName.lowercase().contains(q)
            }
        }
        val selected = ArrayList<DisableAppItem>()
        val others = ArrayList<DisableAppItem>()
        for (item in filtered) {
            if (blacklist.contains(item.packageName)) {
                selected.add(item)
            } else {
                others.add(item)
            }
        }
        Pair(selected, others)
    }
    val selectedApps = partitionedApps.first
    val otherApps = partitionedApps.second

    fun startDisableOperation(action: String) {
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
        val isRestore = opState.jobType == OperationType.RESTORE_DISABLE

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
                            text = if (isRestore) "RESTORING APPS..." else "DISABLING APPS...",
                            color = if (isRestore) palette.accentGreen else palette.accentRed,
                            fontFamily = palette.fontFamily,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(bottom = 20.dp)
                        )
                        if (opState.currentPackage.isNotBlank()) {
                            val cachedIcon = rememberCachedAppIcon(opState.currentPackage)
                            Image(
                                bitmap = cachedIcon,
                                contentDescription = null,
                                modifier = Modifier.size(96.dp)
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                        }
                        Text(
                            text = opState.currentAppName.ifBlank { opState.currentPackage },
                            color = palette.textPrimary,
                            fontFamily = palette.fontFamily,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Progress: ${opState.processedCount}/${opState.totalCount} | OK: ${opState.succeededCount} | Failed: ${opState.failedCount}",
                            color = palette.textSecondary,
                            fontFamily = palette.fontFamily,
                            fontSize = 12.sp
                        )
                    } else {
                        val allGood = opState.failedCount == 0 && !opState.privilegeLost && opState.succeededCount > 0
                        val headerText = when {
                            opState.privilegeLost -> "PAUSED: PRIVILEGE LOST"
                            opState.failedCount > 0 && opState.succeededCount == 0 -> "OPERATION FAILED"
                            opState.failedCount > 0 -> "COMPLETED WITH ERRORS"
                            allGood && isRestore -> "APPS RESTORED"
                            allGood -> "APPS DISABLED"
                            else -> "OPERATION FINISHED"
                        }
                        val headerColor = when {
                            opState.privilegeLost || opState.failedCount > 0 -> palette.accentRed
                            allGood -> palette.accentGreen
                            else -> palette.accentCyan
                        }
                        Text(
                            text = headerText,
                            color = headerColor,
                            fontFamily = palette.fontFamily,
                            fontSize = 20.sp,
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
                            Text("BACK TO LIST", fontFamily = palette.fontFamily, fontWeight = FontWeight.Bold)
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
                    text = "< BACK",
                    color = palette.accentCyan,
                    fontFamily = palette.fontFamily,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { onBack() }
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "DISABLE APPS ($managedDisabledCount disabled)",
                    color = palette.accentRed,
                    fontFamily = palette.fontFamily,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Text(
                text = "Select apps to DISABLE (Launcher & Keyboard auto-protected)",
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
                    focusedBorderColor = palette.accentRed,
                    unfocusedBorderColor = palette.borderSubtle,
                    focusedTextColor = palette.textPrimary,
                    unfocusedTextColor = palette.textPrimary,
                    cursorColor = palette.accentRed
                ),
                shape = RoundedCornerShape(palette.cardCorner),
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
            )

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (selectedApps.isNotEmpty()) {
                    item(key = "header_selected_disable") {
                        DisableSectionHeader(
                            title = "SELECTED TO DISABLE (${selectedApps.size})",
                            color = palette.accentRed
                        )
                    }
                    items(items = selectedApps, key = { it.packageName }) { item ->
                        DisableAppRow(
                            item = item,
                            isChecked = true,
                            modifier = Modifier.animateItem(),
                            onToggle = { checked ->
                                val newList = if (checked) {
                                    HashSet(blacklist).apply { add(item.packageName) }
                                } else {
                                    HashSet(blacklist).apply { remove(item.packageName) }
                                }
                                blacklist = newList
                                sharedPref.edit().putStringSet("disable_blacklist", newList).apply()
                            }
                        )
                    }
                }

                if (otherApps.isNotEmpty()) {
                    item(key = "header_other_disable") {
                        DisableSectionHeader(
                            title = "OTHER APPS (${otherApps.size})",
                            color = palette.textSecondary
                        )
                    }
                    items(items = otherApps, key = { it.packageName }) { item ->
                        DisableAppRow(
                            item = item,
                            isChecked = false,
                            modifier = Modifier.animateItem(),
                            onToggle = { checked ->
                                val newList = if (checked) {
                                    HashSet(blacklist).apply { add(item.packageName) }
                                } else {
                                    HashSet(blacklist).apply { remove(item.packageName) }
                                }
                                blacklist = newList
                                sharedPref.edit().putStringSet("disable_blacklist", newList).apply()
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
                        if (blacklist.isEmpty()) {
                            actionErrorMsg = "Select at least one app to disable."
                            Toast.makeText(context, actionErrorMsg, Toast.LENGTH_SHORT).show()
                        } else {
                            startDisableOperation(AppOperationService.ACTION_DISABLE)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentRed),
                    shape = RoundedCornerShape(palette.cardCorner),
                    modifier = Modifier.weight(1f).heightIn(min = 45.dp)
                ) {
                    Text(
                        text = "DISABLE",
                        color = palette.onAccentRed,
                        fontFamily = palette.fontFamily,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Button(
                    onClick = {
                        if (managedDisabledCount == 0) {
                            actionErrorMsg = "No managed disabled apps to restore."
                            LogManager.addLog("> No managed disabled apps to restore.")
                            Toast.makeText(context, "No disabled apps to restore", Toast.LENGTH_SHORT).show()
                        } else {
                            startDisableOperation(AppOperationService.ACTION_RESTORE_DISABLE)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentGreen),
                    shape = RoundedCornerShape(palette.cardCorner),
                    modifier = Modifier.weight(1f).heightIn(min = 45.dp)
                ) {
                    Text(
                        text = "RESTORE",
                        color = palette.onAccentGreen,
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
private fun DisableSectionHeader(title: String, color: Color) {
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
private fun DisableAppRow(
    item: DisableAppItem,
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
                if (isChecked || item.isCurrentlyDisabled) palette.accentRed else palette.borderSubtle,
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
                    if (item.isCurrentlyDisabled) {
                        Text(
                            text = "DISABLED",
                            color = palette.accentRed,
                            fontFamily = palette.fontFamily,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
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
                checkedThumbColor = palette.onAccentRed,
                checkedTrackColor = palette.accentRed,
                uncheckedThumbColor = palette.textSecondary,
                uncheckedTrackColor = palette.surfaceAlt
            )
        )
    }
}
