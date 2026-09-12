package com.example.smart_insole_gait_app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val Primary = Color(0xFF1A237E)
private val Background = Color(0xFFF6F8FC)
private val Success = Color(0xFF16835B)
private val Danger = Color(0xFFB3261E)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Primary, background = Background, surface = Color.White)) {
                SmartInsoleApp()
            }
        }
    }
}

private data class Destination(val tab: AppTab, val icon: ImageVector, val selected: ImageVector)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmartInsoleApp(vm: SmartInsoleViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val destinations = listOf(
        Destination(AppTab.HOME, Icons.Outlined.Home, Icons.Filled.Home),
        Destination(AppTab.CALIBRATION, Icons.Outlined.Tune, Icons.Filled.Tune),
        Destination(AppTab.DASHBOARD, Icons.Outlined.Analytics, Icons.Filled.Analytics),
        Destination(AppTab.SESSION, Icons.Outlined.RadioButtonUnchecked, Icons.Filled.RadioButtonChecked),
    )
    Scaffold(
        containerColor = Background,
        topBar = {
            TopAppBar(title = {
                Column {
                    Text(state.selectedTab.title, fontWeight = FontWeight.Bold)
                    Text("Smart Insole Gait Analysis", style = MaterialTheme.typography.bodySmall, color = Color(0xFF4B5A88))
                }
            })
        },
        bottomBar = {
            NavigationBar(containerColor = Color.White) {
                destinations.forEach { destination ->
                    val selected = state.selectedTab == destination.tab
                    NavigationBarItem(
                        selected = selected,
                        onClick = { vm.selectTab(destination.tab) },
                        icon = { Icon(if (selected) destination.selected else destination.icon, destination.tab.label) },
                        label = { Text(destination.tab.label) },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding)) {
            when (state.selectedTab) {
                AppTab.HOME -> HomeScreen(state.liveStream)
                AppTab.CALIBRATION -> CalibrationScreen(state.calibration, state.liveStream.data, vm::startCalibration)
                AppTab.DASHBOARD -> DashboardScreen(state.sessions, state.liveStream.data)
                AppTab.SESSION -> SessionScreen(state.session, vm::setPatientName, vm::toggleRecording)
            }
        }
    }
}

@Composable
private fun HomeScreen(live: LiveStreamState) {
    when {
        live.isConnecting -> CenteredMessage("Connecting to gait stream", "Waiting for smart insole data…")
        live.error != null -> CenteredMessage("WebSocket connection failed", live.error)
        live.data == null -> CenteredMessage("No gait data", "Start the smart insole stream.")
        else -> {
            val data = live.data
            LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                item { LiveBanner(data.timestamp) }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        FootPressureCard("Left Foot", data.left, Modifier.weight(1f))
                        FootPressureCard("Right Foot", data.right, Modifier.weight(1f))
                    }
                }
                item { ResultCard(data.classification) }
                item { Text("Gait parameters", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
                items(featureRows(data.features).chunked(2)) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { (label, value) -> MetricCard(label, value, Modifier.weight(1f)) }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun CalibrationScreen(state: CalibrationState, data: GaitData?, onStart: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            AppCard {
                Text("Calibrate while standing still", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Wear both insoles correctly, relax your knees, and keep your feet shoulder-width apart.")
                Button(onClick = onStart, enabled = !state.isCalibrating, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.isCalibrating) "Calibrating…" else "Start Calibration")
                }
                state.error?.let { Text(it, color = Danger) }
            }
        }
        item {
            Text("Live standing snapshot", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricCard("Left Avg", "${format(data?.left?.averagePressure ?: 0.0, 1)} kPa", Modifier.weight(1f))
                MetricCard("Right Avg", "${format(data?.right?.averagePressure ?: 0.0, 1)} kPa", Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricCard("Baseline Zones", state.baseline.size.toString(), Modifier.weight(1f))
                MetricCard("Last Update", state.updatedAt?.let(::formatInstant) ?: "Never", Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun DashboardScreen(sessions: List<SessionRecord>, live: GaitData?) {
    var selected by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = selected) {
            listOf("Parameters", "Charts", "History").forEachIndexed { index, label ->
                Tab(selected = selected == index, onClick = { selected = index }, text = { Text(label) })
            }
        }
        when (selected) {
            0 -> ParameterList(live, sessions.firstOrNull())
            1 -> Charts(sessions)
            else -> History(sessions)
        }
    }
}

@Composable
private fun ParameterList(live: GaitData?, latest: SessionRecord?) {
    val values = live?.features?.asMap() ?: latest?.features.orEmpty()
    val rows = listOf(
        Triple("Stance phase", "stance_phase", "60–62 %"),
        Triple("Gait velocity", "gait_velocity", "1.0–1.4 m/s"),
        Triple("Step length", "step_length", "0.5–0.8 m"),
        Triple("Double support", "double_support_time", "0.18–0.24 s"),
        Triple("Stride length", "stride_length", "1.1–1.5 m"),
        Triple("Step frequency", "step_frequency", "90–120 steps/min"),
    )
    if (values.isEmpty()) return CenteredMessage("No parameters yet", "Wait for live data or record a session.")
    LazyColumn(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(rows) { (label, key, normal) ->
            AppCard {
                Text(label, fontWeight = FontWeight.Bold)
                Text("Current: ${format(values[key] ?: 0.0, 2)}")
                Text("Reference: $normal", color = Color.Gray)
            }
        }
    }
}

@Composable
private fun Charts(sessions: List<SessionRecord>) {
    if (sessions.isEmpty()) return CenteredMessage("No sessions cached yet", "Record sessions to build trends.")
    LazyColumn(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { TrendCard("Gait Velocity Over Sessions", sessions.map { it.features["gait_velocity"] ?: 0.0 }) }
        item { TrendCard("Symmetry Index", sessions.map { it.features["symmetry_index"] ?: 0.0 }) }
    }
}

@Composable
private fun History(sessions: List<SessionRecord>) {
    if (sessions.isEmpty()) return CenteredMessage("No recorded sessions yet", "Create a session from the Session tab.")
    LazyColumn(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(sessions, key = { it.id }) { session ->
            AppCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(session.patientName, fontWeight = FontWeight.Bold)
                    Text(if (session.isNormal) "NORMAL" else "ABNORMAL", color = if (session.isNormal) Success else Danger, fontWeight = FontWeight.Bold)
                }
                Text(formatInstant(session.endedAt), color = Color.Gray)
                Text("${session.sampleCount} samples · ${format(session.confidence * 100, 0)}% confidence")
            }
        }
    }
}

@Composable
private fun SessionScreen(state: SessionRecorderState, onName: (String) -> Unit, onToggle: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            OutlinedTextField(
                value = state.patientName,
                onValueChange = onName,
                enabled = !state.isRecording && !state.isSaving,
                label = { Text("Patient name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            AppCard {
                Text(if (state.isRecording) "Recording live gait session" else "Ready to record", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(formatElapsed(state.elapsed), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                Button(onClick = onToggle, enabled = !state.isSaving, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.isSaving) "Saving…" else if (state.isRecording) "Stop & Save" else "Start Recording")
                }
                state.error?.let { Text(it, color = Danger) }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricCard("Samples", state.sampleCount.toString(), Modifier.weight(1f))
                MetricCard("Result", state.latestData?.classification?.result?.uppercase() ?: "—", Modifier.weight(1f))
                MetricCard("Confidence", state.latestData?.let { "${format(it.classification.confidence * 100, 0)}%" } ?: "—", Modifier.weight(1f))
            }
        }
        item {
            val data = state.latestData
            if (data == null) Text("No live parameter preview yet") else {
                Text("Live parameter preview", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                featureRows(data.features).take(4).forEach { (label, value) ->
                    Text("$label: $value", modifier = Modifier.padding(vertical = 3.dp))
                }
            }
        }
    }
}

@Composable
private fun LiveBanner(timestamp: Long) {
    Row(
        Modifier.fillMaxWidth().background(Success, RoundedCornerShape(18.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(10.dp).background(Color.White, CircleShape))
        Text("Live stream active · ${formatInstant(Instant.ofEpochMilli(timestamp))}", color = Color.White, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ResultCard(value: GaitClassification) = AppCard {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Column {
            Text(if (value.isNormal) "NORMAL" else "ABNORMAL", color = if (value.isNormal) Success else Danger, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
            Text(value.condition ?: "Gait pattern within expected range")
        }
        Text("${format(value.confidence * 100, 0)}%", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun FootPressureCard(title: String, pressure: FootPressure, modifier: Modifier = Modifier) = AppCard(modifier) {
    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    val values = pressure.sensors.values.toList()
    Canvas(Modifier.fillMaxWidth().height(170.dp)) {
        val outline = Path().apply {
            moveTo(size.width * .50f, 5f); cubicTo(size.width * .15f, 5f, size.width * .12f, size.height * .42f, size.width * .22f, size.height * .62f)
            cubicTo(size.width * .28f, size.height * .82f, size.width * .38f, size.height, size.width * .50f, size.height)
            cubicTo(size.width * .62f, size.height, size.width * .72f, size.height * .82f, size.width * .78f, size.height * .62f)
            cubicTo(size.width * .88f, size.height * .42f, size.width * .85f, 5f, size.width * .50f, 5f); close()
        }
        drawPath(outline, Color(0xFFE7EAF7))
        values.forEachIndexed { index, value ->
            val column = index % 4
            val row = index / 4
            val normalized = (value / 60.0).coerceIn(0.0, 1.0).toFloat()
            drawCircle(
                color = Color(red = normalized, green = 0.25f, blue = 1f - normalized, alpha = .75f),
                radius = 7.dp.toPx() + normalized * 8.dp.toPx(),
                center = Offset(size.width * (.32f + column * .12f), size.height * (.18f + row * .20f)),
            )
        }
    }
    Text("AVG ${format(pressure.averagePressure, 1)} · HEEL ${format(pressure.heel, 1)} · TOE ${format(pressure.toe, 1)}", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun TrendCard(title: String, values: List<Double>) = AppCard {
    Text(title, fontWeight = FontWeight.Bold)
    Canvas(Modifier.fillMaxWidth().height(150.dp)) {
        if (values.size < 2) return@Canvas
        val max = values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        val points = values.reversed().mapIndexed { index, value ->
            Offset(index * size.width / (values.size - 1), size.height - (value / max * size.height * .85).toFloat())
        }
        points.zipWithNext().forEach { (a, b) -> drawLine(Primary, a, b, 3.dp.toPx()) }
        points.forEach { drawCircle(Primary, 4.dp.toPx(), it) }
    }
}

@Composable
private fun MetricCard(label: String, value: String, modifier: Modifier = Modifier) = Card(
    modifier = modifier,
    colors = CardDefaults.cardColors(containerColor = Color.White),
    shape = RoundedCornerShape(20.dp),
) {
    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        Text(value, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun AppCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Card(
    modifier = modifier.fillMaxWidth(),
    colors = CardDefaults.cardColors(containerColor = Color.White),
    shape = RoundedCornerShape(24.dp),
) {
    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
private fun CenteredMessage(title: String, detail: String?) = Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        detail?.let { Text(it, textAlign = TextAlign.Center, color = Color.Gray) }
    }
}

private fun featureRows(value: GaitFeatures) = listOf(
    "Stance Phase" to "${format(value.stancePhase, 1)} %",
    "Gait Velocity" to "${format(value.gaitVelocity, 2)} m/s",
    "Step Length" to "${format(value.stepLength, 2)} m",
    "Double Support" to "${format(value.doubleSupportTime, 2)} s",
    "Stride Length" to "${format(value.strideLength, 2)} m",
    "Step Frequency" to "${format(value.stepFrequency, 1)} steps/min",
    "Symmetry Index" to "${format(value.symmetryIndex, 1)} %",
)

private fun format(value: Double, decimals: Int) = "%1.${decimals}f".format(Locale.ROOT, value)
private fun formatElapsed(value: Duration) = "%02d:%02d".format(value.toMinutes(), value.seconds % 60)
private fun formatInstant(value: Instant) = DateTimeFormatter.ofPattern("d/M/yyyy · HH:mm").withZone(ZoneId.systemDefault()).format(value)
