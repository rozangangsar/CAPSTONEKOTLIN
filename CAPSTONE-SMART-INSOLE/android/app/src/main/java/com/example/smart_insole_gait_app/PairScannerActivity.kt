package com.example.smart_insole_gait_app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import android.os.SystemClock
import android.util.Log
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.Result
import com.journeyapps.barcodescanner.Decoder
import com.journeyapps.barcodescanner.Size
import com.journeyapps.barcodescanner.camera.CenterCropStrategy
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.CameraPreview

import com.journeyapps.barcodescanner.ViewfinderView

class PairScannerActivity : ComponentActivity() {
    private lateinit var camera: BarcodeView
    private var active = false
    private var consumed = false
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) unavailable() else if (active) camera.resume()
    }

    private fun unavailable() {
        setResult(Activity.RESULT_CANCELED, Intent().putExtra("cameraUnavailable", true))
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        camera = object : BarcodeView(this) {
            override fun calculateFramingRect(container: android.graphics.Rect, surface: android.graphics.Rect): android.graphics.Rect {
                val visible = android.graphics.Rect(container)
                if (!visible.intersect(surface)) return super.calculateFramingRect(container, surface)
                visible.inset((visible.width() * 0.03f).toInt(), (visible.height() * 0.03f).toInt())
                return visible
            }
        }
        camera.cameraSettings.focusMode = com.journeyapps.barcodescanner.camera.CameraSettings.FocusMode.CONTINUOUS
        val tapTime = intent.getLongExtra("scanStarted", SystemClock.elapsedRealtime())
        var firstFrame = 0L
        var frames = 0
        camera.previewScalingStrategy = object : CenterCropStrategy() {
            override fun getBestPreviewSize(sizes: MutableList<Size>, desired: Size?): Size {
                val target = desired?.scaleFit(if (desired.width >= desired.height) Size(1600,720) else Size(720,1600))
                return super.getBestPreviewSize(sizes, target)
            }
        }
        camera.decoderFactory = com.journeyapps.barcodescanner.DecoderFactory { hints ->
            val reader = MultiFormatReader()
            reader.setHints(hints + mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true))
            object : Decoder(reader) {
                override fun decode(source: LuminanceSource): Result? {
                    if (frames++ == 0) firstFrame = SystemClock.elapsedRealtime()
                    return super.decode(source)
                }
            }
        }
        root.addView(camera, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val finder = ViewfinderView(this, null)
        finder.setCameraPreview(camera)
        root.addView(finder, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val pad = (18 * resources.displayMetrics.density).toInt()
        val hint = TextView(this).apply {
            text = "Arahkan kamera ke QR set Smart Insole"
            setTextColor(Color.WHITE)
            setBackgroundColor(0xC0203036.toInt())
            setPadding(pad,pad,pad,pad)
            gravity = Gravity.CENTER
        }
        root.addView(hint, FrameLayout.LayoutParams(MATCH_PARENT,-2,Gravity.BOTTOM))
        root.addView(Button(this).apply {
            text = "Kembali"
            setOnClickListener { finish() }
        }, FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.START).apply { setMargins(pad,pad,pad,pad) })
        setContentView(root)
        camera.addStateListener(object : CameraPreview.StateListener {
            override fun cameraError(error: Exception) = unavailable()
            override fun previewSized() {}
            override fun previewStarted() {}
            override fun previewStopped() {}
            override fun cameraClosed() {}
        })
        val pattern = Regex("smartinsole://pair/D07[?]code=([0-9]{6})")
        camera.decodeContinuous { result ->
            if (!consumed) {
                val code = pattern.matchEntire(result.text.orEmpty())?.groupValues?.get(1)
                if (code != null) {
                    consumed = true
                    val now = SystemClock.elapsedRealtime()
                    Log.i("InsoleScan", "tapToResultMs="+(now-tapTime)+" firstFrameToResultMs="+(now-firstFrame)+" frames="+frames)
                    camera.stopDecoding()
                    setResult(Activity.RESULT_OK, Intent().putExtra("code",code))
                    finish()
                } else hint.text = "QR tidak sesuai. Arahkan kamera ke QR set Smart Insole."
            }
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            permission.launch(Manifest.permission.CAMERA)
    }
    override fun onResume() {
        super.onResume()
        active = true
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) camera.resume()
    }
    override fun onPause() {
        active = false
        camera.pause()
        super.onPause()
    }
}
