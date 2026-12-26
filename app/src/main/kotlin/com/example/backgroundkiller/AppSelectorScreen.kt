package com.example.backgroundkiller

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSelectorScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val bgColor = Color(0xFF0A0A0A)
    val cardBgColor = Color(0xFF151515)
    val textColor = Color(0xFFAAAAAA)
    val neonGreen = Color(0xFF39FF14)
    val neonRed = Color(0xFFFF3131)
    val neonCyan = Color(0xFF00FFFF)

    val sharedPref = remember { context.getSharedPreferences("WhitelistPrefs", Context.MODE_PRIVATE) }
    val statePref = remember { context.getSharedPreferences("ServiceState", Context.MODE_PRIVATE) }

    var appList by remember { mutableStateOf<List<ApplicationInfo>>(emptyList()) }
    var whitelist by remember {
        mutableStateOf(HashSet(sharedPref.getStringSet("whitelist", emptySet()) ?: emptySet()))
    }
    var searchQuery by remember { mutableStateOf("") }
    var statusError by remember { mutableStateOf<String?>(null) }
    var isKillerRunning by remember { mutableStateOf(statePref.getBoolean("killer_running", false)) }

    DisposableEffect(statePref) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == "killer_running") {
                isKillerRunning = prefs.getBoolean("killer_running", false)
            }
        }
        statePref.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            statePref.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    LaunchedEffect(Unit) {
        isKillerRunning = statePref.getBoolean("killer_running", false)
        appList = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val protected = ProtectedPackages.getProtectedPackages(context)
            val apps = try {
                pm.getInstalledApplications(0)
            } catch (_: Throwable) {
                emptyList()
            }
            apps.filter { app ->
                (app.flags and ApplicationInfo.FLAG_SYSTEM) == 0 &&
                    !protected.contains(app.packageName) &&
                    pm.getLaunchIntentForPackage(app.packageName) != null
            }.sortedBy {
                try {
                    pm.getApplicationLabel(it).toString().lowercase()
                } catch (_: Throwable) {
                    it.packageName
                }
            }
        }
    }

    val filteredApps = remember(appList, searchQuery) {
        val pm = context.packageManager
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            appList
        } else {
            appList.filter { app ->
                val name = try {
                    pm.getApplicationLabel(app).toString().lowercase()
                } catch (_: Throwable) {
                    app.packageName.lowercase()
                }
                name.contains(q) || app.packageName.lowercase().contains(q)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "< BACK",
                color = neonCyan,
                fontFamily = FontFamily.Monospace,
                fontSize = 14.sp,
                modifier = Modifier.clickable { onBack() }
            )
            Text(
                text = "RAM CLEANER [${if (isKillerRunning) "ACTIVE" else "OFF"}]",
                color = if (isKillerRunning) neonGreen else neonRed,
                fontFamily = FontFamily.Monospace,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Text(
            text = "Selected apps will NOT be killed. Shizuku, Launcher & Keyboard are auto-protected.",
            color = textColor,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        statusError?.let { err ->
            Text(
                text = err,
                color = neonRed,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = {
                Text(
                    text = "Search apps...",
                    color = textColor,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp
                )
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = neonGreen,
                unfocusedBorderColor = Color.DarkGray,
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White
            ),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(items = filteredApps, key = { it.packageName }) { app ->
                val isChecked = whitelist.contains(app.packageName)
                val appName = remember(app.packageName) {
                    try {
                        context.packageManager.getApplicationLabel(app).toString()
                    } catch (_: Throwable) {
                        app.packageName
                    }
                }
                val icon = remember(app.packageName) {
                    try {
                        context.packageManager.getApplicationIcon(app).toBitmap(96, 96).asImageBitmap()
                    } catch (_: Throwable) {
                        null
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cardBgColor, RoundedCornerShape(8.dp))
                        .border(
                            1.dp,
                            if (isChecked) neonGreen else Color.DarkGray,
                            RoundedCornerShape(8.dp)
                        )
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (icon != null) {
                            Image(
                                bitmap = icon,
                                contentDescription = null,
                                modifier = Modifier.size(32.dp)
                            )
                        } else {
                            Box(modifier = Modifier.size(32.dp))
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = appName,
                                color = Color.White,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp
                            )
                            Text(
                                text = app.packageName,
                                color = textColor,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp
                            )
                        }
                    }

                    Switch(
                        checked = isChecked,
                        onCheckedChange = { checked ->
                            val newWhitelist = if (checked) {
                                HashSet(whitelist).apply { add(app.packageName) }
                            } else {
                                HashSet(whitelist).apply { remove(app.packageName) }
                            }
                            whitelist = newWhitelist
                            sharedPref.edit().putStringSet("whitelist", newWhitelist).apply()
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.Black,
                            checkedTrackColor = neonGreen,
                            uncheckedThumbColor = textColor,
                            uncheckedTrackColor = Color.DarkGray
                        )
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = {
                    statusError = null
                    scope.launch {
                        val priv = ShellExecutor.getPrivilegeStatus(context, forceRefreshRoot = true)
                        when (priv) {
                            PrivilegeStatus.ROOT_ACTIVE, PrivilegeStatus.SHIZUKU_CONNECTED -> {
                                val intent = Intent(context, KillerService::class.java)
                                try {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                        context.startForegroundService(intent)
                                    } else {
                                        context.startService(intent)
                                    }
                                    isKillerRunning = true
                                    LogManager.addLog("> RAM Cleaner Started.")
                                } catch (e: Throwable) {
                                    statusError = "Failed to start service: ${e.message}"
                                }
                            }
                            PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED -> {
                                try {
                                    if (ShellExecutor.isShizukuBinderAlive()) {
                                        Shizuku.requestPermission(1)
                                    }
                                } catch (_: Throwable) {
                                }
                                statusError = "Please grant Shizuku permission first."
                            }
                            PrivilegeStatus.UNAVAILABLE -> {
                                statusError = "Root or Shizuku is required to run RAM Cleaner."
                                Toast.makeText(context, statusError, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = neonGreen),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(45.dp)
            ) {
                Text(
                    text = "START",
                    color = Color.Black,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
            }

            Button(
                onClick = {
                    statusError = null
                    context.stopService(Intent(context, KillerService::class.java))
                    isKillerRunning = false
                    LogManager.addLog("> RAM Cleaner Stopped.")
                },
                colors = ButtonDefaults.buttonColors(containerColor = neonRed),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(45.dp)
            ) {
                Text(
                    text = "STOP",
                    color = Color.White,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
