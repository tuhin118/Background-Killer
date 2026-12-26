package com.example.backgroundkiller

import android.content.Context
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

@Composable
fun FpsBoostScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = LocalAppPalette.current

    var privilegeStatus by remember { mutableStateOf(PrivilegeStatus.UNAVAILABLE) }

    suspend fun refreshPrivilege() {
        val prefs = context.getSharedPreferences("FpsPrefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("fps_boost", false)) {
            prefs.edit().putBoolean("fps_boost", false).apply()
        }
        privilegeStatus = ShellExecutor.getPrivilegeStatus(context, forceRefreshRoot = true)
    }

    LaunchedEffect(Unit) {
        refreshPrivilege()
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
            modifier = Modifier.fillMaxWidth(),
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
            Text(
                text = "FPS BOOST",
                color = palette.accentGreen,
                fontFamily = palette.fontFamily,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        val statusLabel = when (privilegeStatus) {
            PrivilegeStatus.ROOT_ACTIVE -> "ACTIVE PRIVILEGE: ROOT (READY)"
            PrivilegeStatus.SHIZUKU_CONNECTED -> "ACTIVE PRIVILEGE: SHIZUKU (READY)"
            PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED -> "SHIZUKU PERMISSION REQUIRED"
            PrivilegeStatus.UNAVAILABLE -> "NO ROOT OR SHIZUKU DETECTED"
        }
        val statusColor = when (privilegeStatus) {
            PrivilegeStatus.ROOT_ACTIVE, PrivilegeStatus.SHIZUKU_CONNECTED -> palette.accentGreen
            PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED -> palette.accentCyan
            PrivilegeStatus.UNAVAILABLE -> palette.accentRed
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.surface, RoundedCornerShape(palette.cardCorner))
                .border(1.dp, statusColor.copy(alpha = 0.5f), RoundedCornerShape(palette.cardCorner))
                .padding(16.dp)
        ) {
            Text(
                text = statusLabel,
                color = statusColor,
                fontFamily = palette.fontFamily,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Legacy 'thermal_throttling_enabled' placebo command has been disabled in Phase 1 to prevent false status reporting.",
                color = palette.accentRed,
                fontFamily = palette.fontFamily,
                fontSize = 11.sp
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Verified OEM Software Freeze (Global Mode) and Per-Game Mode (cmd game) will arrive in upcoming Phase 2A steps.",
                color = palette.textSecondary,
                fontFamily = palette.fontFamily,
                fontSize = 11.sp
            )
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = {
                    scope.launch {
                        refreshPrivilege()
                        if (privilegeStatus == PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED) {
                            try {
                                if (ShellExecutor.isShizukuBinderAlive()) {
                                    Shizuku.requestPermission(1)
                                }
                            } catch (_: Throwable) {
                            }
                        } else {
                            LogManager.addLog("> Privilege check: $statusLabel")
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan),
                shape = RoundedCornerShape(palette.cardCorner),
                modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
            ) {
                Text(
                    text = if (privilegeStatus == PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED) {
                        "GRANT SHIZUKU PERMISSION"
                    } else {
                        "RE-CHECK ROOT / SHIZUKU"
                    },
                    color = palette.onAccentCyan,
                    fontFamily = palette.fontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
        LiveTerminalBox()
        Spacer(modifier = Modifier.height(12.dp))
    }
}
