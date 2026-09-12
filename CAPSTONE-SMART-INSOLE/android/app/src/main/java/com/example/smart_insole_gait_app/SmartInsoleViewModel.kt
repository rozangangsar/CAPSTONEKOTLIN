package com.example.smart_insole_gait_app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

enum class AppTab(val title: String, val label: String) {
    HOME("Live Home", "Home"),
    CALIBRATION("Calibration", "Calibrate"),
    DASHBOARD("Dashboard", "Dashboard"),
    SESSION("Session", "Session"),
}

data class LiveStreamState(val isConnecting: Boolean = true, val data: GaitData? = null, val error: String? = null)
data class CalibrationState(
    val isCalibrating: Boolean = false,
    val baseline: Map<String, Double> = emptyMap(),
    val updatedAt: Instant? = null,
    val error: String? = null,
)
data class SessionRecorderState(
    val patientName: String = "",
    val isRecording: Boolean = false,
    val isSaving: Boolean = false,
    val startedAt: Instant? = null,
    val elapsed: Duration = Duration.ZERO,
    val sampleCount: Int = 0,
    val latestData: GaitData? = null,
    val error: String? = null,
)
data class SmartInsoleUiState(
    val selectedTab: AppTab = AppTab.HOME,
    val liveStream: LiveStreamState = LiveStreamState(),
    val calibration: CalibrationState = CalibrationState(),
    val session: SessionRecorderState = SessionRecorderState(),
    val sessions: List<SessionRecord> = emptyList(),
)

class SmartInsoleViewModel(application: Application) : AndroidViewModel(application) {
    private val cache = LocalCacheStore(application)
    private val stream = GaitStreamRepository()
    private val mutableState = MutableStateFlow(SmartInsoleUiState())
    val state: StateFlow<SmartInsoleUiState> = mutableState.asStateFlow()
    private var ticker: Job? = null
    private var calibrationJob: Job? = null

    init {
        viewModelScope.launch {
            val baseline = cache.loadBaseline()
            val updatedAt = cache.loadBaselineUpdatedAt()
            val sessions = cache.loadSessions()
            mutableState.update { it.copy(calibration = it.calibration.copy(baseline = baseline, updatedAt = updatedAt), sessions = sessions) }
        }
        viewModelScope.launch {
            stream.connect()
                .catch { error -> mutableState.update { it.copy(liveStream = LiveStreamState(false, it.liveStream.data, error.message)) } }
                .collect { data ->
                    mutableState.update { current ->
                        val session = if (current.session.isRecording) current.session.copy(
                            sampleCount = current.session.sampleCount + 1,
                            latestData = data,
                        ) else current.session.copy(latestData = data)
                        current.copy(liveStream = LiveStreamState(false, data), session = session)
                    }
                }
        }
    }

    fun selectTab(tab: AppTab) = mutableState.update { it.copy(selectedTab = tab) }
    fun setPatientName(value: String) = mutableState.update { it.copy(session = it.session.copy(patientName = value, error = null)) }

    fun startCalibration() {
        if (state.value.calibration.isCalibrating) return
        calibrationJob?.cancel()
        calibrationJob = viewModelScope.launch {
            mutableState.update { it.copy(calibration = it.calibration.copy(isCalibrating = true, error = null)) }
            runCatching {
                delay(3_000)
                val baseline = extractBaseline(state.value.liveStream.data)
                cache.saveBaseline(baseline)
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
        val name = state.value.session.patientName.trim().ifBlank { "Unknown Patient" }
        val start = Instant.now()
        ticker?.cancel()
        mutableState.update { it.copy(session = it.session.copy(patientName = name, isRecording = true, startedAt = start, elapsed = Duration.ZERO, sampleCount = 0, error = null)) }
        ticker = viewModelScope.launch {
            while (isActive) {
                delay(1_000)
                mutableState.update { current ->
                    val activeStart = current.session.startedAt ?: return@update current
                    current.copy(session = current.session.copy(elapsed = Duration.between(activeStart, Instant.now())))
                }
            }
        }
    }

    private fun stopRecording() {
        val snapshot = state.value.session
        val start = snapshot.startedAt ?: return
        ticker?.cancel()
        viewModelScope.launch {
            mutableState.update { it.copy(session = it.session.copy(isRecording = false, isSaving = true, error = null)) }
            runCatching {
                cache.saveSession(SessionRecord.fromLiveData(snapshot.patientName, start, Instant.now(), snapshot.sampleCount, snapshot.latestData))
                cache.loadSessions()
            }.onSuccess { sessions ->
                mutableState.update { it.copy(session = it.session.copy(isSaving = false, startedAt = null, elapsed = Duration.ZERO), sessions = sessions) }
            }.onFailure { error ->
                mutableState.update { it.copy(session = it.session.copy(isSaving = false, error = error.message)) }
            }
        }
    }

    private fun extractBaseline(data: GaitData?) = if (data == null) {
        (1..16).flatMap { listOf("left_p$it" to 0.0, "right_p$it" to 0.0) }.toMap()
    } else {
        data.left.sensors.mapKeys { "left_${it.key}" } + data.right.sensors.mapKeys { "right_${it.key}" }
    }

    override fun onCleared() {
        ticker?.cancel()
        calibrationJob?.cancel()
        stream.dispose()
        super.onCleared()
    }
}
