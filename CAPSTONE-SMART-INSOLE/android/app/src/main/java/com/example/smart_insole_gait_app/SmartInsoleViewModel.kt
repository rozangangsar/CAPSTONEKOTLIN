package com.example.smart_insole_gait_app

import android.app.Application
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.util.UUID

enum class AppTab(val title: String, val label: String) {
    HOME("Live Home", "Home"),
    CALIBRATION("Calibration", "Calibrate"),
    DASHBOARD("Research Status", "Status"),
    SESSION("Dataset Recording", "Record"),
}

data class CalibrationState(
    val isCalibrating: Boolean = false,
    val baseline: Map<String, Double> = emptyMap(),
    val updatedAt: Instant? = null,
    val error: String? = null,
)

data class SessionRecorderState(
    val subjectId: String = "",
    val sessionId: String = "",
    val label: String = "NORMAL",
    val notes: String = "",
    val isRecording: Boolean = false,
    val isSaving: Boolean = false,
    val startedAt: Instant? = null,
    val elapsed: Duration = Duration.ZERO,
    val sampleCount: Long = 0,
    val outputPath: String? = null,
    val error: String? = null,
)

data class SmartInsoleUiState(
    val selectedTab: AppTab = AppTab.HOME,
    val pipeline: PipelineSnapshot = PipelineSnapshot(),
    val calibration: CalibrationState = CalibrationState(),
    val session: SessionRecorderState = SessionRecorderState(),
    val sessions: List<SessionRecord> = emptyList(),
    val showAnalysisResult: Boolean = false,
)

class SmartInsoleViewModel(application: Application) : AndroidViewModel(application) {
    private val cache = LocalCacheStore(application)
    private val repository = LiveSensorRepository(application, viewModelScope)
    private val recorder = DatasetRecorder(application)
    private val mutableState = MutableStateFlow(SmartInsoleUiState())
    val state: StateFlow<SmartInsoleUiState> = mutableState.asStateFlow()
    private var ticker: Job? = null
    private var calibrationJob: Job? = null

    init {
        viewModelScope.launch {
            val baseline = cache.loadBaseline()
            repository.applyCalibration(baseline)
            mutableState.update {
                it.copy(
                    calibration = it.calibration.copy(
                        baseline = baseline,
                        updatedAt = cache.loadBaselineUpdatedAt(),
                    ),
                    sessions = cache.loadSessions(),
                )
            }
        }
        viewModelScope.launch {
            repository.snapshot.collect { snapshot -> mutableState.update { it.copy(pipeline = snapshot) } }
        }
        viewModelScope.launch {
            repository.frames.collect { frame ->
                val current = state.value
                if (current.session.isRecording) recorder.append(frame)
            }
        }
        repository.start()
        viewModelScope.launch {
            repository.packets.collect { packet ->
                if (state.value.session.isRecording) recorder.appendPacket(packet)
            }
        }
    }

    fun selectTab(tab: AppTab) = mutableState.update { it.copy(selectedTab = tab) }
    fun toggleAnalysis() {
        if (state.value.pipeline.analysisActive) {
            repository.stopAnalysis()
            mutableState.update { it.copy(showAnalysisResult = true) }
        } else {
            repository.startAnalysis()
            mutableState.update { it.copy(showAnalysisResult = false) }
        }
    }
    fun dismissAnalysisResult() = mutableState.update { it.copy(showAnalysisResult = false) }
    fun setSubjectId(value: String) = updateSession { copy(subjectId = value, error = null) }
    fun setSessionId(value: String) = updateSession { copy(sessionId = value, error = null) }
    fun setLabel(value: String) = updateSession { copy(label = value, error = null) }
    fun setNotes(value: String) = updateSession { copy(notes = value, error = null) }

