package com.example.backgroundkiller

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val palette = LocalAppPalette.current
    val settings by SettingsRepository.state.collectAsState()
    val updateState by UpdateChecker.uiState.collectAsState()

    val currentVersion = remember { UpdateChecker.getCurrentVersion(context) }
    val currentVersionCode = remember { UpdateChecker.getCurrentVersionCode(context) }

    LaunchedEffect(Unit) {
        UpdateChecker.init(context)
        UpdateChecker.refreshInstallPermissionState(context)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "< Back",
                color = palette.accentCyan,
                fontFamily = palette.fontFamily,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable { onBack() }
                    .padding(vertical = 4.dp, horizontal = 2.dp)
            )
            Text(
                text = "Settings",
                color = palette.accentGreen,
                fontFamily = palette.fontFamily,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Text(
            text = "Theme Mode",
            color = palette.textSecondary,
            fontFamily = palette.fontFamily,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AppThemeMode.entries.forEach { mode ->
                val selected = settings.themeMode == mode
                val borderColor = if (selected) palette.accentCyan else palette.borderSubtle
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 58.dp)
                        .clickable { SettingsRepository.setThemeMode(context, mode) },
                    colors = CardDefaults.cardColors(containerColor = palette.surface),
                    shape = RoundedCornerShape(palette.cardCorner),
                    border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { SettingsRepository.setThemeMode(context, mode) },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = palette.accentCyan,
                                    unselectedColor = palette.textSecondary
                                )
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = mode.title,
                                    color = palette.textPrimary,
                                    fontFamily = palette.fontFamily,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = mode.subtitle,
                                    color = palette.textSecondary,
                                    fontFamily = palette.fontFamily,
                                    fontSize = 11.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            val swatchColors = when (mode) {
                                AppThemeMode.DEVELOPER -> listOf(
                                    Color(0xFF060913),
                                    Color(0xFF39FF14),
                                    Color(0xFF00FFFF),
                                    Color(0xFFBF00FF)
                                )
                                AppThemeMode.DARK -> listOf(
                                    Color(0xFF121212),
                                    Color(0xFF4ADE80),
                                    Color(0xFF38BDF8)
                                )
                                AppThemeMode.LIGHT -> listOf(
                                    Color(0xFFF4F6F9),
                                    Color(0xFF15803D),
                                    Color(0xFF0369A1)
                                )
                            }
                            swatchColors.forEach { swatch ->
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .background(swatch, CircleShape)
                                        .border(1.dp, palette.borderSubtle, CircleShape)
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        Text(
            text = "Font Size Control",
            color = palette.textSecondary,
            fontFamily = palette.fontFamily,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AppFontScale.entries.forEach { option ->
                val selected = settings.fontScale == option
                val borderColor = if (selected) palette.accentGreen else palette.borderSubtle
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { SettingsRepository.setFontScale(context, option) },
                    colors = CardDefaults.cardColors(containerColor = palette.surface),
                    shape = RoundedCornerShape(palette.cardCorner),
                    border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = selected,
                            onClick = { SettingsRepository.setFontScale(context, option) },
                            colors = RadioButtonDefaults.colors(
                                selectedColor = palette.accentGreen,
                                unselectedColor = palette.textSecondary
                            )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = option.title,
                            color = palette.textPrimary,
                            fontFamily = palette.fontFamily,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        Text(
            text = "Command Terminal",
            color = palette.textSecondary,
            fontFamily = palette.fontFamily,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    SettingsRepository.setTerminalEnabled(context, !settings.terminalEnabled)
                },
            colors = CardDefaults.cardColors(containerColor = palette.surface),
            shape = RoundedCornerShape(palette.cardCorner),
            border = BorderStroke(
                1.dp,
                if (settings.terminalEnabled) palette.accentCyan else palette.borderSubtle
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Show Embedded Command Table",
                        color = palette.textPrimary,
                        fontFamily = palette.fontFamily,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = "Displays read-only history on Home, Freeze, and Disable screens. Command history continues recording while OFF.",
                        color = palette.textSecondary,
                        fontFamily = palette.fontFamily,
                        fontSize = 11.sp
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = settings.terminalEnabled,
                    onCheckedChange = { enabled ->
                        SettingsRepository.setTerminalEnabled(context, enabled)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = palette.onAccentCyan,
                        checkedTrackColor = palette.accentCyan,
                        uncheckedThumbColor = palette.textSecondary,
                        uncheckedTrackColor = palette.surfaceAlt
                    )
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        Text(
            text = "App Updates",
            color = palette.textSecondary,
            fontFamily = palette.fontFamily,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        UpdateSettingsCard(
            currentVersion = currentVersion,
            currentVersionCode = currentVersionCode,
            updateState = updateState,
            lastCheckedMs = UpdateChecker.getLastCheckedMs(context),
            onCheckUpdates = { UpdateChecker.checkForUpdate(context, manual = true) },
            onStartDownload = { meta -> UpdateChecker.startDownloadAndVerify(context, meta) },
            onCancelDownload = { UpdateChecker.cancelDownload() },
            onInstall = { UpdateChecker.launchInstallerIfSafe(context) },
            onOpenUnknownSources = { UpdateChecker.openUnknownAppSourcesSettings(context) },
            onRetryInstallCheck = { UpdateChecker.refreshInstallPermissionState(context) }
        )

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun UpdateSettingsCard(
    currentVersion: String,
    currentVersionCode: Long,
    updateState: UpdateUiState,
    lastCheckedMs: Long,
    onCheckUpdates: () -> Unit,
    onStartDownload: (UpdateMetadata) -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
    onOpenUnknownSources: () -> Unit,
    onRetryInstallCheck: () -> Unit
) {
    val palette = LocalAppPalette.current
    val lastCheckedLabel = remember(lastCheckedMs, updateState) {
        if (lastCheckedMs <= 0L) {
            "Not checked yet"
        } else {
            val fmt = SimpleDateFormat("MMM dd, yyyy HH:mm", Locale.getDefault())
            "Last checked: ${fmt.format(Date(lastCheckedMs))}"
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = palette.surface),
        shape = RoundedCornerShape(palette.cardCorner),
        border = BorderStroke(1.dp, palette.borderSubtle)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Installed Version",
                    color = palette.textSecondary,
                    fontFamily = palette.fontFamily,
                    fontSize = 12.sp
                )
                Text(
                    text = "v$currentVersion (Build $currentVersionCode)",
                    color = palette.textPrimary,
                    fontFamily = palette.fontFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = lastCheckedLabel,
                color = palette.textSecondary,
                fontFamily = palette.fontFamily,
                fontSize = 11.sp
            )

            Spacer(modifier = Modifier.height(12.dp))

            when (updateState) {
                is UpdateUiState.Idle -> {
                    Button(
                        onClick = onCheckUpdates,
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan),
                        shape = RoundedCornerShape(palette.cardCorner),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                    ) {
                        Text(
                            text = "Check for Updates",
                            color = palette.onAccentCyan,
                            fontFamily = palette.fontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }

                is UpdateUiState.Checking -> {
                    Text(
                        text = "Checking GitHub distribution channel...",
                        color = palette.accentCyan,
                        fontFamily = palette.fontFamily,
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = palette.accentCyan,
                        trackColor = palette.surfaceAlt
                    )
                }

                is UpdateUiState.UpToDate -> {
                    Text(
                        text = "Status: Up to date (v${updateState.currentVersion})",
                        color = palette.accentGreen,
                        fontFamily = palette.fontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onCheckUpdates,
                        shape = RoundedCornerShape(palette.cardCorner),
                        border = BorderStroke(1.dp, palette.borderSubtle),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp)
                    ) {
                        Text(
                            text = "Check Again",
                            color = palette.textPrimary,
                            fontFamily = palette.fontFamily,
                            fontSize = 12.sp
                        )
                    }
                }

                is UpdateUiState.Available -> {
                    val meta = updateState.metadata
                    Text(
                        text = "Update Available: v${meta.versionName} (Build ${meta.versionCode})",
                        color = palette.accentGreen,
                        fontFamily = palette.fontFamily,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Package Size: ${UpdateChecker.formatMb(meta.apkSizeBytes)}",
                        color = palette.textSecondary,
                        fontFamily = palette.fontFamily,
                        fontSize = 11.sp
                    )
                    if (meta.releaseNotes.isNotBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Release Notes",
                            color = palette.textSecondary,
                            fontFamily = palette.fontFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = meta.releaseNotes,
                            color = palette.textPrimary,
                            fontFamily = palette.fontFamily,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(palette.surfaceAlt, RoundedCornerShape(6.dp))
                                .padding(8.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { onStartDownload(meta) },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentGreen),
                        shape = RoundedCornerShape(palette.cardCorner),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                    ) {
                        Text(
                            text = "Download Update (${UpdateChecker.formatMb(meta.apkSizeBytes)})",
                            color = palette.onAccentGreen,
                            fontFamily = palette.fontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                is UpdateUiState.Downloading -> {
                    val meta = updateState.metadata
                    Text(
                        text = "Downloading v${meta.versionName}...",
                        color = palette.accentCyan,
                        fontFamily = palette.fontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${UpdateChecker.formatMb(updateState.downloadedBytes)} / ${UpdateChecker.formatMb(updateState.totalBytes)} (${updateState.progressPercent}%)",
                        color = palette.textSecondary,
                        fontFamily = palette.fontFamily,
                        fontSize = 11.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { (updateState.progressPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = palette.accentCyan,
                        trackColor = palette.surfaceAlt
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onCancelDownload,
                        shape = RoundedCornerShape(palette.cardCorner),
                        border = BorderStroke(1.dp, palette.accentRed),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp)
                    ) {
                        Text(
                            text = "Cancel Download",
                            color = palette.accentRed,
                            fontFamily = palette.fontFamily,
                            fontSize = 12.sp
                        )
                    }
                }

                is UpdateUiState.Verifying -> {
                    Text(
                        text = updateState.stage,
                        color = palette.accentCyan,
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
                        text = "Verified v${updateState.metadata.versionName} is ready to install.",
                        color = palette.accentGreen,
                        fontFamily = palette.fontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = onInstall,
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentGreen),
                        shape = RoundedCornerShape(palette.cardCorner),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                    ) {
                        Text(
                            text = "Install Update",
                            color = palette.onAccentGreen,
                            fontFamily = palette.fontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }

                is UpdateUiState.DeferredByOperation -> {
                    Text(
                        text = "Installation paused: ${updateState.reason}",
                        color = palette.accentOrange,
                        fontFamily = palette.fontFamily,
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = onRetryInstallCheck,
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan),
                        shape = RoundedCornerShape(palette.cardCorner),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                    ) {
                        Text(
                            text = "Recheck Operation Status",
                            color = palette.onAccentCyan,
                            fontFamily = palette.fontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }

                is UpdateUiState.PermissionRequired -> {
                    Text(
                        text = "Allow 'Install unknown apps' permission to launch the Android installer.",
                        color = palette.accentOrange,
                        fontFamily = palette.fontFamily,
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onOpenUnknownSources,
                            colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan),
                            shape = RoundedCornerShape(palette.cardCorner),
                            modifier = Modifier.weight(1f).heightIn(min = 42.dp)
                        ) {
                            Text(
                                text = "Grant Permission",
                                color = palette.onAccentCyan,
                                fontFamily = palette.fontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = onInstall,
                            shape = RoundedCornerShape(palette.cardCorner),
                            border = BorderStroke(1.dp, palette.accentGreen),
                            modifier = Modifier.weight(1f).heightIn(min = 42.dp)
                        ) {
                            Text(
                                text = "Install",
                                color = palette.accentGreen,
                                fontFamily = palette.fontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                is UpdateUiState.InstallerLaunched -> {
                    Text(
                        text = "System installer opened for v${updateState.metadata.versionName}. Confirm installation in the system prompt.",
                        color = palette.textPrimary,
                        fontFamily = palette.fontFamily,
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onInstall,
                            shape = RoundedCornerShape(palette.cardCorner),
                            border = BorderStroke(1.dp, palette.accentCyan),
                            modifier = Modifier.weight(1f).heightIn(min = 40.dp)
                        ) {
                            Text(
                                text = "Open Installer",
                                color = palette.accentCyan,
                                fontFamily = palette.fontFamily,
                                fontSize = 12.sp
                            )
                        }
                        OutlinedButton(
                            onClick = onCheckUpdates,
                            shape = RoundedCornerShape(palette.cardCorner),
                            border = BorderStroke(1.dp, palette.borderSubtle),
                            modifier = Modifier.weight(1f).heightIn(min = 40.dp)
                        ) {
                            Text(
                                text = "Check Again",
                                color = palette.textPrimary,
                                fontFamily = palette.fontFamily,
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                is UpdateUiState.Error -> {
                    Text(
                        text = updateState.message,
                        color = palette.accentRed,
                        fontFamily = palette.fontFamily,
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = {
                            val meta = updateState.metadata
                            if (updateState.canRetryDownload && meta != null) {
                                onStartDownload(meta)
                            } else {
                                onCheckUpdates()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan),
                        shape = RoundedCornerShape(palette.cardCorner),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                    ) {
                        Text(
                            text = if (updateState.canRetryDownload && updateState.metadata != null) {
                                "Retry Download"
                            } else {
                                "Check Again"
                            },
                            color = palette.onAccentCyan,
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
