package com.example.backgroundkiller

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun LiveTerminalBox(modifier: Modifier = Modifier) {
    val terminalBg = Color(0xFF111111)
    val neonGreen = Color(0xFF39FF14)
    val neonCyan = Color(0xFF00FFFF)
    val neonRed = Color(0xFFFF3131)
    val textColor = Color(0xFFAAAAAA)
    val listState = rememberLazyListState()

    LaunchedEffect(LogManager.logs.size) {
        if (LogManager.logs.isNotEmpty()) {
            listState.animateScrollToItem(LogManager.logs.size - 1)
        }
    }

    Column(modifier = modifier) {
        Text("LIVE TERMINAL:", color = textColor, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        Spacer(modifier = Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(250.dp) // 🟢 টার্মিনাল আরও বড় করা হলো
                .background(terminalBg, RoundedCornerShape(6.dp))
                .border(1.dp, Color.DarkGray, RoundedCornerShape(6.dp))
                .padding(10.dp)
        ) {
            LazyColumn(state = listState) {
                items(LogManager.logs) { log ->
                    Text(
                        text = log,
                        color = if (log.contains("Killed") || log.contains("Error")) neonRed 
                                else if (log.contains("Success") || log.contains("granted") || log.contains("Done")) neonGreen 
                                else neonCyan,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                }
            }
        }
    }
}