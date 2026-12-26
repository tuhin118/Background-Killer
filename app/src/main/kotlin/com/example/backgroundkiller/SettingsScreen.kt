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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val palette = LocalAppPalette.current
    val settings by SettingsRepository.state.collectAsState()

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
                text = "< BACK",
                color = palette.accentCyan,
                fontFamily = palette.fontFamily,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable { onBack() }
                    .padding(vertical = 4.dp, horizontal = 2.dp)
            )
            Text(
                text = if (palette.isDeveloper) "[SETTINGS::CONTROL]" else "SETTINGS",
                color = palette.accentGreen,
                fontFamily = palette.fontFamily,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        }

        if (palette.isDeveloper) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surfaceAlt, RoundedCornerShape(6.dp))
                    .border(1.dp, palette.accentCyan.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "SYS::UI_ENGINE",
                    color = palette.accentCyan,
                    fontFamily = palette.fontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "ACTIVE | ${settings.themeMode.name}",
                    color = palette.accentGreen,
                    fontFamily = palette.fontFamily,
                    fontSize = 11.sp
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
        }

        Text(
            text = "THEME MODE",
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
                                    androidx.compose.ui.graphics.Color(0xFF060913),
                                    androidx.compose.ui.graphics.Color(0xFF39FF14),
                                    androidx.compose.ui.graphics.Color(0xFF00FFFF),
                                    androidx.compose.ui.graphics.Color(0xFFBF00FF)
                                )
                                AppThemeMode.DARK -> listOf(
                                    androidx.compose.ui.graphics.Color(0xFF121212),
                                    androidx.compose.ui.graphics.Color(0xFF4ADE80),
                                    androidx.compose.ui.graphics.Color(0xFF38BDF8)
                                )
                                AppThemeMode.LIGHT -> listOf(
                                    androidx.compose.ui.graphics.Color(0xFFF4F6F9),
                                    androidx.compose.ui.graphics.Color(0xFF15803D),
                                    androidx.compose.ui.graphics.Color(0xFF0369A1)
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
            text = "FONT SIZE CONTROL",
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

        Spacer(modifier = Modifier.height(16.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.surfaceAlt, RoundedCornerShape(palette.cardCorner))
                .border(1.dp, palette.borderSubtle, RoundedCornerShape(palette.cardCorner))
                .padding(14.dp)
        ) {
            Text(
                text = "PREVIEW CARD",
                color = palette.accentPurple,
                fontFamily = palette.fontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Theme and font scale are persisted automatically across app restarts.",
                color = palette.textPrimary,
                fontFamily = palette.fontFamily,
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Additional controls (Terminal Toggle & Update Check) will be added in upcoming Phase 2A steps.",
                color = palette.textSecondary,
                fontFamily = palette.fontFamily,
                fontSize = 11.sp
            )
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}
