package com.example.smart_insole_gait_app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.max

@Composable fun LiveSensorPanel(pipeline:PipelineSnapshot) {
    var selected by remember { mutableStateOf(0) }
    var processed by remember { mutableStateOf(true) }
    var paused by remember { mutableStateOf(false) }
    var frozen by remember { mutableStateOf<Pair<List<LiveSensorPoint>,List<LiveSensorPoint>>?>(null) }
    fun displayedValues(packet: RawSensorPacket?, history: List<LiveSensorPoint>) = List(8) { i ->
        if (packet == null || packet.sensorValidMask and (1 shl i) == 0) null
        else if (processed) history.lastOrNull()?.filtered?.getOrNull(i)
        else packet.sensorValues.getOrNull(i)?.toDouble()
    }
    val leftValues = displayedValues(pipeline.leftLive, pipeline.leftHistory)
    val rightValues = displayedValues(pipeline.rightLive, pipeline.rightHistory)
    val colorMaximum = heatmapMaximum(leftValues + rightValues)
    Column {
        Text("Distribusi respons",style=MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilterChip(selected=processed,onClick={processed=true},label={Text("Diproses")})
            FilterChip(selected=!processed,onClick={processed=false},label={Text("Respons ESP")})
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(16.dp)) {
            for(side in InsoleSide.values()) {
                val packet=if(side==InsoleSide.LEFT)pipeline.leftLive else pipeline.rightLive
                val values=if(side==InsoleSide.LEFT)leftValues else rightValues
                Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(if(side==InsoleSide.LEFT)"Kaki kiri" else "Kaki kanan",style=MaterialTheme.typography.titleSmall)
                    Text(if(packet==null)"Menunggu" else if(packet.deviceId=="Replay")"Replay CSV" else if(packet.sensorValidMask==255)"Terhubung" else "${Integer.bitCount(packet.sensorValidMask)}/8 kanal valid",style=MaterialTheme.typography.labelSmall,color=if(packet==null)InsoleMuted else if(packet.sensorValidMask==255)InsoleTeal else InsoleError)
                    Spacer(Modifier.height(8.dp));Footprint(side,values,selected,colorMaximum)
                    Text(values[selected]?.let { "%.0f".format(it) } ?: "—",style=MaterialTheme.typography.titleLarge)
                    Text("counts",style=MaterialTheme.typography.labelSmall,color=InsoleMuted)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
            Text("0",style=MaterialTheme.typography.labelSmall,color=InsoleMuted)
            Canvas(Modifier.padding(horizontal=10.dp).width(105.dp).height(5.dp)) {
                drawRoundRect(Brush.horizontalGradient(listOf(Color(0xFFDCE9FC),InsoleBlue,Color(0xFF14969C))),cornerRadius=androidx.compose.ui.geometry.CornerRadius(5f,5f))
            }
            Text(if(colorMaximum>0.0)"%.1f counts".format(colorMaximum) else "Belum ada respons positif",style=MaterialTheme.typography.labelSmall,color=InsoleMuted)
        }
        Text("Skala otomatis kedua kaki. Warna terpekat = respons tertinggi saat ini.",style=MaterialTheme.typography.bodySmall,color=InsoleMuted)
        HorizontalDivider(Modifier.padding(vertical=18.dp),color=Color(0xFFE3EBF6))
        Text("Kanal ${selected+1} · ${location(selected)}",style=MaterialTheme.typography.titleSmall)
        for(group in (0..7).toList().chunked(4))Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            group.forEach { i -> FilterChip(selected=selected==i,onClick={selected=i},label={Text("${i+1}")},modifier=Modifier.weight(1f).heightIn(min=48.dp)) }
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("Kiri",color=InsoleBlue,style=MaterialTheme.typography.labelSmall)
            Text("  /  Kanan",color=InsoleTeal,style=MaterialTheme.typography.labelSmall)
            Spacer(Modifier.weight(1f))
            TextButton(onClick={paused=!paused;frozen=if(paused)pipeline.leftHistory to pipeline.rightHistory else null}) { Text(if(paused)"Lanjutkan" else "Jeda grafik") }
        }
        val left=if(paused)frozen?.first.orEmpty() else if(pipeline.leftLive==null)emptyList() else pipeline.leftHistory
        val right=if(paused)frozen?.second.orEmpty() else if(pipeline.rightLive==null)emptyList() else pipeline.rightHistory
        TrendChart(left,right,selected,processed)
        if(pipeline.leftLive==null&&pipeline.rightLive==null)Text("Grafik muncul saat insole mengirim data.",style=MaterialTheme.typography.bodySmall,color=InsoleMuted)
        Disclosure("Nilai sensor & IMU") {
            SensorLayout.positions.forEach { p ->
                val values=listOf(pipeline.leftLive to pipeline.leftHistory,pipeline.rightLive to pipeline.rightHistory).map { (packet,history) ->
                    if(packet==null||packet.sensorValidMask and (1 shl p.index)==0)"—" else
                    (if(processed)history.lastOrNull()?.filtered?.getOrNull(p.index) else packet.sensorValues.getOrNull(p.index)?.toDouble())?.let { "%.0f".format(it) } ?: "—"
                }
                StatusLine("${p.index+1} · ${p.channel}","${values[0]} / ${values[1]}")
            }
            for((name,packet) in listOf("Kiri" to pipeline.leftLive,"Kanan" to pipeline.rightLive)) {
                Text("IMU $name: "+(packet?.imuValues?.takeIf { it.size==6 }?.let { "accel ${it.take(3).joinToString()} / gyro ${it.drop(3).joinToString()}" } ?: "belum ada data valid"),style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable private fun Footprint(side:InsoleSide,values:List<Double?>,selected:Int,maximum:Double) {
    Canvas(Modifier.fillMaxWidth().height(255.dp).semantics { contentDescription="Heatmap ${if(side==InsoleSide.LEFT)"kiri" else "kanan"}. Nilai kanal ${selected+1}: ${values[selected]?.toInt() ?: "tidak tersedia"}. Semua nilai di bagian detail." }) {
        val w=size.width;val h=size.height
        fun x(v:Float)=w*if(side==InsoleSide.LEFT)v else 1f-v
        val outline=Path().apply {
            moveTo(x(.45f),h*.02f);cubicTo(x(.98f),-h*.02f,x(.95f),h*.31f,x(.80f),h*.43f)
            cubicTo(x(.61f),h*.66f,x(.88f),h*.94f,x(.59f),h*.99f)
            cubicTo(x(.18f),h*1.03f,x(.18f),h*.83f,x(.21f),h*.65f)
            cubicTo(x(.23f),h*.43f,x(.03f),h*.13f,x(.45f),h*.02f);close()
        }
        drawPath(outline,Color(0xFFEDF3FD))
        val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize=10.dp.toPx();textAlign=android.graphics.Paint.Align.CENTER }
        SensorLayout.positions.forEach { p ->
            val centre=Offset(x(p.x),h*p.y);val value=values[p.index]
            val strength=heatmapStrength(value,maximum)
            val base=if(value==null)Color(0xFFB9C7D8) else if(strength>.75f)Color(0xFF14969C) else InsoleBlue
            if(strength>0f)drawCircle(Brush.radialGradient(listOf(base.copy(alpha=.82f*strength),base.copy(alpha=0f)),centre,26.dp.toPx()),26.dp.toPx(),centre)
            drawCircle(if(selected==p.index)InsoleBlue else InsoleSurface,11.dp.toPx(),centre)
            drawCircle(if(selected==p.index)InsoleBlue else Color(0xFFB8CDEB),11.dp.toPx(),centre,style=Stroke(1.dp.toPx()))
            paint.color=(if(selected==p.index)InsoleSurface else InsoleInk).toArgb()
            drawContext.canvas.nativeCanvas.drawText("${p.index+1}",centre.x,centre.y+3.5.dp.toPx(),paint)
        }
        drawPath(outline,Color(0xFFB8CDEB),style=Stroke(1.dp.toPx()))
    }
}

@Composable private fun TrendChart(left:List<LiveSensorPoint>,right:List<LiveSensorPoint>,index:Int,processed:Boolean) {
    Canvas(Modifier.fillMaxWidth().height(140.dp).semantics { contentDescription="Respons kanal ${index+1}, kiri biru dan kanan teal, 10 detik terakhir. Nilai numerik ada di detail." }) {
        fun value(p:LiveSensorPoint)=if(processed)p.filtered.getOrNull(index) else p.values.getOrNull(index)?.takeIf { it>=0 }?.toDouble()
        val end=maxOf(left.lastOrNull()?.timestampNs ?: 0,right.lastOrNull()?.timestampNs ?: 0)
        val values=(left+right).mapNotNull(::value)
        val low=minOf(0.0,values.minOrNull() ?: 0.0);val high=max(200.0,values.maxOrNull() ?: 1.0)*1.05
        repeat(4) { val y=size.height*it/3;drawLine(Color(0xFFE1EAF7),Offset(0f,y),Offset(size.width,y)) }
        for((points,color)in listOf(left to InsoleBlue,right to InsoleTeal)) {
            var previous:Pair<Long,Offset>?=null
            for(point in points) {
                val v=value(point)
                if(v==null||end-point.timestampNs>10_000_000_000L) { previous=null;continue }
                val xy=Offset(size.width*(1-(end-point.timestampNs)/10_000_000_000f),size.height*(1-(v-low)/(high-low)).toFloat())
                previous?.let { (t,pos) -> if(point.timestampNs-t in 1..150_000_000L)drawLine(color,pos,xy,2.dp.toPx(),StrokeCap.Round) }
                previous=point.timestampNs to xy
            }
        }
    }
}

@Composable fun ResultTimeline(windows:List<WindowPrediction>) {
    val start=windows.firstOrNull()?.endNs ?: 0L;val end=windows.lastOrNull()?.endNs ?: 1L
    Canvas(Modifier.fillMaxWidth().padding(vertical=15.dp).height(100.dp).semantics { contentDescription="Skor abnormal per jendela. Nilai tersedia di detail jendela dan CSV ekspor." }) {
        drawLine(Color(0xFFBDCADC),Offset(0f,size.height/2),Offset(size.width,size.height/2))
        var previous:Pair<Long,Offset>?=null
        windows.forEach { row ->
            val score=row.prediction.abnormalProbability ?: return@forEach
            val xy=Offset((row.endNs-start).toFloat()/(end-start).coerceAtLeast(1)*size.width,(1-score).toFloat()*size.height)
            previous?.let { (t,pos) -> if(row.endNs-t<=1_000_000_000)drawLine(InsoleBlue,pos,xy,2.dp.toPx()) }
            previous=row.endNs to xy
        }
    }
    Disclosure("Nilai per jendela") {
        windows.take(30).forEach { StatusLine("%.1f s".format((it.endNs-start)/1e9),"%.1f%%".format((it.prediction.abnormalProbability ?: 0.0)*100)) }
        if(windows.size>30)Text("Seluruh jendela tersedia di CSV ekspor.",style=MaterialTheme.typography.bodySmall)
    }
}
private fun location(i:Int)=listOf("Tumit","Tengah telapak","Depan luar","Dekat tumit","Pangkal depan dalam","Ujung depan dalam","Pangkal depan luar","Tengah depan")[i]
