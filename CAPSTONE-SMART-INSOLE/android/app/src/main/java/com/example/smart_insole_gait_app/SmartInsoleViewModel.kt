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
    HOME("Live preview", "Sensor"), CALIBRATION("Persiapan sensor", "Kalibrasi"),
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
    val replayFolder: String? = null, val replayPlaying: Boolean = false,
)

class SmartInsoleViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = LiveSensorRepository(application, viewModelScope)
    private val vault=SessionVault.get(application)
    private val recorder = DatasetRecorder(application)
    private val mutableState = MutableStateFlow(SmartInsoleUiState())
    val state = mutableState.asStateFlow()
    private var ticker: Job? = null
    private var operation: Job? = null
    private var replayJob: Job? = null
    private var liveSnapshot = PipelineSnapshot()
    init {
        repository.onPacket = { measurement ->
            if(state.value.session.isRecording) persist { recorder.appendPacket(measurement.packet,measurement.derived) }
        }
        repository.onFrame = { frame -> if(state.value.session.isRecording) persist { recorder.append(frame) } }
        viewModelScope.launch { repository.snapshot.collect { snapshot -> liveSnapshot=snapshot; if(state.value.replayFolder==null)mutableState.update { it.copy(pipeline=snapshot) } } }
        repository.start()
        refreshDatasets()
    }
    private val mutableWifi = MutableStateFlow<Map<InsoleSide,String>>(emptyMap())
    val wifiResults = mutableWifi.asStateFlow()
    private var wifiJob: Job? = null
    fun configureWifi(ssid: String, password: String, pin: String? = null) {
        if (state.value.session.let { it.isRecording || it.isSaving || it.isAnalyzing } || state.value.replayFolder != null || wifiJob?.isActive == true) return
        val name = ssid.toByteArray()
        val key = password.toByteArray()
        if (pin != null && !Regex("[0-9]{6}").matches(pin)) return
        if (pin == null && (name.size !in 1..32 || key.size !in 8..63 || 0.toByte() in name || 0.toByte() in key)) return
        val frame = byteArrayOf(name.size.toByte()) + name + key
        key.fill(0)
        wifiJob = viewModelScope.launch {
            try {
                mutableWifi.value = InsoleSide.values().associateWith { "Menunggu" }
                for (side in InsoleSide.values()) {
                    mutableWifi.update { it + (side to "Mengatur�") }
                    val result = repository.configureWifi(side, frame,pin)
                    mutableWifi.update { it + (side to result) }
                }
            } finally { frame.fill(0) }
        }
    }
    fun resumeSensors() = repository.start()
    fun selectTab(tab: AppTab) { mutableState.update { it.copy(selectedTab=tab) }; if(tab==AppTab.DASHBOARD)refreshDatasets() }
    fun setSubjectId(value:String) { if(!state.value.session.isRecording) update { copy(subjectId=value.take(64),error=null) } }
    fun setLabel(value:String) { if(!state.value.session.isRecording) update { copy(label=value.take(64),error=null) } }
    fun setNotes(value:String) { if(!state.value.session.isRecording) update { copy(notes=value.take(2000),error=null) } }
    fun startCalibration(kind: CalibrationKind) {
        if(state.value.replayFolder!=null || state.value.session.let { it.isRecording || it.isSaving || it.isAnalyzing }) return
        update { copy(error=null) }
        runCatching { repository.startCalibration(kind) }.onFailure { error -> update { copy(error=error.message) } }
    }
    fun toggleRecording() {
        if(state.value.replayFolder!=null)return
        if(state.value.session.let { it.isSaving || it.isAnalyzing } || state.value.pipeline.calibration.active!=null) return
        if(state.value.session.isRecording) stopRecording() else startRecording()
    }
    private fun startRecording() {
        if (wifiJob?.isActive == true) { update { copy(error="Tunggu pengaturan Wi-Fi selesai") }; return }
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
    fun replayDataset(path: String) {
        if(state.value.session.let { it.isRecording || it.isSaving || it.isAnalyzing })return
        replayJob?.cancel()
        replayJob=viewModelScope.launch {
            try {
                val folder=savedFolder(path)
                val frames=withContext(Dispatchers.IO) {
                    val input=loadPressureRecording(folder, vault.takeIf { it.owns(folder) })
                    require(input.isNotEmpty()) { "Tidak ada frame sinkron untuk diputar ulang." }
                    input
                }
                val metadata=JSONObject(withContext(Dispatchers.IO){vault.text(folder,"metadata.json")})
                val baseline=metadata.optJSONObject("calibration")?.optJSONObject("pressure")
                val histories=listOf(ArrayDeque<LiveSensorPoint>(),ArrayDeque<LiveSensorPoint>())
                val gait=listOf(AdaptivePressureGait(InsoleSide.LEFT),AdaptivePressureGait(InsoleSide.RIGHT))
                val gaitStates=mutableListOf(GaitSideState(),GaitSideState())
                mutableState.update { it.copy(replayFolder=path,replayPlaying=true,selectedTab=AppTab.HOME,analysis=null) }
                var previousTimestamp:Long?=null
                for((index,sample) in frames.withIndex()) {
                    ensureActive()
                    while(!state.value.replayPlaying)delay(50)
                    val timestamp=sample.timestampNs
                    fun packetFor(side: InsoleSide, values: List<Float>?): RawSensorPacket? =
                        values?.let { RawSensorPacket("Replay",side,index.toLong(),timestamp/1000,it.map(Float::toInt),emptyList(),timestamp) }
                    val left=packetFor(InsoleSide.LEFT,sample.observedLeft)
                    val right=packetFor(InsoleSide.RIGHT,sample.observedRight)
                    val frame=PipelineSnapshot(leftLive=left,rightLive=right,latestFrame=SynchronizedFrame(
                        timestamp,null,null,left!=null,right!=null,0.0))
                    previousTimestamp?.let { delay(((timestamp-it)/1_000_000).coerceIn(1,1000)) }
                    previousTimestamp=timestamp
                    for((side,packet) in listOf(frame.leftLive,frame.rightLive).withIndex()) {
                        val profile=baseline?.optJSONObject(InsoleSide.values()[side].name)?.optJSONArray("baseline")
                        val response=packet?.sensorValues?.mapIndexed { c,v -> v-(profile?.optDouble(c)?:0.0) }
                        val observed=if (side==0) sample.observedLeft else sample.observedRight
                        val result=gait[side].process(timestamp,observed?.map(Float::toDouble))
                        gaitStates[side]=gaitStates[side].copy(contactState=result.state,lastEvent=result.event?:gaitStates[side].lastEvent,cycleCount=gaitStates[side].cycleCount+if(result.completedCycle!=null)1 else 0)
                        histories[side].addLast(LiveSensorPoint(timestamp,packet?.sensorValues?:List(8){-1},response?.map { maxOf(0.0,it) }?:List(8){null}))
                        while(histories[side].size>500)histories[side].removeFirst()
                    }
                    if(index%5==0 || index==frames.lastIndex)mutableState.update { it.copy(pipeline=frame.copy(
                        leftHistory=histories[0].toList(),rightHistory=histories[1].toList(),
                        leftGait=gaitStates[0],rightGait=gaitStates[1],message="Terhubung")) }
                }
                mutableState.update { it.copy(replayPlaying=false) }
            } catch(error:CancellationException){throw error}
            catch(error:Exception){stopReplay();update { copy(error=error.message) }}
        }
    }
    fun toggleReplay(){
        val path=state.value.replayFolder ?: return
        if(replayJob?.isActive!=true)replayDataset(path)
        else mutableState.update { it.copy(replayPlaying=!it.replayPlaying) }
    }
    fun stopReplay(){
        replayJob?.cancel();replayJob=null
        mutableState.update { it.copy(replayFolder=null,replayPlaying=false,pipeline=liveSnapshot) }
    }

    fun analyzeDataset(path:String) {
        if(state.value.session.let { it.isRecording||it.isSaving||it.isAnalyzing }) return
        operation=viewModelScope.launch {
            try { runAnalysis(savedFolder(path)) } catch(error:Exception) { update { copy(error=error.message) } }
        }
    }
    private suspend fun runAnalysis(folder:File) {
        mutableState.update { it.copy(replayPlaying=false) }
        update { copy(isAnalyzing=true,error=null) }
        mutableState.update { it.copy(selectedTab=AppTab.DASHBOARD,analysis=null) }
        try {
            val result=analyzePressureRecording(getApplication(),folder)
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
                        if(vault.owns(folder))vault.export(folder,stream) else folder.walkTopDown().filter { it.isFile }.forEach { file ->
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
        if(vault.owns(folder))return folder
        require(folder.parentFile==root && folder.isDirectory) { "Folder sesi tidak valid" }
        return folder
    }
    fun refreshDatasets() {
        viewModelScope.launch {
            val datasets=withContext(Dispatchers.IO) {
                (vault.sessions() + File(getApplication<Application>().getExternalFilesDir(null),"datasets").listFiles().orEmpty().filter { it.isDirectory }.sortedByDescending { it.lastModified() }).take(100).mapNotNull { folder ->
                        runCatching {
                            val json=JSONObject(vault.text(folder,"metadata.json"))
                            SavedDataset(folder.absolutePath,json.getString("subjectId"),json.optString("label"),json.optString("startedAt"),json.optLong("packetCount"),json.optString("status","legacy"))
                        }.getOrNull()
                    }
            }
            mutableState.update { it.copy(datasets=datasets) }
        }
    }
    private fun update(change: SessionRecorderState.()->SessionRecorderState) { mutableState.update { it.copy(session=it.session.change()) } }
    override fun onCleared() {
        ticker?.cancel(); replayJob?.cancel(); repository.stop()
        // Closing the UI never labels an interrupted recording complete.
        runBlocking(Dispatchers.IO) { runCatching { recorder.stop("interrupted") } }
        super.onCleared()
    }
}