    fun shareDataset() {
        val session = state.value.session
        if (session.isRecording || session.isSaving) return
        val path = session.outputPath ?: return
        viewModelScope.launch {
            updateSession { copy(isSaving = true) }
            runCatching {
                val app = getApplication<Application>()
                val zip = withContext(Dispatchers.IO) {
                    val folder = File(path)
                    require(folder.isDirectory) { "Saved dataset is unavailable" }
                    val output = File(File(app.cacheDir, "dataset_exports").apply { mkdirs() }, "${folder.name}.zip")
                    ZipOutputStream(output.outputStream()).use { stream ->
                        folder.listFiles().orEmpty().filter { it.isFile }.forEach { file ->
                            stream.putNextEntry(ZipEntry(file.name))
                            file.inputStream().use { it.copyTo(stream) }
                            stream.closeEntry()
                        }
                    }
                    output
                }
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.datasets", zip)
                val send = Intent(Intent.ACTION_SEND).setType("application/zip")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .apply { clipData = android.content.ClipData.newRawUri("Dataset", uri) }
                app.startActivity(Intent.createChooser(send, "Export sensor dataset").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { error -> updateSession { copy(error = error.message) } }
            updateSession { copy(isSaving = false) }
        }
    }

    fun startCalibration() {
        if (state.value.calibration.isCalibrating) return
        calibrationJob?.cancel()
        calibrationJob = viewModelScope.launch {
            mutableState.update { it.copy(calibration = it.calibration.copy(isCalibrating = true, error = null)) }
            runCatching {
                repository.beginCalibration()
                delay(3_000)
                if (state.value.pipeline.latestFrame == null) error("Connect both insoles before calibration")
                val baseline = repository.calibrationBaseline()
                if (baseline.size != 16) error("Need eight live channels from each insole")
                cache.saveBaseline(baseline)
                repository.applyCalibration(baseline)
                baseline
            }.onSuccess { baseline ->
                mutableState.update { it.copy(calibration = CalibrationState(false, baseline, Instant.now())) }
            }.onFailure { error ->
                mutableState.update { it.copy(calibration = it.calibration.copy(isCalibrating = false, error = error.message)) }
            }
        }
    }

    fun toggleRecording() {
        if (state.value.session.isSaving) return
        if (state.value.session.isRecording) stopRecording() else startRecording()
    }

    private fun startRecording() {
        val session = state.value.session
        if (session.subjectId.isBlank()) return updateSession { copy(error = "Subject ID is required") }
        if (state.value.pipeline.leftLive == null && state.value.pipeline.rightLive == null) return updateSession { copy(error = "Connect at least one insole with live sensor data") }
        val sessionId = session.sessionId.trim().ifBlank { "session-${UUID.randomUUID().toString().take(8)}" }
        viewModelScope.launch {
            runCatching { recorder.start(RecordingMetadata(session.subjectId.trim(), sessionId, session.label, session.notes.trim())) }
                .onSuccess { folder ->
                    val start = Instant.now()
                    mutableState.update {
                        it.copy(session = session.copy(sessionId = sessionId, isRecording = true, startedAt = start, elapsed = Duration.ZERO, sampleCount = 0, outputPath = folder.absolutePath, error = null))
                    }
                    startTicker()
                }
                .onFailure { error -> updateSession { copy(error = error.message) } }
        }
    }

    private fun stopRecording() {
        val snapshot = state.value
        ticker?.cancel()
        viewModelScope.launch {
            updateSession { copy(isRecording = false, isSaving = true) }
            runCatching {
                val folder = recorder.stop()
                val frame = snapshot.pipeline.latestFrame
                val record = SessionRecord(
                    id = snapshot.session.sessionId,
                    patientName = snapshot.session.subjectId,
                    startedAt = snapshot.session.startedAt ?: Instant.now(),
                    endedAt = Instant.now(),
                    result = snapshot.pipeline.prediction.label ?: "No prediction",
                    condition = null,
                    confidence = snapshot.pipeline.prediction.confidence ?: 0.0,
                    sampleCount = recorder.packetCount.toInt(),
                    features = mapOf("cadence" to (snapshot.pipeline.metrics.cadenceSpm ?: 0.0), "asymmetry" to (snapshot.pipeline.metrics.asymmetryPercent ?: 0.0)),
                    leftAveragePressure = frame?.left?.values?.average() ?: 0.0,
                    rightAveragePressure = frame?.right?.values?.average() ?: 0.0,
                )
                cache.saveSession(record)
                folder to cache.loadSessions()
            }.onSuccess { (folder, sessions) ->
                mutableState.update {
                    it.copy(
                        session = it.session.copy(isSaving = false, startedAt = null, elapsed = Duration.ZERO, sampleCount = recorder.packetCount, outputPath = folder?.absolutePath),
                        sessions = sessions,
                    )
                }
            }.onFailure { error -> updateSession { copy(isSaving = false, error = error.message) } }
        }
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = viewModelScope.launch {
            while (isActive) {
                delay(1_000)
                mutableState.update { current ->
                    val start = current.session.startedAt ?: return@update current
                    current.copy(session = current.session.copy(elapsed = Duration.between(start, Instant.now()), sampleCount = recorder.packetCount))
                }
            }
        }
    }

    private fun updateSession(block: SessionRecorderState.() -> SessionRecorderState) {
        mutableState.update { it.copy(session = it.session.block()) }
    }

    override fun onCleared() {
        ticker?.cancel()
        calibrationJob?.cancel()
        repository.stop()
        super.onCleared()
    }
}
