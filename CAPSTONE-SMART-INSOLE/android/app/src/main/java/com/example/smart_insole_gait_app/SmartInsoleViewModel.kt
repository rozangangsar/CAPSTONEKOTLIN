package com.example.smart_insole_gait_app

import android.app.Application
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class AppTab(val title: String, val label: String) {
    HOME("Ruang akuisisi", "Sensor"), CALIBRATION("Persiapan sensor", "Kalibrasi"),
    SESSION("Rekam sesi", "Rekam"), DASHBOARD("Jejak tersimpan", "Hasil")
}
data class SessionRecorderState(
    val subjectId: String = "", val sessionId: String = "", val label: String = "walking",
    val notes: String = "", val isRecording: Boolean = false, val isSaving: Boolean = false,
    val isAnalyzing: Boolean = false, val startedAt: Instant? = null, val elapsed: Duration = Duration.ZERO,
    val sampleCount: Long = 0, val outputPath: String? = null, val error: String? = null,
)
data class SavedDataset(val folder: String, val subject: String, val activity: String, val startedAt: String,
    val packets: Long, val status: String)
data class SmartInsoleUiState(
    val selectedTab: AppTab = AppTab.HOME, val pipeline: PipelineSnapshot = PipelineSnapshot(),
    val session: SessionRecorderState = SessionRecorderState(), val datasets: List<SavedDataset> = emptyList(),
    val analysis: RecordingAnalysis? = null,
)

class SmartInsoleViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = LiveSensorRepository(application, viewModelScope)
    private val recorder = DatasetRecorder(application)
    private val mutableState = MutableStateFlow(SmartInsoleUiState())
    val state = mutableState.asStateFlow()
    private var ticker: Job? = null
    private var operation: Job? = null
    init {
        repository.onPacket = { measurement ->
            if(state.value.session.isRecording) persist { recorder.appendPacket(measurement.packet,measurement.derived) }
        }
        repository.onFrame = { frame -> if(state.value.session.isRecording) persist { recorder.append(frame) } }
        viewModelScope.launch { repository.snapshot.collect { snapshot -> mutableState.update { it.copy(pipeline=snapshot) } } }
        repository.start()
        refreshDatasets()
    }
    fun resumeSensors() = repository.start()
    fun selectTab(tab: AppTab) { mutableState.update { it.copy(selectedTab=tab) }; if(tab==AppTab.DASHBOARD)refreshDatasets() }
    fun setSubjectId(value:String) { if(!state.value.session.isRecording) update { copy(subjectId=value.take(64),error=null) } }
    fun setLabel(value:String) { if(!state.value.session.isRecording) update { copy(label=value.take(64),error=null) } }
    fun setNotes(value:String) { if(!state.value.session.isRecording) update { copy(notes=value.take(2000),error=null) } }
    fun startCalibration(kind: CalibrationKind) {
        if(state.value.session.let { it.isRecording || it.isSaving || it.isAnalyzing }) return
        update { copy(error=null) }
        runCatching { repository.startCalibration(kind) }.onFailure { error -> update { copy(error=error.message) } }
    }
    fun toggleRecording() {
        if(state.value.session.let { it.isSaving || it.isAnalyzing } || state.value.pipeline.calibration.active!=null) return
        if(state.value.session.isRecording) stopRecording() else startRecording()
    }
    private fun startRecording() {
        val current=state.value
        val session=current.session
        if(session.subjectId.isBlank()) { update { copy(error="Isi ID subjek terlebih dahulu") }; return }
        if(current.pipeline.leftLive==null && current.pipeline.rightLive==null) { update { copy(error="Hubungkan minimal satu insole") }; return }
        val id="session-${UUID.randomUUID().toString().take(8)}"
        update { copy(isSaving=true,error=null) }
        operation=viewModelScope.launch {
            try {
                val folder=recorder.start(RecordingMetadata(session.subjectId.trim(),id,session.label,session.notes,current.pipeline.calibration))
                repository.beginRecording()
                update { copy(sessionId=id,isRecording=true,isSaving=false,startedAt=Instant.now(),elapsed=Duration.ZERO,
                    sampleCount=0,outputPath=folder.absolutePath,error=null) }
                mutableState.update { it.copy(analysis=null) }
                ticker=viewModelScope.launch { while(isActive) {
                    delay(500); update { copy(elapsed=startedAt?.let { Duration.between(it,Instant.now()) } ?: elapsed,sampleCount=recorder.packetCount) }
                } }
            } catch(error:CancellationException) { throw error }
            catch(error:Exception) { runCatching { recorder.stop("error") }; update { copy(isRecording=false,isSaving=false,error=error.message) } }
        }
    }
    private fun stopRecording() {
        ticker?.cancel()
        update { copy(isRecording=false,isSaving=true,sampleCount=recorder.packetCount,error=null) }
        repository.endRecording()
        operation=viewModelScope.launch {
            try {
                val folder=recorder.stop() ?: error("Folder rekaman tidak tersedia")
                update { copy(isSaving=false,startedAt=null,outputPath=folder.absolutePath) }
                refreshDatasets()
                runAnalysis(folder)
            } catch(error:CancellationException) { throw error }
            catch(error:Exception) { update { copy(isSaving=false,isAnalyzing=false,error="Rekaman/analisis: ${error.message}") } }
        }
    }
    private suspend fun persist(write: suspend () -> Unit) {
        try { write() }
        catch(error:CancellationException) { throw error }
        catch(error:Exception) {
            ticker?.cancel(); repository.endRecording()
            update { copy(isRecording=false,error="Penyimpanan berhenti: ${error.message}") }
            runCatching { recorder.stop("error") }
            refreshDatasets()
        }
    }
    fun analyzeDataset(path:String) {
        if(state.value.session.let { it.isRecording||it.isSaving||it.isAnalyzing }) return
        operation=viewModelScope.launch {
            try { runAnalysis(savedFolder(path)) } catch(error:Exception) { update { copy(error=error.message) } }
        }
    }
    private suspend fun runAnalysis(folder:File) {
        update { copy(isAnalyzing=true,error=null) }
        mutableState.update { it.copy(selectedTab=AppTab.DASHBOARD,analysis=null) }
        try {
            val result=analyzeRecording(getApplication(),folder)
            mutableState.update { it.copy(analysis=result,session=it.session.copy(isAnalyzing=false)) }
        } catch(error:CancellationException) { throw error }
        catch(error:Exception) { update { copy(isAnalyzing=false,error="CSV tersimpan; analisis belum berhasil: ${error.message}") } }
    }
    fun shareDataset(path:String?=state.value.session.outputPath) {
        if(state.value.session.let { it.isRecording||it.isSaving||it.isAnalyzing }) return
        if(path==null)return
        update { copy(isSaving=true,error=null) }
        viewModelScope.launch {
            try {
                val app=getApplication<Application>()
                val folder=savedFolder(path)
                val zip=withContext(Dispatchers.IO) {
                    val output=File(File(app.cacheDir,"dataset_exports").apply { mkdirs() },"${folder.name}.zip")
                    ZipOutputStream(output.outputStream()).use { stream ->
                        folder.walkTopDown().filter { it.isFile }.forEach { file ->
                            require(file.canonicalFile.toPath().startsWith(folder.canonicalFile.toPath()))
                            stream.putNextEntry(ZipEntry("${folder.name}/${file.relativeTo(folder).invariantSeparatorsPath}"))
                            file.inputStream().use { it.copyTo(stream) }; stream.closeEntry()
                        }
                    }; output
                }
                val uri=FileProvider.getUriForFile(app,"${app.packageName}.datasets",zip)
                val intent=Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM,uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData=android.content.ClipData.newRawUri("Dataset",uri) }
                app.startActivity(Intent.createChooser(intent,"Ekspor dataset").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch(error:Exception) { update { copy(error="Ekspor gagal: ${error.message}") } }
            finally { update { copy(isSaving=false) } }
        }
    }
    private fun savedFolder(path:String):File {
        val root=File(getApplication<Application>().getExternalFilesDir(null),"datasets").canonicalFile
        val folder=File(path).canonicalFile
        require(folder.parentFile==root && folder.isDirectory) { "Folder sesi tidak valid" }
        return folder
    }
    fun refreshDatasets() {
        viewModelScope.launch {
            val datasets=withContext(Dispatchers.IO) {
                File(getApplication<Application>().getExternalFilesDir(null),"datasets").listFiles().orEmpty()
                    .filter { it.isDirectory }.sortedByDescending { it.lastModified() }.take(100).mapNotNull { folder ->
                        runCatching {
                            val json=JSONObject(File(folder,"metadata.json").readText())
                            SavedDataset(folder.absolutePath,json.getString("subjectId"),json.optString("label"),json.optString("startedAt"),json.optLong("packetCount"),json.optString("status","legacy"))
                        }.getOrNull()
                    }
            }
            mutableState.update { it.copy(datasets=datasets) }
        }
    }
    private fun update(change: SessionRecorderState.()->SessionRecorderState) { mutableState.update { it.copy(session=it.session.change()) } }
    override fun onCleared() {
        ticker?.cancel(); repository.stop()
        // Closing the UI never labels an interrupted recording complete.
        runBlocking(Dispatchers.IO) { runCatching { recorder.stop("interrupted") } }
        super.onCleared()
    }
}
