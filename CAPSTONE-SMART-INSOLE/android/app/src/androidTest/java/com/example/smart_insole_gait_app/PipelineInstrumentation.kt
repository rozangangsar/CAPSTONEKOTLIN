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

/** Device-only engineering check: real recorder CSV -> 15-channel CNN -> saved result. */
class PipelineInstrumentation:Instrumentation() {
    private var parity=false
    private var vaultOnly=false
    private var captureScreens=false
    override fun onCreate(arguments:Bundle?) { parity=arguments?.getString("parity")=="true";vaultOnly=arguments?.getString("vault")=="true";captureScreens=arguments?.getString("screenshots")=="true";super.onCreate(arguments); start() }
    override fun onStart() {
        val report=Bundle()
        if (parity) {
            // Exercise the release analysis path. Only pre-provisioned, de-identified CSV
            // fixtures in test cache are read. Real recordings and SQLite are not touched.
            val input=File(targetContext.cacheDir,"d07-parity-v2.zip")
            val response=File(targetContext.cacheDir,"d07-output-v2.zip")
            try {
                val records=java.util.zip.ZipFile(input)
                records.use { archive ->
                    java.util.zip.ZipOutputStream(response.outputStream().buffered()).use { output ->
                        val ids=archive.entries().asSequence().map { it.name.substringBefore('/') }
                            .filter { it.matches(Regex("[0-9]{2}")) }.distinct().sorted().toList()
                        require(ids.isNotEmpty())
                        for (id in ids) {
                            val dir=java.nio.file.Files.createTempDirectory(targetContext.cacheDir.toPath(),"parity-").toFile()
                            try {
                                for (name in listOf("metadata.json","received_packets.csv","synchronized_frames.csv")) {
                                    val entry=archive.getEntry(id+"/"+name) ?: continue
                                    check(entry.size in 0..30_000_000)
                                    archive.getInputStream(entry).use { source ->
                                        File(dir,name).outputStream().use { source.copyTo(it) }
                                    }
                                }
                                runBlocking { analyzePressureRecording(targetContext,dir) }
                                val result=dir.listFiles()!!.single { it.isDirectory && it.name.startsWith("analysis-") }
                                for (name in listOf("result.json","predictions.csv","events.csv")) {
                                    output.putNextEntry(java.util.zip.ZipEntry(id+"/"+name))
                                    File(result,name).inputStream().use { it.copyTo(output) }
                                    output.closeEntry()
                                }
                            } finally {
                                dir.deleteRecursively()
                            }
                        }
                        report.putString("parity","PASS "+ids.size+" records")
                    }
                }
                finish(android.app.Activity.RESULT_OK,report)
            } catch (error:Throwable) {
                report.putString("error",error.stackTraceToString())
                finish(android.app.Activity.RESULT_CANCELED,report)
            }
            return
        }
        var folder:File?=null
        val recorder=DatasetRecorder(targetContext)
        val vault=SessionVault.get(targetContext)
        try {
            runBlocking {
                folder=recorder.start(RecordingMetadata("DEMO-APKTEST","synthetic-${System.nanoTime()}","SIMULATED-walking","Synthetic instrumentation check, not research"))
                repeat(650) { index ->
                    val timestamp=1_000_000_000L+index*AcquisitionConfig.SAMPLE_PERIOD_NS
                    val packets=InsoleSide.values().mapIndexed { side,foot ->
                        val response=(100+800*max(0.0,sin(index/AcquisitionConfig.SAMPLING_RATE_HZ.toDouble()*2*PI+side*PI))).toInt()
                        RawSensorPacket("demo-${foot.name}",foot,index.toLong(),index*(AcquisitionConfig.SAMPLE_PERIOD_NS/1000),List(8){response},emptyList(),timestamp)
                    }
                    packets.forEach { recorder.appendPacket(it) }
                    recorder.append(ProcessedSynchronizedFrame(SynchronizedFrame(timestamp,
                        MappedSensorSample(packets[0],timestamp),MappedSensorSample(packets[1],timestamp),true,true,0.0),
                        ContactState.FOOT_FLAT,ContactState.FOOT_FLAT,null,null,0,0,ActivityState.WALKING,true,Prediction()))
                }
                recorder.stop()
                vault.text(folder!!,"received_packets.csv").reader().buffered().use { reader ->
                    val rows=csvRows(reader).iterator();val header=rows.next();val first=rows.next()
                    check(first[header.indexOf("ground_truth_label")].isEmpty())
                    check(first[header.indexOf("activity_label")]=="SIMULATED-walking")
                    check(first[header.indexOf("cal1")].isEmpty())
                    check(first[header.indexOf("imu_ax")].isEmpty())
                }
                val sessionMeta=JSONObject(vault.text(folder!!,"metadata.json"))
                check(sessionMeta.getInt("sourceSamplingRateHz")==50)
                check(sessionMeta.getInt("samplingRateHz")==50)
                check(vault.text(folder!!,"received_packets.csv").lineSequence().filter { it.isNotEmpty() }.toList().size==1301)
                val frames=csvRows(vault.text(folder!!,"synchronized_frames.csv").reader()).drop(1).toList()
                check(frames.size==650)
                check(frames.zipWithNext().all { (a,b) -> b[0].toLong()-a[0].toLong()==20_000_000L })
                val result=analyzePressureRecording(targetContext,folder!!)
                check(result.windows.isNotEmpty()) { "No valid walking windows" }
                check(result.prediction.label in listOf("NORMAL","ABNORMAL"))
                check(result.prediction.abnormalProbability!! in 0.0..1.0)
                check(JSONObject(vault.text(folder!!,"metadata.json")).getString("status")=="complete")
                check(vault.sessions().contains(folder))
                check(parseReplay(vault.text(folder!!,"synchronized_frames.csv")).isNotEmpty())
                val bytes=java.io.ByteArrayOutputStream()
                java.util.zip.ZipOutputStream(bytes).use { vault.export(folder!!,it) }
                java.util.zip.ZipInputStream(bytes.toByteArray().inputStream()).use { archive ->
                    val names=mutableListOf<String>()
                    var entry=archive.nextEntry
                    while(entry!=null){names.add(entry.name);archive.closeEntry();entry=archive.nextEntry}
                    check(names.any { it.endsWith("/result.json") } && names.any { it.endsWith("/predictions.csv") })
                }
                report.putString("stream","PASS: pressure-only CNN, ${result.windows.size} windows, ${result.prediction.label}")
            }
            if(vaultOnly){finish(android.app.Activity.RESULT_OK,report);return}
            runBlocking {
                for(name in listOf("normal.zip","abnormal.zip")) {
                    val testFolder=File(targetContext.cacheDir,"pressure-test-${System.nanoTime()}").apply { mkdirs() }
                    try {
                        java.util.zip.ZipInputStream(context.assets.open(name)).use { zip ->
                            var entry=zip.nextEntry
                            while(entry!=null){
                                val filename=entry.name.substringAfterLast('/')
                                if(filename in listOf("metadata.json","synchronized_frames.csv","received_packets.csv"))File(testFolder,filename).outputStream().use { zip.copyTo(it) }
                                zip.closeEntry();entry=zip.nextEntry
                            }
                        }
                        val result=analyzePressureRecording(targetContext,testFolder)
                        val quality=checkNotNull(result.quality)
                        check((result.prediction.label!=null)==quality.accepted)
                        check(result.windows.size==if(quality.accepted)quality.motionWindows else 0)
                        check(result.modelVersion=="capstone-15-rms-v2")
                        check(result.findings.isNotEmpty())
                        report.putString(name,"PASS ${result.prediction.label} ${result.prediction.confidence} ${result.windows.size} windows")
                    } finally { testFolder.deleteRecursively() }
                }
            }
            if(!captureScreens) { folder?.takeIf { it.name.startsWith("synthetic-") }?.deleteRecursively(); finish(android.app.Activity.RESULT_OK,report);return }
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
