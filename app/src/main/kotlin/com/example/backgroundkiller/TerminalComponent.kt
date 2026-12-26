package com.example.backgroundkiller

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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

    val logs by LogManager.entries.collectAsState()
    val listState = rememberLazyListState()
    val lastId = logs.lastOrNull()?.id

    LaunchedEffect(lastId) {
        if (logs.isNotEmpty()) {
            listState.animateScrollToItem(logs.size - 1)
        }
    }

    Column(modifier = modifier) {
        Text(
            text = "LIVE TERMINAL:",
            color = textColor,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp
        )
        Spacer(modifier = Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(250.dp)
                .background(terminalBg, RoundedCornerShape(6.dp))
                .border(1.dp, Color.DarkGray, RoundedCornerShape(6.dp))
                .padding(10.dp)
        ) {
            LazyColumn(state = listState) {
                items(items = logs, key = { it.id }) { entry ->
                    val entryColor = when {
                        !entry.success -> neonRed
                        entry.type == CommandType.ROOT || entry.type == CommandType.SHIZUKU -> neonGreen
                        else -> neonCyan
                    }
                    Text(
                        text = entry.displayLine,
                        color = entryColor,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                }
            }
        }
    }
}
