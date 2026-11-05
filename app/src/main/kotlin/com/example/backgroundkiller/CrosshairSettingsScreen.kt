package com.example.backgroundkiller

import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
fun CrosshairSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val bgColor = Color(0xFF0A0A0A)
    val neonGreen = Color(0xFF39FF14)
    val textColor = Color(0xFFAAAAAA)
    val neonRed = Color(0xFFFF3131)
    
    val sharedPref = context.getSharedPreferences("CrosshairPrefs", Context.MODE_PRIVATE)
    
    var posXPercent by remember { mutableStateOf(sharedPref.getFloat("pos_x_pct", 0.5f)) }
    var posYPercent by remember { mutableStateOf(sharedPref.getFloat("pos_y_pct", 0.5f)) }
    var outerColor by remember { mutableStateOf(sharedPref.getInt("outer_color", AndroidColor.WHITE)) }
    var selectedShape by remember { mutableStateOf(sharedPref.getInt("shape", 0)) }
    var crosshairSize by remember { mutableStateOf(sharedPref.getFloat("crosshair_size", 1.0f)) } 
    var crosshairOpacity by remember { mutableStateOf(sharedPref.getFloat("crosshair_opacity", 1.0f)) }

    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    Column(modifier = Modifier.fillMaxSize().background(bgColor).padding(12.dp)) {
        Row(modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("< BACK", color = Color(0xFF00FFFF), fontFamily = FontFamily.Monospace, fontSize = 14.sp, modifier = Modifier.clickable { onBack() })
            Text("AIM CUSTOMIZER", color = neonGreen, fontFamily = FontFamily.Monospace, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }

        Text("⚠️ Global aim may cause lag on low-end phones.", color = neonRed, fontFamily = FontFamily.Monospace, fontSize = 10.sp, modifier = Modifier.padding(bottom = 10.dp))

        Text("Size: ${(crosshairSize * 100).toInt()}%", color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        Slider(value = crosshairSize, onValueChange = { crosshairSize = it }, valueRange = 0.5f..2.0f)

        Text("Opacity: ${(crosshairOpacity * 100).toInt()}%", color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        Slider(value = crosshairOpacity, onValueChange = { crosshairOpacity = it }, valueRange = 0.2f..1.0f)

        Text("Color:", color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp, bottom = 5.dp))
        Row(modifier = Modifier.padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val colors = listOf(AndroidColor.GREEN, AndroidColor.RED, AndroidColor.CYAN, AndroidColor.WHITE, AndroidColor.BLACK)
            colors.forEach { colorInt ->
                Box(modifier = Modifier.size(36.dp).background(Color(colorInt), RoundedCornerShape(50))
                    .border(2.dp, if (outerColor == colorInt) Color.White else Color.Transparent, RoundedCornerShape(50))
                    .clickable { outerColor = colorInt })
            }
        }

        Text("Shape:", color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.padding(bottom = 5.dp))
        Row(modifier = Modifier.fillMaxWidth().padding(bottom = 15.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val shapes = listOf("+", "O", "△", "□")
            shapes.forEachIndexed { index, shape ->
                Box(modifier = Modifier.weight(1f).height(40.dp).background(if(selectedShape == index) neonGreen else Color(0xFF151515), RoundedCornerShape(6.dp))
                    .border(1.dp, if(selectedShape == index) neonGreen else Color.Gray, RoundedCornerShape(6.dp))
                    .clickable { selectedShape = index },
                    contentAlignment = Alignment.Center
                ) {
                    Text(shape, color = if(selectedShape == index) Color.Black else Color.White, fontSize = 18.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color(0xFF1E1E1E), RoundedCornerShape(8.dp))
                .border(1.dp, Color.DarkGray, RoundedCornerShape(8.dp))
                .onSizeChanged { boxSize = it }
        ) {
            if (boxSize.width > 0 && boxSize.height > 0) {
                val currentX = (boxSize.width * posXPercent) - 40
                val currentY = (boxSize.height * posYPercent) - 40

                Box(
                    modifier = Modifier
                        .offset { IntOffset(currentX.roundToInt(), currentY.roundToInt()) }
                        .size(80.dp)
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
                        val center = Offset(size.width / 2, size.height / 2)
                        val outlineColor = Color(outerColor).copy(alpha = crosshairOpacity)
                        val shadowColor = Color.Black.copy(alpha = crosshairOpacity * 0.6f)
                        
                        val stroke = 2.dp.toPx() * crosshairSize
                        val shadowStroke = stroke + 2.dp.toPx() 
                        val r = 8.dp.toPx() * crosshairSize
                        val gap = 2.dp.toPx() * crosshairSize
                        val len = 6.dp.toPx() * crosshairSize

                        val path = Path()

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
                            2 -> {
                                path.moveTo(center.x, center.y - r); path.lineTo(center.x + r, center.y + r); path.lineTo(center.x - r, center.y + r); path.close()
                                drawPath(path, shadowColor, style = Stroke(width = shadowStroke))
                                drawPath(path, outlineColor, style = Stroke(width = stroke))
                            }
                            3 -> {
                                path.moveTo(center.x - r, center.y - r); path.lineTo(center.x + r, center.y - r)
                                path.lineTo(center.x + r, center.y + r); path.lineTo(center.x - r, center.y + r); path.close()
                                drawPath(path, shadowColor, style = Stroke(width = shadowStroke))
                                drawPath(path, outlineColor, style = Stroke(width = stroke))
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(15.dp))

        Button(
            onClick = {
                sharedPref.edit()
                    .putFloat("pos_x_pct", posXPercent)
                    .putFloat("pos_y_pct", posYPercent)
                    .putInt("outer_color", outerColor)
                    .putInt("shape", selectedShape)
                    .putFloat("crosshair_size", crosshairSize)
                    .putFloat("crosshair_opacity", crosshairOpacity)
                    .apply()
                
                val stopIntent = Intent(context, CrosshairService::class.java).apply { action = "STOP" }
                context.startService(stopIntent)
                
                val startIntent = Intent(context, CrosshairService::class.java)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) context.startForegroundService(startIntent) else context.startService(startIntent)
                
                LogManager.addLog("> Aim Settings Saved & Applied")
                onBack()
            },
            modifier = Modifier.fillMaxWidth().height(45.dp),
            colors = ButtonDefaults.buttonColors(containerColor = neonGreen),
            shape = RoundedCornerShape(8.dp)
        ) {
            Text("SAVE & START GLOBAL AIM", color = Color.Black, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
    }
}