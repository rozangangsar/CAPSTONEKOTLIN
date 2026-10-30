package com.example.smart_insole_gait_app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*

@Composable fun ReplayPreview(live:PipelineSnapshot, recording:Boolean) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var frames by remember { mutableStateOf<List<PipelineSnapshot>>(emptyList()) }
    var index by remember { mutableStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var singleSide by remember { mutableStateOf(InsoleSide.LEFT) }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null)scope.launch {
            loading=true;playing=false
            try {
                val loaded=withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)!!.use { stream ->
                        val output=java.io.ByteArrayOutputStream()
                        val buffer=ByteArray(8192)
                        while(true) { val count=stream.read(buffer);if(count<0)break;require(output.size()+count<=30*1024*1024) { "Batas CSV 30 MB" };output.write(buffer,0,count) }
                        val bytes=output.toByteArray()
                        require(bytes.size<=30*1024*1024) { "Batas CSV 30 MB" }
                        parseReplay(bytes.toString(Charsets.UTF_8),singleSide)
                    }
                }
                frames=loaded;index=0;message="Replay CSV · ${loaded.size} sampel"
            } catch(e:Exception) { message=e.message ?: "CSV tidak dapat dibuka" }
            finally { loading=false }
        }
    }
    LaunchedEffect(playing,frames) {
        while(playing&&index<frames.lastIndex) {
            val wait=((frames[index+1].latestFrame!!.timestampNs-frames[index].latestFrame!!.timestampNs)/1_000_000).coerceAtLeast(1)
            delay(wait);index++
        }
        if(index==frames.lastIndex)playing=false
    }
    Column {
        Row {
            OutlinedButton(enabled=!recording&&!loading,onClick={picker.launch(arrayOf("text/*","application/octet-stream"))}) { Text(if(loading)"Membaca…" else "Impor data") }
            if(frames.isNotEmpty())TextButton(onClick={playing=false;frames=emptyList();message=""}) { Text("Kembali live") }
        }
        if(message.isNotEmpty())Text(message,style=MaterialTheme.typography.bodySmall)
        if(frames.isEmpty())TextButton(enabled=!loading,onClick={singleSide=if(singleSide==InsoleSide.LEFT)InsoleSide.RIGHT else InsoleSide.LEFT}) { Text("CSV satu kaki: ${if(singleSide==InsoleSide.LEFT)"kiri" else "kanan"}") }
        if(frames.isNotEmpty()) {
            Row {
                TextButton(onClick={if(index==frames.lastIndex)index=0;playing=!playing}) { Text(if(playing)"Jeda" else "Putar") }
                Slider(value=index.toFloat(),onValueChange={playing=false;index=it.toInt().coerceIn(0,frames.lastIndex)},valueRange=0f..frames.lastIndex.coerceAtLeast(1).toFloat())
            }
            val current=frames[index]
            val recent=frames.subList((index-350).coerceAtLeast(0),index+1)
            LiveSensorPanel(current.copy(
                leftHistory=recent.mapNotNull { f->f.leftLive?.let { LiveSensorPoint(f.latestFrame!!.timestampNs,it.sensorValues,it.sensorValues.map(Int::toDouble)) } },
                rightHistory=recent.mapNotNull { f->f.rightLive?.let { LiveSensorPoint(f.latestFrame!!.timestampNs,it.sensorValues,it.sensorValues.map(Int::toDouble)) } }))
        } else LiveSensorPanel(live)
    }
}

fun parseReplay(text:String,singleSide:InsoleSide=InsoleSide.LEFT):List<PipelineSnapshot> {
    val rows=csvRows(text.removePrefix("\uFEFF").reader()).iterator()
    require(rows.hasNext()) { "CSV kosong" }
    val header=rows.next()
    val combined="host_synchronized_timestamp_ns" in header
    val stamp=listOf("host_synchronized_timestamp_ns","android_receive_timestamp_ns","host_rx_us").firstOrNull { it in header }
        ?: throw IllegalArgumentException("Gunakan CSV ekspor HP atau laptop yang memiliki timestamp")
    val prefix=if("p1" in header)"p" else "sensor"
    val required=if(combined)listOf(stamp,"left_valid","right_valid")+listOf("left","right").flatMap { side->(1..8).map { "${side}_fsr$it" } } else listOf(stamp)+(1..8).map { "$prefix$it" }
    require(header.containsAll(required)) { "Kolom timestamp, validity, atau delapan kanal tidak lengkap" }
    var previous=-1L
    return rows.asSequence().mapIndexed { index,row ->
        require(row.size==header.size) { "Jumlah kolom salah pada baris ${index+2}" }
        fun get(key:String)=row[header.indexOf(key)]
        val timestamp=get(stamp).toLong().let { if(stamp.endsWith("_us"))Math.multiplyExact(it,1000L) else it }
        require(timestamp>=0&&timestamp>=previous) { "Timestamp mundur atau tidak valid" };previous=timestamp
        fun packet(side:InsoleSide):RawSensorPacket? {
            val key=side.name.lowercase()
            if(!combined) {
                val actual=if("side" in header)InsoleSide.valueOf(get("side").uppercase()) else singleSide
                if(side!=actual)return null
                if("sensor_valid_mask" in header&&get("sensor_valid_mask").toInt()!=255)return null
                if("sensor_data_valid" in header&&get("sensor_data_valid")=="false")return null
            }
            val valid=if(combined)get("${key}_valid") else "true"
            require(valid in listOf("true","false")) { "Validity tidak dikenali" }
            if(valid=="false")return null
            val values=(1..8).map { get(if(combined)"${key}_fsr$it" else "$prefix$it").toDouble().also { v->require(v.isFinite()&&v in 0.0..65535.0) { "Nilai sensor tidak valid" } }.toInt() }
            return RawSensorPacket("Replay",side,index.toLong(),timestamp/1000,values,emptyList(),timestamp)
        }
        val left=packet(InsoleSide.LEFT);val right=packet(InsoleSide.RIGHT)
        PipelineSnapshot(leftLive=left,rightLive=right,latestFrame=SynchronizedFrame(timestamp,null,null,left!=null,right!=null,0.0),message="Replay CSV")
    }.toList().also { require(it.isNotEmpty()) { "CSV tidak memiliki sampel" } }
}
