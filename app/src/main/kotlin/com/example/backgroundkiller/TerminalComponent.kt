package com.example.backgroundkiller

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SharedCommandTerminal(
    modifier: Modifier = Modifier,
    defaultExpanded: Boolean = true
) {
    val settings by SettingsRepository.state.collectAsState()
    if (!settings.terminalEnabled) {
        return
    }

    val palette = LocalAppPalette.current
    val logs by LogManager.entries.collectAsState()
    val config = LocalConfiguration.current
    val isSmallScreen = config.screenHeightDp < 680

    var isExpanded by remember(defaultExpanded, isSmallScreen) {
        mutableStateOf(if (isSmallScreen) false else defaultExpanded)
    }

    val listState = rememberLazyListState()
    val lastId = logs.lastOrNull()?.id

    LaunchedEffect(lastId, isExpanded) {
        if (isExpanded && logs.isNotEmpty()) {
            listState.animateScrollToItem(logs.size - 1)
        }
    }

    val colSerialW = 42.dp
    val colCmdW = 186.dp
    val colStatusW = 64.dp
    val colTypeW = 78.dp
    val colResultW = 220.dp
    val totalTableWidth = colSerialW + colCmdW + colStatusW + colTypeW + colResultW

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = palette.surfaceAlt),
        shape = RoundedCornerShape(palette.cardCorner),
        border = BorderStroke(1.dp, palette.borderSubtle)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surface)
                    .clickable { isExpanded = !isExpanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Command History (${logs.size})",
                    color = palette.textPrimary,
                    fontFamily = palette.fontFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (isExpanded) "Collapse" else "Expand",
                    color = palette.accentCyan,
                    fontFamily = palette.fontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            if (isExpanded) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(palette.borderSubtle)
                )

                val hScroll = rememberScrollState()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(hScroll)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Column(modifier = Modifier.width(totalTableWidth)) {
                        // Read-only 5-column header: # | Command | Status | Type | Result
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(palette.surface, RoundedCornerShape(4.dp))
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "#",
                                color = palette.textSecondary,
                                fontFamily = palette.fontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.width(colSerialW)
                            )
                            Text(
                                text = "Command",
                                color = palette.textSecondary,
                                fontFamily = palette.fontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.width(colCmdW)
                            )
                            Text(
                                text = "Status",
                                color = palette.textSecondary,
                                fontFamily = palette.fontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.width(colStatusW)
                            )
                            Text(
                                text = "Type",
                                color = palette.textSecondary,
                                fontFamily = palette.fontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.width(colTypeW)
                            )
                            Text(
                                text = "Result",
                                color = palette.textSecondary,
                                fontFamily = palette.fontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.width(colResultW)
                            )
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        if (logs.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(90.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    text = "No command records yet.",
                                    color = palette.textSecondary,
                                    fontFamily = palette.fontFamily,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(horizontal = 6.dp)
                                )
                            }
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(190.dp)
                            ) {
                                itemsIndexed(
                                    items = logs,
                                    key = { _, item -> item.id }
                                ) { index, entry ->
                                    val rowBg = if (index % 2 == 0) {
                                        Color.Transparent
                                    } else {
                                        palette.surface.copy(alpha = 0.4f)
                                    }
                                    val statusText = if (entry.success) "True" else "False"
                                    val statusColor = if (entry.success) palette.accentGreen else palette.accentRed
                                    val typeColor = when (entry.type) {
                                        CommandType.ROOT -> palette.accentGreen
                                        CommandType.SHIZUKU -> palette.accentCyan
                                        CommandType.APP_API -> palette.textSecondary
                                    }

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(rowBg)
                                            .padding(vertical = 5.dp, horizontal = 4.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Text(
                                            text = entry.id.toString(),
                                            color = palette.textSecondary,
                                            fontFamily = palette.fontFamily,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            modifier = Modifier.width(colSerialW).padding(end = 4.dp)
                                        )
                                        Text(
                                            text = entry.command,
                                            color = palette.textPrimary,
                                            fontFamily = palette.fontFamily,
                                            fontSize = 10.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.width(colCmdW).padding(end = 6.dp)
                                        )
                                        Text(
                                            text = statusText,
                                            color = statusColor,
                                            fontFamily = palette.fontFamily,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            modifier = Modifier.width(colStatusW).padding(end = 4.dp)
                                        )
                                        Text(
                                            text = entry.type.name,
                                            color = typeColor,
                                            fontFamily = palette.fontFamily,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            modifier = Modifier.width(colTypeW).padding(end = 4.dp)
                                        )
                                        Text(
                                            text = entry.result,
                                            color = if (entry.success) palette.textSecondary else palette.accentRed,
                                            fontFamily = palette.fontFamily,
                                            fontSize = 10.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.width(colResultW)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun LiveTerminalBox(modifier: Modifier = Modifier) {
    SharedCommandTerminal(modifier = modifier, defaultExpanded = true)
}
