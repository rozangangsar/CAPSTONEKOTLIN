package com.example.smart_insole_gait_app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity:ComponentActivity() {
    private var model:SmartInsoleViewModel?=null
    private val permissions=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if(grants.values.all { it })model?.resumeSensors()
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val vm:SmartInsoleViewModel=viewModel()
            SideEffect { model=vm }
            InsoleTheme { SmartInsoleApp(vm,::requestPermissions) }
        }
        requestPermissions()
    }
    private fun requestPermissions() {
        val needed=if(Build.VERSION.SDK_INT>=31)arrayOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if(needed.any { ContextCompat.checkSelfPermission(this,it)!=PackageManager.PERMISSION_GRANTED })permissions.launch(needed)
        else model?.resumeSensors()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun SmartInsoleApp(vm:SmartInsoleViewModel=viewModel(),requestPermissions:()->Unit={}) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context=androidx.compose.ui.platform.LocalContext.current
    DisposableEffect(state.session.isRecording) {
        val window=(context as? android.app.Activity)?.window
        if(state.session.isRecording)window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    val destinations=listOf(AppTab.HOME to Icons.Outlined.Sensors,AppTab.CALIBRATION to Icons.Outlined.Tune,
        AppTab.SESSION to Icons.Outlined.RadioButtonChecked,AppTab.DASHBOARD to Icons.Outlined.History)
    Scaffold(containerColor=InsolePaper,topBar={
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal=22.dp,vertical=14.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Image(painterResource(R.drawable.ic_insole_brand),contentDescription=null,modifier=Modifier.width(22.dp).height(40.dp))
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text("Smart Insole",style=MaterialTheme.typography.titleSmall)
                    Text("Capstone D-07 DTETI UGM - BRIN",style=MaterialTheme.typography.labelSmall,color=InsoleMuted)
                }
            }
            Spacer(Modifier.height(16.dp));Text(state.selectedTab.title,style=MaterialTheme.typography.headlineLarge)
        }
    },bottomBar={
        NavigationBar(containerColor=InsoleSurface,tonalElevation=0.dp) {
            destinations.forEach { (tab,icon) -> NavigationBarItem(selected=state.selectedTab==tab,onClick={vm.selectTab(tab)},
                icon={Icon(icon,null)},label={Text(tab.label)},
                colors=NavigationBarItemDefaults.colors(selectedIconColor=InsoleBlue,selectedTextColor=InsoleBlue,
                    indicatorColor=Color(0xFFE6EFFC),unselectedIconColor=InsoleMuted,unselectedTextColor=InsoleMuted)) }
        }
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding),contentPadding=PaddingValues(start=18.dp,end=18.dp,bottom=20.dp),
            verticalArrangement=Arrangement.spacedBy(16.dp)) {
            item {
                Row(Modifier.fillMaxWidth().background(Color(0xFFE1ECFD),RoundedCornerShape(10.dp)).padding(12.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Bluetooth,null,tint=InsoleBlue,modifier=Modifier.size(17.dp));Spacer(Modifier.width(8.dp))
                    Text(state.pipeline.message,style=MaterialTheme.typography.bodyMedium,modifier=Modifier.weight(1f))
                    val permission=if(Build.VERSION.SDK_INT>=31)Manifest.permission.BLUETOOTH_SCAN else Manifest.permission.ACCESS_FINE_LOCATION
                    if(ContextCompat.checkSelfPermission(context,permission)!=PackageManager.PERMISSION_GRANTED)TextButton(onClick=requestPermissions,contentPadding=PaddingValues(horizontal=6.dp)) { Text("Izin BLE") }
                }
            }
            if(state.session.error!=null)item { Text(state.session.error!!,color=InsoleError,style=MaterialTheme.typography.bodyMedium) }
            when(state.selectedTab) {
                AppTab.HOME -> {
                    // Import/replay retained in ReplayPreview.kt; disabled for the live hardware app.
                    // item { InsoleSection { ReplayPreview(state.pipeline,state.session.isRecording) } }
                    if(state.replayFolder!=null)item { Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick=vm::toggleReplay){Text(if(state.replayPlaying)"Jeda" else "Lanjutkan")}
                        TextButton(onClick={vm.analyzeDataset(state.replayFolder!!)}){Text("Klasifikasi")}
                        TextButton(onClick=vm::stopReplay){Text("Kembali live")}
                    } }
                    item { InsoleSection { LiveSensorPanel(state.pipeline) } }
                    item {
                        Button(onClick={vm.selectTab(AppTab.SESSION)},enabled=state.replayFolder==null,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                            Text(if(state.session.isRecording)"Lihat rekaman aktif" else "Siapkan rekaman")
                        }
                    }
                    item { Diagnostics(state.pipeline) }
                }
                AppTab.CALIBRATION -> {
                    item { CalibrationControls(state,vm::startCalibration) }
                    item { WifiSettings(vm, state.session.isRecording || state.replayFolder != null) }
                }
                AppTab.SESSION -> {
                    item { RecordingControls(state,vm) }
                }
                AppTab.DASHBOARD -> {
                    item { AnalysisPanel(state,vm) }
                    item { Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text("Riwayat sesi",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
                        TextButton(onClick=vm::refreshDatasets) { Text("Muat ulang") }
                    } }
                    if(state.datasets.isEmpty())item { Text("Rekaman pertamamu akan muncul di sini.",color=InsoleMuted) }
                    items(state.datasets.size,key={state.datasets[it].folder}) { index ->
                        val dataset=state.datasets[index]
                        InsoleSection {
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                                Text(dataset.subject,style=MaterialTheme.typography.titleSmall)
                                Text(dataset.activity,style=MaterialTheme.typography.bodySmall,color=InsoleMuted)
                            }
                            Text(displayDate(dataset.startedAt),style=MaterialTheme.typography.bodySmall,color=InsoleMuted)
                            Spacer(Modifier.height(8.dp))
                            Text("${dataset.packets} paket",style=MaterialTheme.typography.bodyMedium)
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick={vm.analyzeDataset(dataset.folder)},enabled=dataset.status=="complete" && !state.session.isAnalyzing && !state.session.isRecording && !state.session.isSaving) { Text("Klasifikasi") }
                                TextButton(onClick={vm.replayDataset(dataset.folder)},enabled=dataset.status=="complete" && !state.session.isRecording && !state.session.isAnalyzing && !state.session.isSaving) { Text("Replay") }
                                TextButton(onClick={vm.shareDataset(dataset.folder)},enabled=!state.session.isAnalyzing && !state.session.isRecording && !state.session.isSaving) { Text("Ekspor ZIP") }
                                if(dataset.status!="complete")Text("Sesi parsial",color=InsoleMuted,style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun CalibrationControls(state:SmartInsoleUiState,start:(CalibrationKind)->Unit) {
    val cal=state.pipeline.calibration
    val locked=state.session.let { it.isRecording||it.isSaving||it.isAnalyzing } || cal.active!=null
    val live=state.pipeline.leftLive!=null || state.pipeline.rightLive!=null
    InsoleSection {
        Text("Persiapan sebelum merekam",style=MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp));Text("Letakkan insole diam, tanpa beban.",color=InsoleMuted)
        Spacer(Modifier.height(18.dp))
        for(kind in CalibrationKind.values().filter { it==CalibrationKind.PRESSURE || AcquisitionConfig.IMU_ENABLED }) {
            val profiles=if(kind==CalibrationKind.PRESSURE)cal.pressure else cal.imu
            OutlinedButton(onClick={start(kind)},enabled=!locked&&live,modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),shape=RoundedCornerShape(10.dp)) {
                Icon(if(kind==CalibrationKind.PRESSURE)Icons.Outlined.Adjust else Icons.Outlined.MyLocation,null,modifier=Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp));Column(Modifier.weight(1f),horizontalAlignment=Alignment.Start) {
                    Text(if(kind==CalibrationKind.PRESSURE)"Kalibrasi tekanan" else "Kalibrasi IMU")
                    Text(if(profiles.isEmpty())"Belum diambil" else profiles.keys.joinToString(" & ") { if(it==InsoleSide.LEFT)"Kiri" else "Kanan" }+" tersimpan",style=MaterialTheme.typography.bodySmall,color=InsoleMuted)
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        if(cal.active!=null) { LinearProgressIndicator(progress={cal.progress},modifier=Modifier.fillMaxWidth());Spacer(Modifier.height(10.dp)) }
        Text(if(state.session.isRecording)"Kalibrasi terkunci selama rekaman." else cal.message,style=MaterialTheme.typography.bodyMedium,color=InsoleMuted)
        Spacer(Modifier.height(10.dp))
        Disclosure("Tentang kalibrasi") {
            Text("BLE belum mengirim raw FDC. Kalibrasi tekanan mengambil titik nol respons firmware, bukan kalibrasi gaya/kPa. Ulangi tombol yang sama untuk mengganti profil setelah berhasil.",style=MaterialTheme.typography.bodySmall)
            Text("Kalibrasi IMU mengurangi bias giroskop. Gravitasi akselerometer tetap dipertahankan. Profil hanya berlaku selama koneksi perangkat ini.",style=MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable private fun RecordingControls(state:SmartInsoleUiState,vm:SmartInsoleViewModel) {
    val session=state.session
    val locked=session.isRecording||session.isSaving||session.isAnalyzing
    InsoleSection {
        OutlinedTextField(session.subjectId,vm::setSubjectId,enabled=!locked,label={Text("ID subjek")},singleLine=true,modifier=Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        Text("Aktivitas",style=MaterialTheme.typography.bodySmall,color=InsoleMuted)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            for((value,label)in listOf("walking" to "Berjalan","standing" to "Berdiri","TEST_ONLY" to "Uji")) {
                FilterChip(selected=session.label==value,onClick={vm.setLabel(value)},enabled=!locked,label={Text(label)})
            }
        }
        Disclosure("Catatan sesi") { OutlinedTextField(session.notes,vm::setNotes,enabled=!locked,label={Text("Catatan")},modifier=Modifier.fillMaxWidth()) }
        Spacer(Modifier.height(22.dp))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.Bottom) {
            Text("%02d:%02d".format(session.elapsed.toMinutes(),session.elapsed.seconds%60),style=MaterialTheme.typography.headlineLarge)
            Text("${session.sampleCount} paket",style=MaterialTheme.typography.bodySmall,color=InsoleMuted)
        }
        Spacer(Modifier.height(18.dp))
        Button(onClick=vm::toggleRecording,enabled=!session.isSaving&&!session.isAnalyzing&&state.pipeline.calibration.active==null&&(session.isRecording||state.pipeline.leftLive!=null||state.pipeline.rightLive!=null),modifier=Modifier.fillMaxWidth().heightIn(min=50.dp),
            colors=ButtonDefaults.buttonColors(containerColor=if(session.isRecording)InsoleError else InsoleBlue)) {
            Icon(if(session.isRecording)Icons.Outlined.StopCircle else Icons.Outlined.FiberManualRecord,null,modifier=Modifier.size(19.dp));Spacer(Modifier.width(9.dp))
            Text(if(session.isSaving)"Menyimpan…" else if(session.isAnalyzing)"Menganalisis…" else if(session.isRecording)"Stop & analisis" else "Mulai rekam")
        }
        if(session.outputPath!=null && !session.isRecording) {
            OutlinedButton(onClick={vm.shareDataset()},enabled=!locked,modifier=Modifier.fillMaxWidth()) { Text("Ekspor dataset ZIP") }
        }
        Spacer(Modifier.height(10.dp));Text("Data asli disimpan. Analisis berjalan setelah Stop.",style=MaterialTheme.typography.bodySmall,color=InsoleMuted)
    }
}

@Composable private fun AnalysisPanel(state:SmartInsoleUiState,vm:SmartInsoleViewModel) {
    val result=state.analysis
    InsoleSection {
        when {
            state.session.isAnalyzing -> { LinearProgressIndicator(Modifier.fillMaxWidth());Spacer(Modifier.height(16.dp));Text("Membaca jejak langkah…",style=MaterialTheme.typography.titleMedium);Text("Rekaman sudah tersimpan.",color=InsoleMuted) }
            result==null -> { Text("Hasil menunggu langkahmu.",style=MaterialTheme.typography.titleMedium);Spacer(Modifier.height(8.dp));Text("Rekam sesi, lalu pilih Stop & analisis.",color=InsoleMuted) }
            else -> {
                Text("1D-CNN",color=InsoleBlue,style=MaterialTheme.typography.labelMedium)
                Text(when(result.prediction.label) { "NORMAL"->"Normal";"ABNORMAL"->"Abnormal";else->"Data belum cukup" },style=MaterialTheme.typography.headlineLarge,modifier=Modifier.padding(vertical=12.dp))
                if(result.windows.isEmpty())Text(result.quality?.message ?: "Butuh kedua insole, sinkronisasi dan data berjalan valid.",color=InsoleMuted)
                else {
                    StatusLine("Jendela dianalisis",result.windows.size.toString())
                    StatusLine("Rata-rata skor abnormal",result.prediction.abnormalProbability?.let { "%.1f%%".format(it*100) } ?: "—")
                    ResultTimeline(result.windows)
                }
                OutlinedButton(onClick={vm.shareDataset(result.folder)},enabled=!state.session.isSaving&&!state.session.isRecording,modifier=Modifier.fillMaxWidth()) { Text("Ekspor hasil & dataset") }
                if (result.findings.isNotEmpty()) Disclosure("Analisis pola langkah") {
                    result.findings.forEach { Text(it,style=MaterialTheme.typography.bodySmall) }
                }
                result.quality?.let { quality ->
                    Disclosure("Kualitas data") {
                        StatusLine("Jendela valid",quality.validWindows.toString()+" dari "+quality.possibleWindows)
                        StatusLine("Cakupan","%.1f%%".format(quality.coveragePercent))
                        StatusLine("Gerak valid","%.2f detik".format(quality.observedMotionSeconds))
                        StatusLine("Model",result.modelVersion)
                    }
                }
            }
        }
    }
}

@Composable fun Disclosure(title:String,content:@Composable ColumnScope.()->Unit) {
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick={expanded=!expanded},contentPadding=PaddingValues(0.dp)) {
        Text(title,modifier=Modifier.weight(1f),color=InsoleMuted)
        Icon(if(expanded)Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,null,tint=InsoleMuted)
    }
    if(expanded)Column(verticalArrangement=Arrangement.spacedBy(8.dp),content=content)
}
@Composable fun StatusLine(label:String,value:String) { Row(Modifier.fillMaxWidth().padding(vertical=4.dp),horizontalArrangement=Arrangement.SpaceBetween) {
    Text(label,style=MaterialTheme.typography.bodySmall,color=InsoleMuted,modifier=Modifier.weight(1f));Text(value,style=MaterialTheme.typography.bodySmall,fontWeight=FontWeight.SemiBold)
} }
@Composable private fun Diagnostics(p:PipelineSnapshot) {
    InsoleSection {
        Disclosure("Koneksi & detail sensor") {
            StatusLine("Sinkronisasi",p.syncQuality.name)
            for(device in listOf(p.leftDevice,p.rightDevice)) {
                Text(if(device.side==InsoleSide.LEFT)"Kiri" else "Kanan",style=MaterialTheme.typography.titleSmall)
                StatusLine("Perangkat",device.deviceId ?: "Belum terhubung")
                StatusLine("Laju paket","%.1f Hz".format(device.statistics.effectiveSampleRateHz))
                StatusLine("Celah urutan",device.statistics.lostPackets.toString())
            }

        }
    }
}
private fun displayDate(value:String)=runCatching { DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm",Locale.forLanguageTag("id")).withZone(ZoneId.systemDefault()).format(Instant.parse(value)) }.getOrDefault(value)

@Composable private fun WifiSettings(vm: SmartInsoleViewModel, locked: Boolean) {
    var code by remember { mutableStateOf("") }
    var scanError by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scanner = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val scanned = result.data?.getStringExtra("code")
        if (result.resultCode == android.app.Activity.RESULT_OK && scanned != null) {
            code = scanned
            scanError = false
        } else scanError = result.data?.getBooleanExtra("cameraUnavailable", false) == true
    }
    var expanded by remember { mutableStateOf(false) }
    var ssid by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val results by vm.wifiResults.collectAsStateWithLifecycle()
    val busy = results.values.any { it == "Mengatur…" || it == "Menunggu" }
    InsoleSection {
        TextButton(onClick = { expanded = !expanded; password = "" }) { Text("Pengaturan Wi-Fi insole") }
        if (expanded) {
            OutlinedButton(onClick = { runCatching { scanner.launch(android.content.Intent(context, PairScannerActivity::class.java).putExtra("scanStarted", android.os.SystemClock.elapsedRealtime())) }.onFailure { scanError = true } },
                enabled = !locked && !busy) { Text("Pindai QR set") }
            if (scanError) Text("QR belum terbaca. Coba lagi atau ketik kode.",color=InsoleError)
            OutlinedTextField(code, { code = it.filter { c -> c in '0'..'9' }.take(6) },
                label = { Text("Kode pasangan") }, singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword),
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
            OutlinedButton(onClick = { vm.configureWifi("", "", code); code = "" },
                enabled = !locked && !busy && code.length == 6) { Text("Pasangkan kedua insole") }
            OutlinedTextField(ssid, { ssid = it }, label = { Text("Nama Wi-Fi (SSID)") }, singleLine = true)
            OutlinedTextField(password, { password = it }, label = { Text("Kata sandi Wi-Fi") }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password))
            Button(onClick = { vm.configureWifi(ssid, password); password = "" },
                enabled = !locked && !busy && ssid.toByteArray().size in 1..32 && password.toByteArray().size in 8..63 &&
                        !ssid.contains(0.toChar()) && !password.contains(0.toChar())) { Text("Kirim ke insole") }
            results.forEach { (side, message) ->
                Text((if (side == InsoleSide.LEFT) "Kiri" else "Kanan") + ": " + message)
            }
        }
    }
}
