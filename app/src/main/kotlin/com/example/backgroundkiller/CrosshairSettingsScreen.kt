package com.example.backgroundkiller

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color as AndroidColor
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private class CrosshairPathCache(
    var shape: Int = -1,
    var radius: Float = -1f,
    var cx: Float = -1f,
    var cy: Float = -1f
)

@Composable
fun CrosshairSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val palette = LocalAppPalette.current

    val sharedPref = remember { context.getSharedPreferences("CrosshairPrefs", Context.MODE_PRIVATE) }
    val serviceStatePref = remember { context.getSharedPreferences("ServiceState", Context.MODE_PRIVATE) }

    var posXPercent by remember { mutableStateOf(sharedPref.getFloat("pos_x_pct", 0.5f).coerceIn(0f, 1f)) }
    var posYPercent by remember { mutableStateOf(sharedPref.getFloat("pos_y_pct", 0.5f).coerceIn(0f, 1f)) }
    var outerColor by remember { mutableStateOf(sharedPref.getInt("outer_color", AndroidColor.WHITE)) }
    var selectedShape by remember { mutableStateOf(sharedPref.getInt("shape", 0)) }
    var crosshairSize by remember { mutableStateOf(sharedPref.getFloat("crosshair_size", 1.0f).coerceIn(0.5f, 2.0f)) }
    var crosshairOpacity by remember { mutableStateOf(sharedPref.getFloat("crosshair_opacity", 1.0f).coerceIn(0.2f, 1.0f)) }
    var isAimRunning by remember { mutableStateOf(serviceStatePref.getBoolean("crosshair_running", false)) }

    DisposableEffect(serviceStatePref) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == "crosshair_running") {
                isAimRunning = prefs.getBoolean("crosshair_running", false)
            }
        }
        serviceStatePref.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            serviceStatePref.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val previewSizeDp = 80.dp
    val previewHalfPx = with(LocalDensity.current) { previewSizeDp.toPx() / 2f }

    // Reusable Path + geometry key cache prevents per-frame Path allocations during drag gestures
    val cachedPath = remember { Path() }
    val pathCache = remember { CrosshairPathCache() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .systemBarsPadding()
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "< Back",
                color = palette.accentCyan,
                fontFamily = palette.fontFamily,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable { onBack() }
            )
            Text(
                text = "Aim Customizer [${if (isAimRunning) "On" else "Off"}]",
                color = if (isAimRunning) palette.accentGreen else palette.accentCyan,
                fontFamily = palette.fontFamily,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Text(
            text = "Warning: Global aim overlay may affect performance on low-end devices.",
            color = palette.accentRed,
            fontFamily = palette.fontFamily,
            fontSize = 10.sp,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        Text(
            text = "Size: ${(crosshairSize * 100).toInt()}%",
            color = palette.textPrimary,
            fontFamily = palette.fontFamily,
            fontSize = 12.sp
        )
        Slider(value = crosshairSize, onValueChange = { crosshairSize = it }, valueRange = 0.5f..2.0f)

        Text(
            text = "Opacity: ${(crosshairOpacity * 100).toInt()}%",
            color = palette.textPrimary,
            fontFamily = palette.fontFamily,
            fontSize = 12.sp
        )
        Slider(value = crosshairOpacity, onValueChange = { crosshairOpacity = it }, valueRange = 0.2f..1.0f)

        Text(
            text = "Color:",
            color = palette.textPrimary,
            fontFamily = palette.fontFamily,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp, bottom = 5.dp)
        )
        Row(
            modifier = Modifier.padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val colors = listOf(
                AndroidColor.GREEN,
                AndroidColor.RED,
                AndroidColor.CYAN,
                AndroidColor.WHITE,
                AndroidColor.BLACK
            )
            colors.forEach { colorInt ->
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(Color(colorInt), RoundedCornerShape(50))
                        .border(
                            2.dp,
                            if (outerColor == colorInt) palette.accentCyan else palette.borderSubtle,
                            RoundedCornerShape(50)
                        )
                        .clickable { outerColor = colorInt }
                )
            }
        }

        Text(
            text = "Shape:",
            color = palette.textPrimary,
            fontFamily = palette.fontFamily,
            fontSize = 12.sp,
            modifier = Modifier.padding(bottom = 5.dp)
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val shapes = listOf("+", "O", "△", "□", "•")
            shapes.forEachIndexed { index, shapeLabel ->
                val selected = selectedShape == index
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp)
                        .background(
                            if (selected) palette.accentGreen else palette.surface,
                            RoundedCornerShape(6.dp)
                        )
                        .border(
                            1.dp,
                            if (selected) palette.accentGreen else palette.borderSubtle,
                            RoundedCornerShape(6.dp)
                        )
                        .clickable { selectedShape = index },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = shapeLabel,
                        color = if (selected) palette.onAccentGreen else palette.textPrimary,
                        fontSize = 17.sp,
                        fontFamily = palette.fontFamily
                    )
                }
            }
        }

        // Keep dark preview surface even in Light Mode so white crosshairs remain clearly visible
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color(0xFF1E1E1E), RoundedCornerShape(palette.cardCorner))
                .border(1.dp, palette.borderSubtle, RoundedCornerShape(palette.cardCorner))
                .onSizeChanged { boxSize = it }
        ) {
            if (boxSize.width > 0 && boxSize.height > 0) {
                val currentX = (boxSize.width * posXPercent) - previewHalfPx
                val currentY = (boxSize.height * posYPercent) - previewHalfPx

                Box(
                    modifier = Modifier
                        .offset { IntOffset(currentX.roundToInt(), currentY.roundToInt()) }
                        .size(previewSizeDp)
                        .pointerInput(boxSize) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                val newX = posXPercent + (dragAmount.x / boxSize.width)
                                val newY = posYPercent + (dragAmount.y / boxSize.height)
                                posXPercent = newX.coerceIn(0f, 1f)
                                posYPercent = newY.coerceIn(0f, 1f)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val outlineColor = Color(outerColor).copy(alpha = crosshairOpacity)
                        val shadowColor = Color.Black.copy(alpha = crosshairOpacity * 0.6f)

                        val stroke = 2.dp.toPx() * crosshairSize
                        val shadowStroke = stroke + 2.dp.toPx()
                        val r = 8.dp.toPx() * crosshairSize
                        val gap = 2.dp.toPx() * crosshairSize
                        val len = 6.dp.toPx() * crosshairSize

                        when (selectedShape) {
                            0 -> {
                                drawLine(shadowColor, Offset(center.x, center.y - gap - len), Offset(center.x, center.y - gap), strokeWidth = shadowStroke, cap = StrokeCap.Round)
                                drawLine(shadowColor, Offset(center.x, center.y + gap), Offset(center.x, center.y + gap + len), strokeWidth = shadowStroke, cap = StrokeCap.Round)
                                drawLine(shadowColor, Offset(center.x - gap - len, center.y), Offset(center.x - gap, center.y), strokeWidth = shadowStroke, cap = StrokeCap.Round)
                                drawLine(shadowColor, Offset(center.x + gap, center.y), Offset(center.x + gap + len, center.y), strokeWidth = shadowStroke, cap = StrokeCap.Round)

                                drawLine(outlineColor, Offset(center.x, center.y - gap - len), Offset(center.x, center.y - gap), strokeWidth = stroke, cap = StrokeCap.Round)
                                drawLine(outlineColor, Offset(center.x, center.y + gap), Offset(center.x, center.y + gap + len), strokeWidth = stroke, cap = StrokeCap.Round)
                                drawLine(outlineColor, Offset(center.x - gap - len, center.y), Offset(center.x - gap, center.y), strokeWidth = stroke, cap = StrokeCap.Round)
                                drawLine(outlineColor, Offset(center.x + gap, center.y), Offset(center.x + gap + len, center.y), strokeWidth = stroke, cap = StrokeCap.Round)
                            }
                            1 -> {
                                drawCircle(shadowColor, r, center, style = Stroke(width = shadowStroke))
                                drawCircle(outlineColor, r, center, style = Stroke(width = stroke))
                            }
                            2, 3 -> {
                                if (pathCache.shape != selectedShape ||
                                    pathCache.radius != r ||
                                    pathCache.cx != center.x ||
                                    pathCache.cy != center.y
                                ) {
                                    cachedPath.reset()
                                    if (selectedShape == 2) {
                                        cachedPath.moveTo(center.x, center.y - r)
                                        cachedPath.lineTo(center.x + r, center.y + r)
                                        cachedPath.lineTo(center.x - r, center.y + r)
                                        cachedPath.close()
                                    } else {
                                        cachedPath.moveTo(center.x - r, center.y - r)
                                        cachedPath.lineTo(center.x + r, center.y - r)
                                        cachedPath.lineTo(center.x + r, center.y + r)
                                        cachedPath.lineTo(center.x - r, center.y + r)
                                        cachedPath.close()
                                    }
                                    pathCache.shape = selectedShape
                                    pathCache.radius = r
                                    pathCache.cx = center.x
                                    pathCache.cy = center.y
                                }
                                drawPath(cachedPath, shadowColor, style = Stroke(width = shadowStroke))
                                drawPath(cachedPath, outlineColor, style = Stroke(width = stroke))
                            }
                            else -> {
                                drawCircle(shadowColor, r / 1.5f, center)
                                drawCircle(outlineColor, r / 2f, center)
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = {
                    if (!Settings.canDrawOverlays(context)) {
                        Toast.makeText(context, "Overlay permission required", Toast.LENGTH_SHORT).show()
                        return@Button
                    }

                    sharedPref.edit()
                        .putFloat("pos_x_pct", posXPercent)
                        .putFloat("pos_y_pct", posYPercent)
                        .putInt("outer_color", outerColor)
                        .putInt("shape", selectedShape)
                        .putFloat("crosshair_size", crosshairSize)
                        .putFloat("crosshair_opacity", crosshairOpacity)
                        .apply()

                    val intent = Intent(context, CrosshairService::class.java).apply {
                        if (isAimRunning) {
                            action = CrosshairService.ACTION_UPDATE
                        }
                    }
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            context.startForegroundService(intent)
                        } else {
                            context.startService(intent)
                        }
                        LogManager.addLog("> Aim Settings Saved & Applied")
                        onBack()
                    } catch (e: Throwable) {
                        Toast.makeText(context, "Failed to start Aim: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.weight(1.4f).heightIn(min = 45.dp),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accentGreen),
                shape = RoundedCornerShape(palette.cardCorner)
            ) {
                Text(
                    text = if (isAimRunning) "Save & Update" else "Save & Start",
                    color = palette.onAccentGreen,
                    fontFamily = palette.fontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Button(
                onClick = {
                    context.stopService(Intent(context, CrosshairService::class.java))
                    context.stopService(Intent(context, CrosshairMoverService::class.java))
                    isAimRunning = false
                    LogManager.addLog("> Global Aim Stopped.")
                },
                modifier = Modifier.weight(1f).heightIn(min = 45.dp),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accentRed),
                shape = RoundedCornerShape(palette.cardCorner)
            ) {
                Text(
                    text = "Stop Aim",
                    color = palette.onAccentRed,
                    fontFamily = palette.fontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
