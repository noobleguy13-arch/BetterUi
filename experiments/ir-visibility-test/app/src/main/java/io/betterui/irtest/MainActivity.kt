package io.betterui.irtest

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CaptureRequest
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Tests one question: can the front camera see the proximity sensor's own infrared light?
 *
 * The proximity emitter only runs while some app listens to the sensor, so this activity
 * switches its listener on and off and measures the brightness of the centre of the
 * front-camera frame in each state, with exposure and white balance locked. A real IR
 * glow shows up as a brightness gap between "emitter on" and "emitter off".
 *
 * Limits: another client (Samsung's own services) may keep the emitter running while our
 * listener is off, and the emitter pulses for microseconds, so a null result is possible
 * even with a weak IR-cut filter. The app reports what it measured, not what it hopes.
 */
@OptIn(ExperimentalCamera2Interop::class)
class MainActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var sensorManager: SensorManager
    private var proximity: Sensor? = null
    @Volatile private var emitterOn = false
    private var lastDistance = Float.NaN
    private var proxEvents = 0

    private lateinit var previewView: PreviewView
    private lateinit var boostView: ImageView
    private lateinit var graph: GraphView
    private lateinit var infoText: TextView
    private lateinit var resultText: TextView
    private lateinit var emitterBtn: Button
    private lateinit var abBtn: Button
    private lateinit var lockBtn: Button
    private lateinit var blackoutBtn: Button

    private var camera: Camera? = null
    private var aeLocked = false
    private var blackout = false
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    // A/B test state, written on main thread, read by analyzer.
    private data class Sample(val t: Long, val mean: Double, val on: Boolean)
    private val samples = ArrayList<Sample>()
    @Volatile private var abRunning = false
    @Volatile private var lastSwitchAt = 0L
    private var abSwitchesLeft = 0

    @Volatile private var lastMean = 0.0
    private var boostBitmap: Bitmap? = null
    private var boostPixels: IntArray? = null

    private val requestCamera =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startCamera() else infoText.text = "Camera permission is needed for this test."
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()

        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        proximity = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        updateInfo()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) startCamera() else requestCamera.launch(Manifest.permission.CAMERA)
    }

    override fun onResume() {
        super.onResume()
        setEmitter(true)
    }

    override fun onPause() {
        super.onPause()
        stopAb(report = false)
        setEmitter(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.shutdown()
    }

    // ---------- UI ----------

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
    }

    private fun mono(size: Float) = TextView(this).apply {
        typeface = Typeface.MONOSPACE
        textSize = size
        setTextColor(Color.WHITE)
        setShadowLayer(4f, 0f, 0f, Color.BLACK)
    }

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        root.addView(previewView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 96, 24, 48)
        }

        infoText = mono(11f)
        column.addView(infoText)

        boostView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.DKGRAY)
        }
        val boostLabel = mono(11f).apply {
            text = "Boosted centre crop (gain x8 around the mean): a faint IR glow shows here first"
        }
        column.addView(boostLabel)
        column.addView(boostView, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        graph = GraphView(this)
        column.addView(graph, LinearLayout.LayoutParams(MATCH_PARENT, 220))

        resultText = mono(12f).apply { setPadding(0, 12, 0, 12) }
        column.addView(resultText)

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        emitterBtn = button("Emitter") { setEmitter(!emitterOn) }
        lockBtn = button("Lock exposure") { setAeLock(!aeLocked) }
        row1.addView(emitterBtn); row1.addView(lockBtn)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        abBtn = button("Run A/B test (30 s)") { if (abRunning) stopAb(true) else startAb() }
        blackoutBtn = button("Dark screen") { setBlackout(!blackout) }
        row2.addView(abBtn); row2.addView(blackoutBtn)

        column.addView(row1); column.addView(row2)
        root.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.TOP))
        setContentView(root)

        resultText.text = "Hold the phone 10-20 cm from your face in a dim room, then tap Run A/B test."
        refreshButtons()
    }

    private fun refreshButtons() {
        emitterBtn.text = if (emitterOn) "Emitter: ON" else "Emitter: OFF"
        lockBtn.text = if (aeLocked) "Exposure: LOCKED" else "Exposure: auto"
        abBtn.text = if (abRunning) "Stop A/B test" else "Run A/B test (30 s)"
        blackoutBtn.text = if (blackout) "Screen: dark" else "Screen: normal"
    }

    private fun updateInfo() {
        val p = proximity
        val sensorLine = if (p == null) {
            "No TYPE_PROXIMITY sensor exposed to apps."
        } else {
            "Proximity: ${p.name}\nVendor: ${p.vendor}  v${p.version}\n" +
                "maxRange ${p.maximumRange} cm  res ${p.resolution}  power ${p.power} mA\n" +
                "wake-up ${p.isWakeUpSensor}  minDelay ${p.minDelay} us"
        }
        val all = sensorManager.getSensorList(Sensor.TYPE_ALL)
            .filter { it.name.contains("prox", true) || it.name.contains("light", true) }
            .joinToString("\n") { " - ${it.name} (${it.vendor})" }
        infoText.text = "$sensorLine\n" +
            "Reading: ${if (lastDistance.isNaN()) "-" else "$lastDistance cm"}  events $proxEvents\n" +
            "Centre brightness (Y): ${"%.2f".format(lastMean)}\n" +
            "Light/prox sensors on this phone:\n$all"
    }

    // ---------- proximity emitter ----------

    private fun setEmitter(on: Boolean) {
        val p = proximity ?: run { emitterOn = false; refreshButtons(); return }
        if (on && !emitterOn) {
            sensorManager.registerListener(this, p, SensorManager.SENSOR_DELAY_FASTEST)
        } else if (!on && emitterOn) {
            sensorManager.unregisterListener(this, p)
        }
        emitterOn = on
        lastSwitchAt = SystemClock.uptimeMillis()
        refreshButtons()
    }

    override fun onSensorChanged(event: SensorEvent) {
        lastDistance = event.values[0]
        proxEvents++
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    // ---------- camera ----------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(analysisExecutor, ::analyze)
            provider.unbindAll()
            camera = provider.bindToLifecycle(
                this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis
            )
        }, ContextCompat.getMainExecutor(this))
        ui.post(object : Runnable {
            override fun run() {
                updateInfo()
                ui.postDelayed(this, 250)
            }
        })
    }

    private fun setAeLock(lock: Boolean) {
        val cam = camera ?: return
        Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(
            CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, lock)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, lock)
                .build()
        )
        aeLocked = lock
        refreshButtons()
    }

    private fun setBlackout(on: Boolean) {
        // The screen itself lights your face. Dark mode hides the live preview and dims the
        // panel so the only light change between A and B is the proximity emitter.
        blackout = on
        previewView.visibility = if (on) View.INVISIBLE else View.VISIBLE
        window.attributes = window.attributes.apply {
            screenBrightness = if (on) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        refreshButtons()
    }

    @SuppressLint("UnsafeOptInUsageError")
    private fun analyze(image: ImageProxy) {
        try {
            val plane = image.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val pixStride = plane.pixelStride
            val w = image.width
            val h = image.height
            // Centre 40% of the frame: where your face is.
            val x0 = (w * 0.3).toInt(); val x1 = (w * 0.7).toInt()
            val y0 = (h * 0.3).toInt(); val y1 = (h * 0.7).toInt()
            var sum = 0L
            var n = 0
            for (y in y0 until y1 step 2) {
                val row = y * rowStride
                for (x in x0 until x1 step 2) {
                    sum += buf.get(row + x * pixStride).toInt() and 0xFF
                    n++
                }
            }
            val mean = sum.toDouble() / n
            lastMean = mean
            val now = SystemClock.uptimeMillis()
            val on = emitterOn

            // Boosted view: 160 px wide crop, contrast stretched around the mean.
            val bw = 160
            val bh = ((y1 - y0).toDouble() / (x1 - x0) * bw).toInt().coerceAtLeast(1)
            val px = boostPixels?.takeIf { it.size == bw * bh } ?: IntArray(bw * bh).also { boostPixels = it }
            for (by in 0 until bh) {
                val sy = y0 + by * (y1 - y0) / bh
                val row = sy * rowStride
                for (bx in 0 until bw) {
                    val sx = x0 + bx * (x1 - x0) / bw
                    val v = buf.get(row + sx * pixStride).toInt() and 0xFF
                    val g = (128 + (v - mean) * 8).toInt().coerceIn(0, 255)
                    px[by * bw + bx] = Color.rgb(g, g, g)
                }
            }
            val rotation = image.imageInfo.rotationDegrees

            ui.post {
                val bmp = boostBitmap?.takeIf { it.width == bw && it.height == bh }
                    ?: Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { boostBitmap = it }
                bmp.setPixels(px, 0, bw, 0, 0, bw, bh)
                boostView.setImageBitmap(bmp)
                boostView.rotation = rotation.toFloat()
                boostView.scaleX = -1f // mirror like a selfie
                graph.add(mean, on)
                if (abRunning && now - lastSwitchAt > SETTLE_MS) samples.add(Sample(now, mean, on))
            }
        } finally {
            image.close()
        }
    }

    // ---------- A/B test ----------

    private fun startAb() {
        if (proximity == null) {
            resultText.text = "This phone exposes no proximity sensor to apps: nothing to test."
            return
        }
        samples.clear()
        setAeLock(true)
        abRunning = true
        abSwitchesLeft = AB_HALF_CYCLES
        setEmitter(true)
        resultText.text = "A/B running: keep still. Emitter toggles every ${HALF_CYCLE_MS / 1000.0} s."
        refreshButtons()
        ui.postDelayed(abTick, HALF_CYCLE_MS)
    }

    private val abTick = object : Runnable {
        override fun run() {
            if (!abRunning) return
            abSwitchesLeft--
            if (abSwitchesLeft <= 0) { stopAb(report = true); return }
            setEmitter(!emitterOn)
            ui.postDelayed(this, HALF_CYCLE_MS)
        }
    }

    private fun stopAb(report: Boolean) {
        if (!abRunning) return
        abRunning = false
        ui.removeCallbacks(abTick)
        setEmitter(true)
        setAeLock(false)
        refreshButtons()
        if (report) resultText.text = verdict()
    }

    private fun verdict(): String {
        val on = samples.filter { it.on }.map { it.mean }
        val off = samples.filter { !it.on }.map { it.mean }
        if (on.size < 10 || off.size < 10) return "Not enough frames (on ${on.size}, off ${off.size}). Try again."
        fun stats(v: List<Double>): Pair<Double, Double> {
            val m = v.average()
            val sd = sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1))
            return m to sd
        }
        val (mOn, sOn) = stats(on)
        val (mOff, sOff) = stats(off)
        val delta = mOn - mOff
        val se = sqrt(sOn * sOn / on.size + sOff * sOff / off.size)
        val z = if (se > 0) delta / se else 0.0
        val seen = delta > 0 && z > 4 && delta > 0.5
        val head = when {
            seen -> "YES: the camera sees extra light while the emitter runs."
            abs(z) > 4 && delta < 0 -> "Inconclusive: darker with emitter on (drift or movement)."
            else -> "NO: no measurable IR. The IR-cut filter blocks it, or the pulses are too short."
        }
        return "$head\n" +
            "on  ${"%.2f".format(mOn)} ±${"%.2f".format(sOn)} (${on.size} frames)\n" +
            "off ${"%.2f".format(mOff)} ±${"%.2f".format(sOff)} (${off.size} frames)\n" +
            "delta ${"%.2f".format(delta)}  z ${"%.1f".format(z)}  (YES needs z > 4 and delta > 0.5)"
    }

    companion object {
        private const val HALF_CYCLE_MS = 1500L
        private const val AB_HALF_CYCLES = 20 // 20 x 1.5 s = 30 s
        private const val SETTLE_MS = 400L
    }
}
