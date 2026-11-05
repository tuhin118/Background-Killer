package com.example.backgroundkiller

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppDisableScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    
    val bgColor = Color(0xFF0A0A0A)
    val cardBgColor = Color(0xFF151515)
    val textColor = Color(0xFFAAAAAA)
    val neonRed = Color(0xFFFF3131)
    val neonGreen = Color(0xFF39FF14)

    val sharedPref = context.getSharedPreferences("DisablePrefs", Context.MODE_PRIVATE)
    val statePref = context.getSharedPreferences("AppStates", Context.MODE_PRIVATE)
    
    val savedBlacklist: Set<String> = sharedPref.getStringSet("disable_blacklist", HashSet()) ?: HashSet()
    var disabledApps by remember { mutableStateOf<Set<String>>(statePref.getStringSet("disabled_apps", HashSet()) ?: emptySet()) }

    var appList by remember { mutableStateOf<List<ApplicationInfo>>(emptyList()) }
    var blacklist by remember { mutableStateOf(savedBlacklist) }
    var searchQuery by remember { mutableStateOf("") }
    
    var isProcessing by remember { mutableStateOf(false) }
    var isRestoring by remember { mutableStateOf(false) }
    var currentAppName by remember { mutableStateOf("") }
    var currentAppIcon by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var showSuccess by remember { mutableStateOf(false) }

    val protectedApps = setOf(
        context.packageName,
        "moe.shizuku.privileged.api",
        "com.android.systemui",
        "com.android.settings"
    )

    LaunchedEffect(Unit) {
        val pm = context.packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        appList = apps.filter { 
            pm.getLaunchIntentForPackage(it.packageName) != null && 
            (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 &&
            !protectedApps.contains(it.packageName)
        }.sortedBy { pm.getApplicationLabel(it).toString() }
    }

    val filteredApps = appList.filter {
        val name = context.packageManager.getApplicationLabel(it).toString().lowercase()
        name.contains(searchQuery.lowercase())
    }

    if (isProcessing || isRestoring) {
        // অ্যানিমেশন এবং টার্মিনাল স্ক্রিন
        Column(modifier = Modifier.fillMaxSize().background(bgColor)) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (!showSuccess) {
                        Text(
                            text = if (isRestoring) "RESTORING APPS..." else "DISABLING APPS...", 
                            color = if (isRestoring) neonGreen else neonRed, 
                            fontFamily = FontFamily.Monospace, 
                            fontSize = 20.sp, 
                            modifier = Modifier.padding(bottom = 30.dp)
                        )
                        
                        currentAppIcon?.let { bitmap ->
                            val scale by animateFloatAsState(
                                targetValue = if (isRestoring) 1.0f else 0.1f,
                                animationSpec = tween(durationMillis = 500),
                                label = "disable_scale"
                            )
                            val alpha by animateFloatAsState(
                                targetValue = if (isRestoring) 1.0f else 0.0f,
                                animationSpec = tween(durationMillis = 500),
                                label = "disable_alpha"
                            )
                            
                            Box(contentAlignment = Alignment.Center) {
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = null,
                                    modifier = Modifier.size(120.dp).scale(scale).alpha(alpha) 
                                )
                                if (!isRestoring) {
                                    Text("⚙️", fontSize = 100.sp, modifier = Modifier.alpha(0.3f))
                                }
                            }
                            Spacer(modifier = Modifier.height(20.dp))
                            Text(currentAppName, color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 16.sp)
                        }
                    } else {
                        Text(
                            text = if (isRestoring) "✅ APPS RESTORED" else "✅ APPS DISABLED", 
                            color = Color.Green, fontFamily = FontFamily.Monospace, fontSize = 22.sp
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        Button(onClick = { isProcessing = false; isRestoring = false; showSuccess = false }) {
                            Text("BACK TO LIST")
                        }
                    }
                }
            }
            // নিচে টার্মিনাল
            LiveTerminalBox(modifier = Modifier.padding(16.dp))
        }
    } else {
        // অ্যাপ সিলেকশন লিস্ট (এখানে টার্মিনাল নেই)
        Column(modifier = Modifier.fillMaxSize().background(bgColor).padding(horizontal = 16.dp)) {
            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("< BACK", color = Color(0xFF00FFFF), fontFamily = FontFamily.Monospace, fontSize = 14.sp, modifier = Modifier.clickable { onBack() })
                Text("DISABLE APPS", color = neonRed, fontFamily = FontFamily.Monospace, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }

            Text("Select apps to DISABLE", color = textColor, fontFamily = FontFamily.Monospace, fontSize = 11.sp, modifier = Modifier.padding(bottom = 10.dp))

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Search apps...", color = textColor, fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = neonRed, unfocusedBorderColor = Color.DarkGray, focusedTextColor = Color.White, unfocusedTextColor = Color.White),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
            )

            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filteredApps) { app ->
                    val isChecked = blacklist.contains(app.packageName)
                    val appName = context.packageManager.getApplicationLabel(app).toString()
                    val icon = context.packageManager.getApplicationIcon(app).toBitmap().asImageBitmap()

                    Row(
                        modifier = Modifier.fillMaxWidth().background(cardBgColor, RoundedCornerShape(8.dp))
                            .border(1.dp, if (isChecked) neonRed else Color.DarkGray, RoundedCornerShape(8.dp))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Image(bitmap = icon, contentDescription = null, modifier = Modifier.size(32.dp))
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(text = appName, color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                        }
                        Switch(
                            checked = isChecked,
                            onCheckedChange = { checked ->
                                val newList = if (checked) blacklist + app.packageName else blacklist - app.packageName
                                blacklist = newList
                                sharedPref.edit().putStringSet("disable_blacklist", newList).apply()
                            },
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = neonRed)
                        )
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = {
                        isProcessing = true
                        showSuccess = false
                        scope.launch {
                            val newlyDisabled = HashSet<String>()
                            disableSelectedApps(context, blacklist, protectedApps) { appInfo ->
                                newlyDisabled.add(appInfo.packageName)
                                withContext(Dispatchers.Main) {
                                    currentAppName = context.packageManager.getApplicationLabel(appInfo).toString()
                                    currentAppIcon = context.packageManager.getApplicationIcon(appInfo).toBitmap()
                                }
                                delay(500)
                            }
                            statePref.edit().putStringSet("disabled_apps", newlyDisabled).apply()
                            disabledApps = newlyDisabled
                            withContext(Dispatchers.Main) { showSuccess = true }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = neonRed),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f).height(45.dp)
                ) {
                    Text("DISABLE", color = Color.White, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = {
                        if (disabledApps.isEmpty()) {
                            LogManager.addLog("> No disabled apps to restore.")
                            return@Button
                        }
                        isRestoring = true
                        showSuccess = false
                        scope.launch {
                            enableAllApps(context, disabledApps) { appInfo ->
                                withContext(Dispatchers.Main) {
                                    currentAppName = context.packageManager.getApplicationLabel(appInfo).toString()
                                    currentAppIcon = context.packageManager.getApplicationIcon(appInfo).toBitmap()
                                }
                                delay(200) 
                            }
                            statePref.edit().remove("disabled_apps").apply()
                            disabledApps = emptySet() 
                            withContext(Dispatchers.Main) { showSuccess = true }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = neonGreen),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f).height(45.dp)
                ) {
                    Text("RESTORE", color = Color.Black, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

suspend fun disableSelectedApps(context: Context, blacklist: Set<String>, protectedApps: Set<String>, onProgress: suspend (ApplicationInfo) -> Unit) {
    val pm = context.packageManager
    val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
    
    for (app in apps) {
        if (blacklist.contains(app.packageName) && !protectedApps.contains(app.packageName)) {
            withContext(Dispatchers.IO) {
                try {
                    val cmd = "pm disable-user --user 0 ${app.packageName}"
                    val process = if (isRootAvailable()) {
                        Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
                    } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                        val method = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
                        method.isAccessible = true
                        method.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
                    } else null
                    process?.waitFor()
                    LogManager.addLog("> Disabled: ${app.packageName}")
                } catch (e: Exception) { e.printStackTrace() }
            }
            onProgress(app)
        }
    }
}

suspend fun enableAllApps(context: Context, appsToRestore: Set<String>, onProgress: suspend (ApplicationInfo) -> Unit) {
    val pm = context.packageManager
    
    for (pkg in appsToRestore) {
        withContext(Dispatchers.IO) {
            try {
                val cmd = "pm enable $pkg"
                val process = if (isRootAvailable()) {
                    Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
                } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    val method = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
                    method.isAccessible = true
                    method.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
                } else null
                process?.waitFor()
                LogManager.addLog("> Restored: $pkg")
            } catch (e: Exception) { e.printStackTrace() }
        }
        
        try {
            val appInfo = pm.getApplicationInfo(pkg, 0)
            onProgress(appInfo)
        } catch (e: Exception) {}
    }
}