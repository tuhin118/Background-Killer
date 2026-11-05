package com.example.backgroundkiller

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap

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

    val sharedPref = context.getSharedPreferences("WhitelistPrefs", Context.MODE_PRIVATE)
    val statePref = context.getSharedPreferences("ServiceState", Context.MODE_PRIVATE)
    
    val savedWhitelist: Set<String> = sharedPref.getStringSet("whitelist", HashSet()) ?: HashSet()

    var appList by remember { mutableStateOf<List<ApplicationInfo>>(emptyList()) }
    var whitelist by remember { mutableStateOf(savedWhitelist) }
    var searchQuery by remember { mutableStateOf("") }
    
    var isKillerRunning by remember { mutableStateOf(statePref.getBoolean("killer_running", false)) }

    LaunchedEffect(Unit) {
        isKillerRunning = statePref.getBoolean("killer_running", false)
        
        val pm = context.packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        appList = apps.filter { 
            pm.getLaunchIntentForPackage(it.packageName) != null && 
            it.packageName != context.packageName
        }.sortedBy { pm.getApplicationLabel(it).toString() }
    }

    val filteredApps = appList.filter {
        val name = context.packageManager.getApplicationLabel(it).toString().lowercase()
        val pkg = it.packageName.lowercase()
        name.contains(searchQuery.lowercase()) || pkg.contains(searchQuery.lowercase())
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
            .padding(horizontal = 16.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("< BACK", color = Color(0xFF00FFFF), fontFamily = FontFamily.Monospace, fontSize = 14.sp, modifier = Modifier.clickable { onBack() })
            Text("RAM CLEANER", color = neonGreen, fontFamily = FontFamily.Monospace, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }

        Text(
            text = "Selected apps will NOT be killed by RAM Cleaner.",
            color = textColor,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            modifier = Modifier.padding(bottom = 10.dp)
        )

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text("Search apps...", color = textColor, fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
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
            items(filteredApps) { app ->
                val isChecked = whitelist.contains(app.packageName)
                val appName = context.packageManager.getApplicationLabel(app).toString()
                val icon = context.packageManager.getApplicationIcon(app).toBitmap().asImageBitmap()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cardBgColor, RoundedCornerShape(8.dp))
                        .border(1.dp, if (isChecked) neonGreen else Color.DarkGray, RoundedCornerShape(8.dp))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Image(bitmap = icon, contentDescription = null, modifier = Modifier.size(32.dp))
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(text = appName, color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                            Text(text = app.packageName, color = textColor, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                        }
                    }

                    Switch(
                        checked = isChecked,
                        onCheckedChange = { checked ->
                            val newWhitelist = if (checked) whitelist + app.packageName else whitelist - app.packageName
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

        Row(modifier = Modifier.fillMaxWidth().padding(bottom = 15.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = {
                    val intent = Intent(context, KillerService::class.java)
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        context.startForegroundService(intent)
                    } else {
                        context.startService(intent)
                    }
                    isKillerRunning = true
                    LogManager.addLog("> RAM Cleaner Started.")
                },
                colors = ButtonDefaults.buttonColors(containerColor = neonGreen),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(45.dp)
            ) {
                Text("START", color = Color.Black, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
            }

            Button(
                onClick = {
                    val intent = Intent(context, KillerService::class.java).apply { action = "STOP" }
                    context.startService(intent)
                    isKillerRunning = false
                    LogManager.addLog("> RAM Cleaner Stopped.")
                },
                colors = ButtonDefaults.buttonColors(containerColor = neonRed),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(45.dp)
            ) {
                Text("STOP", color = Color.White, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
            }
        }
    }
}