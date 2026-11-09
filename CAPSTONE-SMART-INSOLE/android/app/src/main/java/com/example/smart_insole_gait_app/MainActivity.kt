package com.example.smart_insole_gait_app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
private val Warning = Color(0xFF9A6700)
private val Danger = Color(0xFFB3261E)

class MainActivity : ComponentActivity() {
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionLauncher.launch(if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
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
        topBar = { TopAppBar(title = { Column { Text(state.selectedTab.title, fontWeight = FontWeight.Bold); Text("Dual Smart Insole Research", style = MaterialTheme.typography.bodySmall, color = Color(0xFF4B5A88)) } }) },
        bottomBar = {
            NavigationBar(containerColor = Color.White) {
                destinations.forEach { destination ->
                    val selected = state.selectedTab == destination.tab
                    NavigationBarItem(selected, { vm.selectTab(destination.tab) }, { Icon(if (selected) destination.selected else destination.icon, destination.tab.label) }, label = { Text(destination.tab.label) })
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding)) {
            when (state.selectedTab) {
                AppTab.HOME -> HomeScreen(state.pipeline, vm::toggleAnalysis)
                AppTab.CALIBRATION -> CalibrationScreen(state.calibration, state.pipeline, vm::startCalibration)
                AppTab.DASHBOARD -> ResearchStatusScreen(state.pipeline)
                AppTab.SESSION -> RecordingScreen(state.session, state.pipeline, vm)
            }
        }
    }
    if (state.showAnalysisResult) AnalysisResultDialog(state.pipeline, vm::dismissAnalysisResult)
}

@Composable
private fun HomeScreen(pipeline: PipelineSnapshot, onToggleAnalysis: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { StatusBanner(pipeline.message, pipeline.syncQuality) }
        item {
            AppCard {
                Text("Activity", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(pipeline.activityState.label(), color = when (pipeline.activityState) { ActivityState.WALKING -> Success; ActivityState.UNKNOWN -> Danger; else -> Warning }, fontWeight = FontWeight.Bold)
                Text(when (pipeline.activityState) {
                    ActivityState.IDLE -> "Press Start analysis when ready."
                    ActivityState.WAITING_FOR_WALKING -> "Stand naturally, then begin walking."
                    ActivityState.WALKING -> if (pipeline.mlWindowCount == 0) "Collecting the first 2-second gait window." else "Analyzing walking windows."
                    ActivityState.WALKING_STOPPED -> "Walking stopped. The last session result is preserved."
                    ActivityState.UNKNOWN -> "Waiting for valid synchronized data."
                })
                Button(onClick = onToggleAnalysis, enabled = pipeline.analysisActive || pipeline.syncQuality != SyncQuality.LOST, modifier = Modifier.fillMaxWidth()) {
                    Text(if (pipeline.analysisActive) "Finish analysis" else "Start analysis")
                }
            }
        }
        item { Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { DeviceCard("Left", pipeline.leftDevice, Modifier.weight(1f)); DeviceCard("Right", pipeline.rightDevice, Modifier.weight(1f)) } }
        item {
            AppCard {
                Text("ML inference", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(when (pipeline.modelStatus) {
                    ModelStatus.NOT_INSTALLED -> "MODEL NOT INSTALLED"
                    ModelStatus.TEST_MODEL -> "TEST MODEL · " + (pipeline.prediction.label ?: if (pipeline.analysisActive) "Waiting for walking" else "Analysis not started")
                    ModelStatus.ERROR -> "MODEL ERROR"
                    ModelStatus.READY -> pipeline.prediction.label ?: "Filling 2-second buffer"
                }, fontWeight = FontWeight.Bold)
                pipeline.prediction.confidence?.let { Text("Confidence " + format(it * 100, 1) + "%") }
                pipeline.prediction.inferenceLatencyMs?.let { Text("Inference " + format(it, 2) + " ms") }
                if (pipeline.mlWindowCount > 0) Text((if (pipeline.predictionFinal) "FINAL" else "PROVISIONAL") + " · " + pipeline.mlWindowCount + " valid windows")
                Text(if (pipeline.modelStatus == ModelStatus.TEST_MODEL) "Functional test only. Retrain with final bilateral dataset." else "Inference stays disabled while synchronization is LOST.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
        }
        item { AppCard { LiveSensorPanel(pipeline) } }
    }
}

@Composable
private fun CalibrationScreen(state: CalibrationState, pipeline: PipelineSnapshot, onStart: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            AppCard {
                Text("Sensor baseline", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Keep both insoles unloaded and still for three seconds. This adjusts contact detection thresholds; the ESP baseline is separate.")
                Button(onStart, enabled = !state.isCalibrating && pipeline.latestFrame != null, modifier = Modifier.fillMaxWidth()) { Text(if (state.isCalibrating) "Calibrating…" else "Start calibration") }
                state.error?.let { Text(it, color = Danger) }
            }
        }
        item { Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { MetricCard("Saved channels", state.baseline.size.toString(), Modifier.weight(1f)); MetricCard("Last update", state.updatedAt?.let(::formatInstant) ?: "Never", Modifier.weight(1f)) } }
        if (state.baseline.isNotEmpty()) item { AppCard { state.baseline.toSortedMap().forEach { (name, value) -> StatusRow(name, format(value, 1)) } } }
    }
}

@Composable
private fun ResearchStatusScreen(pipeline: PipelineSnapshot) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { AppCard { Text("Synchronization", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold); StatusRow("Quality", pipeline.syncQuality.label()); StatusRow("Frame error", pipeline.syncErrorMs?.let { format(it, 3) + " ms" } ?: "—"); StatusRow("Processing / UI", "30 Hz / 10 Hz") } }
        item { DeviceDiagnostics("LEFT", pipeline.leftDevice) }
        item { DeviceDiagnostics("RIGHT", pipeline.rightDevice) }
        item {
            AppCard {
                Text("Gait extraction", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                StatusRow("Left", pipeline.leftGait.contactState.label() + " · " + (pipeline.leftGait.lastEvent?.label() ?: "No event"))
                StatusRow("Right", pipeline.rightGait.contactState.label() + " · " + (pipeline.rightGait.lastEvent?.label() ?: "No event"))
                StatusRow("Cycles", "L " + pipeline.leftGait.cycleCount + " · R " + pipeline.rightGait.cycleCount)
                StatusRow("Cadence", pipeline.metrics.cadenceSpm?.let { format(it, 1) + " spm" } ?: "—")
                StatusRow("Asymmetry", pipeline.metrics.asymmetryPercent?.let { format(it, 1) + "%" } ?: "—")
                StatusRow("ML status", pipeline.modelStatus.label())
                StatusRow("Activity", pipeline.activityState.label())
                StatusRow("ML windows", pipeline.mlWindowCount.toString())
                StatusRow("Prediction", pipeline.prediction.label ?: "—")
                StatusRow("Inference", pipeline.prediction.inferenceLatencyMs?.let { format(it, 2) + " ms" } ?: "—")
            }
        }
    }
}

@Composable
private fun RecordingScreen(state: SessionRecorderState, pipeline: PipelineSnapshot, vm: SmartInsoleViewModel) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { OutlinedTextField(state.subjectId, vm::setSubjectId, enabled = !state.isRecording, label = { Text("Subject ID") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(state.sessionId, vm::setSessionId, enabled = !state.isRecording, label = { Text("Session ID (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(state.label, vm::setLabel, enabled = !state.isRecording, label = { Text("Ground-truth label: NORMAL / ABNORMAL") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(state.notes, vm::setNotes, enabled = !state.isRecording, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth()) }
        item {
            AppCard {
                Text(if (state.isRecording) "Recording live sensor data" else "Ready to record", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(formatElapsed(state.elapsed), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                Text(state.sampleCount.toString() + " packets · " + pipeline.syncQuality.label())
                Text("Saves received sensor packets and synchronized frames when available. One connected insole can be recorded.", style = MaterialTheme.typography.bodySmall)
                Button(vm::toggleRecording, enabled = !state.isSaving && (state.isRecording || pipeline.leftLive != null || pipeline.rightLive != null), modifier = Modifier.fillMaxWidth()) { Text(if (state.isSaving) "Saving…" else if (state.isRecording) "Stop and save" else "Start recording") }
                state.error?.let { Text(it, color = Danger) }
                state.outputPath?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color.Gray) }
                if (state.outputPath != null && !state.isRecording) {
                    OutlinedButton(vm::shareDataset, enabled = !state.isSaving, modifier = Modifier.fillMaxWidth()) { Text("Export CSV + metadata") }
                }
            }
        }
    }
}

@Composable
private fun StatusBanner(message: String, quality: SyncQuality) {
    val color = when (quality) { SyncQuality.GOOD -> Success; SyncQuality.DEGRADED, SyncQuality.SYNCING -> Warning; SyncQuality.LOST -> Danger }
    Row(Modifier.fillMaxWidth().background(color, RoundedCornerShape(18.dp)).padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(10.dp).background(Color.White, CircleShape))
        Column { Text(message, color = Color.White, fontWeight = FontWeight.Bold); Text("Sync " + quality.label(), color = Color.White, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun DeviceCard(label: String, device: DeviceRuntimeState, modifier: Modifier) = AppCard(modifier) {
    Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Text(device.status.label(), color = if (device.status == ConnectionStatus.CONNECTED) Success else Danger, fontWeight = FontWeight.Bold)
    Text(device.deviceId ?: "Searching…", style = MaterialTheme.typography.bodySmall)
    Text(format(device.statistics.effectiveSampleRateHz, 1) + " Hz · loss " + format(device.statistics.packetLossPercent, 2) + "%", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun FootCard(label: String, values: List<Double>, gait: GaitSideState, modifier: Modifier) = AppCard(modifier) {
    Text(label, fontWeight = FontWeight.Bold)
    if (values.isEmpty()) Text("NO LIVE SENSOR DATA", color = Danger) else values.forEachIndexed { index, value -> StatusRow("FSR " + (index + 1), format(value, 0)) }
    Text(gait.contactState.label() + " · " + (gait.lastEvent?.label() ?: "No event"), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun DeviceDiagnostics(label: String, device: DeviceRuntimeState) = AppCard {
    Text("BLE " + label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    StatusRow("Connection", device.status.label()); StatusRow("Device", device.deviceId ?: "—")
    StatusRow("Received", device.statistics.receivedPackets.toString())
    StatusRow("Lost / duplicate", device.statistics.lostPackets.toString() + " / " + device.statistics.duplicatePackets)
    StatusRow("Rate", format(device.statistics.effectiveSampleRateHz, 1) + " Hz")
    StatusRow("Jitter", format(device.statistics.averageJitterMs, 3) + " ms")
    StatusRow("Clock drift", format(device.statistics.clockDriftPpm, 1) + " ppm")
    StatusRow("Residual", device.statistics.syncResidualMs.takeIf(Double::isFinite)?.let { format(it, 3) + " ms" } ?: "—")
}

@Composable private fun StatusRow(label: String, value: String) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text(label, color = Color.Gray); Text(value, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End) }

@Composable
private fun AnalysisResultDialog(pipeline: PipelineSnapshot, onDismiss: () -> Unit) {
    val prediction = pipeline.prediction
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Analysis result", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (prediction.label == null) {
                    Text("Not enough walking data", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("Walk a little longer, then finish the analysis again.")
                } else {
                    Text(prediction.label, color = if (prediction.label == "NORMAL") Success else Danger, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
                    StatusRow("Confidence", prediction.confidence?.let { format(it * 100, 1) + "%" } ?: "—")
                    StatusRow("Walking windows", pipeline.mlWindowCount.toString())
                    StatusRow("Inference time", prediction.inferenceLatencyMs?.let { format(it, 2) + " ms" } ?: "—")
                    StatusRow("Synchronization", pipeline.syncQuality.label())
                    StatusRow("Result status", if (pipeline.predictionFinal) "Final" else "Provisional")
                }
                if (pipeline.modelStatus == ModelStatus.TEST_MODEL) {
                    Text("Test model: this result verifies the application flow and is not a medical conclusion.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable private fun MetricCard(label: String, value: String, modifier: Modifier = Modifier) = Card(modifier, colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(20.dp)) { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { Text(label, style = MaterialTheme.typography.bodySmall, color = Color.Gray); Text(value, fontWeight = FontWeight.Bold) } }
@Composable private fun AppCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(24.dp)) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content) }
private fun format(value: Double, decimals: Int) = ("%1." + decimals + "f").format(Locale.ROOT, value)
private fun formatElapsed(value: Duration) = "%02d:%02d".format(value.toMinutes(), value.seconds % 60)
private fun formatInstant(value: Instant) = DateTimeFormatter.ofPattern("d/M/yyyy · HH:mm").withZone(ZoneId.systemDefault()).format(value)
private fun Enum<*>.label(): String = name.split('_').joinToString(" ") { word ->
    if (word in setOf("HES", "FOF", "HER", "TOF", "ML", "BLE")) word else word.lowercase().replaceFirstChar(Char::uppercase)
}
