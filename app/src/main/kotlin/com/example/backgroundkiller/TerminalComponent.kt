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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun LiveTerminalBox(modifier: Modifier = Modifier) {
    val palette = LocalAppPalette.current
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
            text = if (palette.isDeveloper) "LIVE TERMINAL [READ-ONLY]:" else "LIVE TERMINAL:",
            color = palette.textSecondary,
            fontFamily = palette.fontFamily,
            fontSize = 11.sp
        )
        Spacer(modifier = Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(250.dp)
                .background(palette.surfaceAlt, RoundedCornerShape(palette.cardCorner))
                .border(1.dp, palette.borderSubtle, RoundedCornerShape(palette.cardCorner))
                .padding(10.dp)
        ) {
            LazyColumn(state = listState) {
                items(items = logs, key = { it.id }) { entry ->
                    val entryColor = when {
                        !entry.success -> palette.accentRed
                        entry.type == CommandType.ROOT || entry.type == CommandType.SHIZUKU -> palette.accentGreen
                        else -> palette.accentCyan
                    }
                    Text(
                        text = entry.displayLine,
                        color = entryColor,
                        fontFamily = palette.fontFamily,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                }
            }
        }
    }
}
