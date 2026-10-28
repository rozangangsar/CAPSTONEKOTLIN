package com.example.smart_insole_gait_app

import android.app.Instrumentation
import android.os.Bundle
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import android.accessibilityservice.AccessibilityServiceInfo
import kotlin.math.*

/** Device-only engineering check: real recorder CSV -> actual TFLite -> saved result. */
class PipelineInstrumentation:Instrumentation() {
    private var captureScreens=false
    override fun onCreate(arguments:Bundle?) { captureScreens=arguments?.getString("screenshots")=="true";super.onCreate(arguments); start() }
    override fun onStart() {
        val report=Bundle()
        var folder:File?=null
        val recorder=DatasetRecorder(targetContext)
        try {
            runBlocking {
                folder=recorder.start(RecordingMetadata("DEMO-APKTEST","synthetic-${System.nanoTime()}","SIMULATED-walking","Synthetic instrumentation check, not research"))
                repeat(300) { index ->
                    val timestamp=1_000_000_000L+index*33_333_333L
                    val packets=InsoleSide.values().mapIndexed { side,foot ->
                        val response=(100+800*max(0.0,sin(index/30.0*2*PI+side*PI))).toInt()
                        RawSensorPacket("demo-${foot.name}",foot,index.toLong(),index*33_333L,List(8){response},listOf(0,0,16384,0,0,0),timestamp)
                    }
                    packets.forEach { recorder.appendPacket(it) }
                    recorder.append(ProcessedSynchronizedFrame(SynchronizedFrame(timestamp,
                        MappedSensorSample(packets[0],timestamp),MappedSensorSample(packets[1],timestamp),true,true,0.0),
                        ContactState.FOOT_FLAT,ContactState.FOOT_FLAT,null,null,0,0,ActivityState.WALKING,true,Prediction()))
                }
                recorder.stop()
                File(folder,"received_packets.csv").bufferedReader().use { reader ->
                    val rows=csvRows(reader).iterator();val header=rows.next();val first=rows.next()
                    check(first[header.indexOf("ground_truth_label")].isEmpty())
                    check(first[header.indexOf("activity_label")]=="SIMULATED-walking")
                    check(first[header.indexOf("cal1")].isEmpty())
                }
                val result=analyzeRecording(targetContext,folder!!)
                check(result.windows.isNotEmpty()) { "No valid walking windows" }
                check(result.prediction.label in listOf("NORMAL","ABNORMAL"))
                check(result.prediction.abnormalProbability!! in 0.0..1.0)
                check(JSONObject(File(folder,"metadata.json").readText()).getString("status")=="complete")
                val saved=folder!!.listFiles()!!.filter { it.isDirectory }.flatMap { it.listFiles().orEmpty().toList() }
                check(saved.any { it.name=="result.json" })
                report.putString("stream","PASS: real TFLite, ${result.windows.size} windows, ${result.prediction.label}")
            }
            if(!captureScreens) { finish(android.app.Activity.RESULT_OK,report);return }
            startActivitySync(Intent(targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            waitForIdleSync()
            uiAutomation.serviceInfo=uiAutomation.serviceInfo.apply {
                flags=flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            }
            fun click(text:String):Boolean {
                val roots=uiAutomation.windows.mapNotNull { it.root }+listOfNotNull(uiAutomation.rootInActiveWindow)
                val node=roots.flatMap { it.findAccessibilityNodeInfosByText(text) }.firstOrNull() ?: return false
                var target:AccessibilityNodeInfo?=node
                while(target?.isClickable==false)target=target?.parent
                return target?.performAction(AccessibilityNodeInfo.ACTION_CLICK)==true
            }
            // Cold-start emulator can show a system-server ANR over the app; wait instead of closing it.
            if(click("Wait"))waitForIdleSync()
            val qa=File(targetContext.getExternalFilesDir(null),"ui-qa").apply { mkdirs() }
            fun screenshot(name:String) {
                Thread.sleep(600)
                uiAutomation.takeScreenshot()?.let { bitmap -> File(qa,"$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) };bitmap.recycle() }
            }
            screenshot("sensors")
            for ((label,name) in listOf("Kalibrasi" to "calibration","Rekam" to "recording","Hasil" to "results")) {
                check(click(label)) { "Tab $label tidak dapat dibuka; windows=${uiAutomation.windows.map { it.title }}" }
                waitForIdleSync();screenshot(name)
            }
            report.putString("ui","PASS: sensor, calibration, recording, results tabs")
            finish(android.app.Activity.RESULT_OK,report)
        } catch(error:Throwable) {
            report.putString("stream",error.stackTraceToString());finish(android.app.Activity.RESULT_CANCELED,report)
        } finally {
            runBlocking { runCatching { recorder.stop("error") } }
            // Only the unique synthetic folder created by this check is removed.
            folder?.takeIf { it.name.startsWith("synthetic-") }?.deleteRecursively()
        }
    }
}
