package com.example.smart_insole_gait_app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.max

@Composable
fun LiveSensorPanel(pipeline: PipelineSnapshot) {
    var side by remember { mutableStateOf(InsoleSide.RIGHT) }
    var selected by remember { mutableStateOf(0) }
    val packet = if (side == InsoleSide.LEFT) pipeline.leftLive else pipeline.rightLive
    val history = if (side == InsoleSide.LEFT) pipeline.leftHistory else pipeline.rightHistory
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Live sensors", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InsoleSide.values().forEach { value ->
                FilterChip(selected = side == value, onClick = { side = value }, label = { Text(if (value == InsoleSide.LEFT) "Left insole" else "Right insole") })
            }
        }
        if (packet == null) {
            Text("No fresh ${side.name.lowercase()} sensor data. The other insole can still be viewed.", color = MaterialTheme.colorScheme.error)
        } else {
            Text("${Integer.bitCount(packet.sensorValidMask)} / ${packet.sensorValues.size} sensors valid · sequence ${packet.sequence}", style = MaterialTheme.typography.bodySmall)
            if (!packet.sensorDataValid) Text("Some sensors are unavailable (I2C). Check power, address and wiring. Gait / ML paused.", color = MaterialTheme.colorScheme.error)
        }
        val peak = max(120, packet?.sensorValues?.maxOrNull() ?: 0)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Canvas(Modifier.width(130.dp).height(300.dp).semantics { contentDescription = "${side.name.lowercase()} insole sensor heatmap. Numeric values are listed below." }) {
                val w = size.width; val h = size.height
                fun x(value: Float) = w * if (side == InsoleSide.LEFT) value else 1f - value
                val outline = Path().apply {
                    moveTo(x(.45f), h*.02f)
                    cubicTo(x(.98f), -h*.02f, x(.95f), h*.31f, x(.80f), h*.43f)
                    cubicTo(x(.61f), h*.66f, x(.88f), h*.94f, x(.59f), h*.99f)
                    cubicTo(x(.18f), h*1.03f, x(.18f), h*.83f, x(.21f), h*.65f)
                    cubicTo(x(.23f), h*.43f, x(.03f), h*.13f, x(.45f), h*.02f)
                    close()
                }
                drawPath(outline, Color(0xFFE8ECF2))
                drawPath(outline, Color(0xFF8995A9), style = Stroke(2.dp.toPx()))
                SensorLayout.positions.forEach { position ->
                    val value = packet?.takeIf { it.sensorValidMask and (1 shl position.index) != 0 }?.sensorValues?.getOrNull(position.index)
                    val strength = (value?.toFloat()?.div(peak) ?: 0f).coerceIn(0f, 1f)
                    val color = if (value == null) Color(0xFFB9C1CC) else Color(0xFF2464A0).copy(alpha = .18f + .82f*strength)
                    val centre = Offset(x(position.x), h*position.y)
                    drawCircle(color, 15.dp.toPx(), centre)
                    if (selected == position.index) drawCircle(Color(0xFF142E52), 18.dp.toPx(), centre, style = Stroke(2.dp.toPx()))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Heel at bottom", fontWeight = FontWeight.SemiBold)
                Text("Tap a channel below to see its trend.")
                Text("Darker = stronger relative response within this foot. Scale follows the current peak ($peak).", style = MaterialTheme.typography.bodySmall)
                Text("Values are baseline-adjusted sensor units, not kPa. BLE currently does not send raw FDC counts or amplitude flags.", style = MaterialTheme.typography.bodySmall)
                packet?.imuValues?.takeIf { it.size == 6 }?.let {
                    Text("IMU raw\nAccel ${it.take(3).joinToString()}\nGyro ${it.drop(3).joinToString()}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        SensorLayout.positions.forEach { sensor ->
            val value = packet?.takeIf { it.sensorValidMask and (1 shl sensor.index) != 0 }?.sensorValues?.getOrNull(sensor.index)
            Surface(onClick = { selected = sensor.index }, color = if (selected == sensor.index) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(sensor.channel, fontWeight = FontWeight.SemiBold)
                        Text(sensor.location, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(value?.toString() ?: if (packet != null) "I2C invalid" else "No data", fontWeight = FontWeight.Bold)
                }
            }
        }
        Text("${SensorLayout.positions[selected].channel} · last 5 seconds", fontWeight = FontWeight.SemiBold)
        val points = if (packet == null || packet.sensorValidMask and (1 shl selected) == 0) emptyList() else history
        val values = points.mapNotNull { it.values.getOrNull(selected) }
        val low = (values.minOrNull() ?: 0).toFloat()
        val high = max(low + 1, (values.maxOrNull() ?: 1).toFloat())
        Text(if (values.isEmpty()) "Waiting for live samples" else "Range ${low.toInt()}–${high.toInt()} sensor units", style = MaterialTheme.typography.bodySmall)
        Canvas(Modifier.fillMaxWidth().height(110.dp).semantics { contentDescription = "Live trend for ${SensorLayout.positions[selected].channel}" }) {
            drawLine(Color(0xFFD0D7E2), Offset(0f, size.height), Offset(size.width, size.height))
            val end = points.lastOrNull()?.timestampNs ?: return@Canvas
            var prev: Pair<LiveSensorPoint, Offset>? = null
            points.forEach { point ->
                val value = point.values.getOrNull(selected)
                if (value == null) prev = null else {
                    val xy = Offset(size.width*(1f-(end-point.timestampNs)/5_000_000_000f), size.height*(1f-(value-low)/(high-low)))
                    prev?.let { (before, offset) ->
                        if (point.timestampNs-before.timestampNs in 1..150_000_000L) drawLine(Color(0xFF2464A0), offset, xy, 2.dp.toPx())
                    }
                    prev = point to xy
                }
            }
        }
        Text("Live display works with either insole. Bilateral gait and ML require both streams.", style = MaterialTheme.typography.bodySmall)
    }
}
