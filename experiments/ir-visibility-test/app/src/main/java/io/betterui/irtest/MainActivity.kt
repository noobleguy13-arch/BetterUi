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
import android.content.ClipData
import android.content.ClipboardManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.widget.Toast
import androidx.camera.camera2.interop.Camera2CameraInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.graphics.drawable.GradientDrawable
import android.widget.Button
import android.widget.CheckBox
import android.widget.ScrollView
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
    /** Every light, proximity, palm and brightness sensor the phone exposes to apps. */
    private var candidates: List<Sensor> = emptyList()
    private val selected = LinkedHashSet<Sensor>()
    private val registered = HashSet<Sensor>()
    private val readings = HashMap<Sensor, String>()
    private val eventCounts = HashMap<Sensor, Int>()
    private val failed = HashSet<Sensor>()
    private val checkBoxes = HashMap<Sensor, CheckBox>()
    private lateinit var allBox: CheckBox
    private lateinit var sensorList: LinearLayout
    @Volatile private var emitterOn = false

    private lateinit var luminator: View
    @Volatile private var luminatorOn = false
    private lateinit var luminatorBtn: Button
    private lateinit var abLumBtn: Button
    private lateinit var sweepBtn: Button

    private enum class Source { SENSORS, LUMINATOR }
    @Volatile private var abSource = Source.SENSORS
    private var abDone: ((String) -> Unit)? = null
    private var sweepQueue = ArrayDeque<Sensor>()
    private val sweepLines = ArrayList<String>()
    private var sweepRestore: Set<Sensor> = emptySet()
    private var sweeping = false

    private lateinit var previewView: PreviewView
    private lateinit var boostView: ImageView
    private lateinit var graph: GraphView
    private lateinit var infoText: TextView
    private lateinit var resultText: TextView
    private lateinit var emitterBtn: Button
    private lateinit var abBtn: Button
    private lateinit var lockBtn: Button
    private lateinit var blackoutBtn: Button
    private lateinit var copyBtn: Button

    private var camera: Camera? = null
    private enum class Exposure { AUTO, LOCKED, MANUAL_MAX }
    private var exposure = Exposure.AUTO
    private var manualSupported = false
    private var manualExpNs = 0L
    private var manualIso = 0
    private var blackout = false
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    // A/B test state, written on main thread, read by analyzer.
    private data class Sample(val t: Long, val mean: Double, val red: Double, val on: Boolean)
    private val samples = ArrayList<Sample>()
    @Volatile private var abRunning = false
    @Volatile private var lastSwitchAt = 0L
    private var abSwitchesLeft = 0

    @Volatile private var lastMean = 0.0
    @Volatile private var lastRed = 0.0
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
        val nameHit = Regex("prox|light|palm|bright|lux|ir", RegexOption.IGNORE_CASE)
        candidates = sensorManager.getSensorList(Sensor.TYPE_ALL).filter {
            it.type == Sensor.TYPE_PROXIMITY || it.type == Sensor.TYPE_LIGHT || nameHit.containsMatchIn(it.name)
        }.distinctBy { it.name + it.type + it.vendor }
        proximity?.let { selected.add(it) }
        buildSensorList()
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
        sweeping = false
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

        // Luminator: a small white panel just under the front camera. OLED black pixels emit
        // nothing, so with the rest of the screen black only this window lights your face.
        luminator = View(this).apply {
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 48f }
            visibility = View.GONE
        }
        val side = (resources.displayMetrics.widthPixels * 0.5f).toInt()
        root.addView(luminator, FrameLayout.LayoutParams(side, side, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = 110
        })

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 96, 24, 48)
        }

        infoText = mono(10f)
        column.addView(infoText)

        allBox = CheckBox(this).apply {
            text = "All sensors"
            setTextColor(Color.WHITE)
            setOnCheckedChangeListener { _, checked ->
                if (sweeping) return@setOnCheckedChangeListener
                selected.clear()
                if (checked) selected.addAll(candidates) else proximity?.let { selected.add(it) }
                syncChecks()
                if (emitterOn) setEmitter(true)
            }
        }
        column.addView(allBox)
        sensorList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(ScrollView(this).apply { addView(sensorList) }, LinearLayout.LayoutParams(MATCH_PARENT, 300))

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

        fun row(vararg b: Button) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            b.forEach { addView(it) }
        }
        emitterBtn = button("Sensors") { setEmitter(!emitterOn) }
        lockBtn = button("Exposure") { cycleExposure() }
        abBtn = button("A/B sensors") { if (abRunning) cancelAll() else startAb(Source.SENSORS, AB_HALF_CYCLES) { showResult(it) } }
        sweepBtn = button("Test each sensor") { if (sweeping) cancelAll() else startSweep() }
        luminatorBtn = button("Luminator") { setLuminator(!luminatorOn) }
        abLumBtn = button("A/B luminator") { if (abRunning) cancelAll() else startAb(Source.LUMINATOR, AB_HALF_CYCLES) { showResult(it) } }
        blackoutBtn = button("Dark screen") { setBlackout(!blackout) }
        copyBtn = button("Copy result") { copyResult() }
        val lockLumBtn = button("Lock screen luminator: setup") {
            startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        val lockLumToggle = button("") {}
        fun lockText() = "Lock luminator: " + if (LuminatorService.enabled(this)) "ON" else "OFF"
        lockLumToggle.text = lockText()
        lockLumToggle.setOnClickListener {
            LuminatorService.setEnabled(this, !LuminatorService.enabled(this))
            lockLumToggle.text = lockText()
        }
        column.addView(row(emitterBtn, lockBtn))
        column.addView(row(abBtn, sweepBtn))
        column.addView(row(luminatorBtn, abLumBtn))
        column.addView(row(blackoutBtn, copyBtn))
        column.addView(row(lockLumBtn, lockLumToggle))
        root.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.TOP))
        setContentView(root)

        resultText.text = "Dim room, phone 10-20 cm from your face, Dark screen on. Then: A/B sensors, Test each sensor, or A/B luminator."
        refreshButtons()
    }

    private fun refreshButtons() {
        emitterBtn.text = if (emitterOn) "Sensors: ON (${registered.size})" else "Sensors: OFF"
        luminatorBtn.text = if (luminatorOn) "Luminator: ON" else "Luminator: OFF"
        abLumBtn.text = if (abRunning && abSource == Source.LUMINATOR) "Stop" else "A/B luminator"
        sweepBtn.text = if (sweeping) "Stop sweep" else "Test each sensor"
        lockBtn.text = when (exposure) {
            Exposure.AUTO -> "Exposure: auto"
            Exposure.LOCKED -> "Exposure: locked"
            Exposure.MANUAL_MAX -> "Exposure: MAX (long)"
        }
        abBtn.text = if (abRunning && abSource == Source.SENSORS && !sweeping) "Stop" else "A/B sensors"
        blackoutBtn.text = if (blackout) "Screen: dark" else "Screen: normal"
    }

    private fun buildSensorList() {
        sensorList.removeAllViews()
        checkBoxes.clear()
        for (sn in candidates) {
            val cb = CheckBox(this).apply {
                textSize = 11f
                setTextColor(Color.WHITE)
                isChecked = sn in selected
                setOnCheckedChangeListener { _, checked ->
                    if (sweeping) return@setOnCheckedChangeListener
                    if (checked) selected.add(sn) else selected.remove(sn)
                    if (emitterOn) setEmitter(true)
                }
            }
            checkBoxes[sn] = cb
            sensorList.addView(cb)
        }
        if (candidates.isEmpty()) sensorList.addView(mono(11f).apply { text = "No light or proximity sensors exposed to apps." })
    }

    private fun syncChecks() {
        for ((sn, cb) in checkBoxes) if (cb.isChecked != (sn in selected)) cb.isChecked = sn in selected
    }

    private fun updateInfo() {
        for ((sn, cb) in checkBoxes) {
            val state = when {
                sn in failed -> "refused"
                sn in registered -> "${readings[sn] ?: "-"}  (${eventCounts[sn] ?: 0} ev)"
                else -> "off"
            }
            cb.text = "${sn.name} [${sn.stringType.substringAfterLast('.')}]  $state"
        }
        val p = proximity
        infoText.text = (if (p == null) "No default proximity sensor.\n" else
            "Default proximity: ${p.name} (${p.vendor}) max ${p.maximumRange} cm, ${p.power} mA\n") +
            "Centre luma ${"%.2f".format(lastMean)}  red ${"%.2f".format(lastRed)}\n" +
            "Manual exposure: ${if (manualSupported) "${manualExpNs / 1_000_000} ms, ISO $manualIso" else "not offered by this camera"}"
    }

    // ---------- sensors (emitters) ----------

    private fun setEmitter(on: Boolean) {
        val want: Set<Sensor> = if (on) selected.toSet() else emptySet()
        for (sn in registered.toList()) if (sn !in want) {
            sensorManager.unregisterListener(this, sn)
            registered.remove(sn)
        }
        for (sn in want) if (sn !in registered) {
            val ok = try {
                sensorManager.registerListener(this, sn, SensorManager.SENSOR_DELAY_FASTEST)
            } catch (e: Exception) { false }
            if (ok) { registered.add(sn); failed.remove(sn) } else failed.add(sn)
        }
        emitterOn = on
        lastSwitchAt = SystemClock.uptimeMillis()
        refreshButtons()
    }

    override fun onSensorChanged(event: SensorEvent) {
        readings[event.sensor] = event.values.take(3).joinToString(" ") { "%.1f".format(it) }
        eventCounts[event.sensor] = (eventCounts[event.sensor] ?: 0) + 1
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    // ---------- luminator ----------

    private fun setLuminator(on: Boolean) {
        luminatorOn = on
        luminator.visibility = if (on) View.VISIBLE else View.GONE
        if (on) previewView.visibility = View.INVISIBLE
        applyBrightness()
        lastSwitchAt = SystemClock.uptimeMillis()
        refreshButtons()
    }

    /** Full panel brightness while the luminator mode is in use; black pixels stay off. */
    private fun applyBrightness() {
        val lumMode = luminatorOn || (abRunning && abSource == Source.LUMINATOR)
        window.attributes = window.attributes.apply {
            screenBrightness = when {
                lumMode -> 1f
                blackout -> 0.01f
                else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        }
        previewView.visibility = if (blackout || lumMode) View.INVISIBLE else View.VISIBLE
    }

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
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(analysisExecutor, ::analyze)
            provider.unbindAll()
            camera = provider.bindToLifecycle(
                this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis
            )
            readManualRange()
        }, ContextCompat.getMainExecutor(this))
        ui.post(object : Runnable {
            override fun run() {
                updateInfo()
                ui.postDelayed(this, 250)
            }
        })
    }

    private fun readManualRange() {
        val info = Camera2CameraInfo.from(camera?.cameraInfo ?: return)
        val caps = info.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
        val expRange = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val isoRange = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        manualSupported = caps?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true &&
            expRange != null && isoRange != null
        if (manualSupported) {
            // Long exposure integrates many short IR pulses into one frame: the best shot at
            // catching light that leaks past the IR-cut filter.
            manualExpNs = minOf(expRange!!.upper, 100_000_000L)
            manualIso = isoRange!!.upper
        }
    }

    private fun cycleExposure() {
        applyExposure(
            when (exposure) {
                Exposure.AUTO -> Exposure.LOCKED
                Exposure.LOCKED -> if (manualSupported) Exposure.MANUAL_MAX else Exposure.AUTO
                Exposure.MANUAL_MAX -> Exposure.AUTO
            }
        )
    }

    private fun applyExposure(mode: Exposure) {
        val cam = camera ?: return
        val b = CaptureRequestOptions.Builder()
        when (mode) {
            Exposure.AUTO -> b
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, false)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, false)
            Exposure.LOCKED -> b
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
            Exposure.MANUAL_MAX -> b
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, manualExpNs)
                .setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, manualExpNs)
                .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, manualIso)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
        }
        Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(b.build())
        exposure = mode
        refreshButtons()
    }

    private fun copyResult() {
        val text = resultText.text.toString() + "\n---\n" + infoText.text.toString()
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("IR test result", text))
        Toast.makeText(this, "Result copied: paste it in the chat", Toast.LENGTH_SHORT).show()
    }

    private fun setBlackout(on: Boolean) {
        // The screen itself lights your face. Dark mode hides the live preview and dims the
        // panel so the only light change between A and B is the thing under test.
        blackout = on
        applyBrightness()
        refreshButtons()
    }

    @SuppressLint("UnsafeOptInUsageError")
    private fun analyze(image: ImageProxy) {
        try {
            val plane = image.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val pixStride = plane.pixelStride // 4 for RGBA_8888
            val w = image.width
            val h = image.height
            // Centre 40% of the frame: where your face is.
            val x0 = (w * 0.3).toInt(); val x1 = (w * 0.7).toInt()
            val y0 = (h * 0.3).toInt(); val y1 = (h * 0.7).toInt()
            var sumY = 0L
            var sumR = 0L
            var n = 0
            for (y in y0 until y1 step 2) {
                val row = y * rowStride
                for (x in x0 until x1 step 2) {
                    val o = row + x * pixStride
                    val r = buf.get(o).toInt() and 0xFF
                    val g = buf.get(o + 1).toInt() and 0xFF
                    val b = buf.get(o + 2).toInt() and 0xFF
                    sumR += r
                    sumY += (r * 77 + g * 150 + b * 29) shr 8
                    n++
                }
            }
            val mean = sumY.toDouble() / n
            val red = sumR.toDouble() / n
            lastMean = mean
            lastRed = red
            val now = SystemClock.uptimeMillis()
            val on = if (abSource == Source.LUMINATOR && abRunning) luminatorOn else emitterOn

            // Boosted view: 160 px wide crop, contrast stretched around the mean.
            val bw = 160
            val bh = ((y1 - y0).toDouble() / (x1 - x0) * bw).toInt().coerceAtLeast(1)
            val px = boostPixels?.takeIf { it.size == bw * bh } ?: IntArray(bw * bh).also { boostPixels = it }
            for (by in 0 until bh) {
                val sy = y0 + by * (y1 - y0) / bh
                val row = sy * rowStride
                for (bx in 0 until bw) {
                    val sx = x0 + bx * (x1 - x0) / bw
                    val v = buf.get(row + sx * pixStride).toInt() and 0xFF // red channel
                    val g = (128 + (v - red) * 8).toInt().coerceIn(0, 255)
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
                if (abRunning && now - lastSwitchAt > SETTLE_MS) samples.add(Sample(now, mean, red, on))
            }
        } finally {
            image.close()
        }
    }

    // ---------- A/B test ----------

    private fun setSource(on: Boolean) =
        if (abSource == Source.LUMINATOR) setLuminator(on) else setEmitter(on)

    private fun startAb(source: Source, halfCycles: Int, done: (String) -> Unit) {
        if (source == Source.SENSORS && selected.isEmpty()) {
            done("No sensors selected.")
            return
        }
        samples.clear()
        abSource = source
        abDone = done
        applyExposure(if (manualSupported) Exposure.MANUAL_MAX else Exposure.LOCKED)
        abRunning = true
        abSwitchesLeft = halfCycles
        applyBrightness()
        setSource(true)
        if (!sweeping) resultText.text = "A/B running (${if (source == Source.LUMINATOR) "luminator" else "${selected.size} sensor(s)"}): keep still."
        refreshButtons()
        ui.postDelayed(abTick, HALF_CYCLE_MS)
    }

    private val abTick = object : Runnable {
        override fun run() {
            if (!abRunning) return
            abSwitchesLeft--
            if (abSwitchesLeft <= 0) { stopAb(report = true); return }
            setSource(!(if (abSource == Source.LUMINATOR) luminatorOn else emitterOn))
            ui.postDelayed(this, HALF_CYCLE_MS)
        }
    }

    private fun stopAb(report: Boolean) {
        if (!abRunning) return
        abRunning = false
        ui.removeCallbacks(abTick)
        val source = abSource
        if (source == Source.LUMINATOR) setLuminator(false) else setEmitter(true)
        abSource = Source.SENSORS
        applyExposure(Exposure.AUTO)
        applyBrightness()
        refreshButtons()
        val cb = abDone
        abDone = null
        if (report) cb?.invoke(verdict())
    }

    private fun cancelAll() {
        val wasSweeping = sweeping
        sweeping = false
        sweepQueue.clear()
        stopAb(report = false)
        if (wasSweeping) restoreSelection()
        resultText.text = "Stopped."
        refreshButtons()
    }

    private fun showResult(text: String) {
        resultText.text = text
    }

    // Runs a shorter A/B on each sensor alone, one after another.
    private fun startSweep() {
        if (candidates.isEmpty()) { resultText.text = "No sensors to test."; return }
        sweepRestore = selected.toSet()
        sweepQueue = ArrayDeque(candidates)
        sweepLines.clear()
        sweeping = true
        refreshButtons()
        nextSweep()
    }

    private fun nextSweep() {
        if (!sweeping) return
        val sn = sweepQueue.removeFirstOrNull()
        if (sn == null) {
            sweeping = false
            restoreSelection()
            resultText.text = "Per-sensor sweep (YES needs z > 4, delta > 0.5):\n" + sweepLines.joinToString("\n")
            refreshButtons()
            return
        }
        selected.clear(); selected.add(sn); syncChecks()
        resultText.text = "Sweep ${candidates.size - sweepQueue.size}/${candidates.size}: ${sn.name}\n" +
            sweepLines.joinToString("\n")
        startAb(Source.SENSORS, SWEEP_HALF_CYCLES) { v ->
            val first = v.lineSequence().first()
            val tag = when {
                sn in failed -> "REFUSED (app not allowed to use it)"
                first.startsWith("YES") -> "YES"
                first.startsWith("NO") -> "NO"
                else -> first.take(30)
            }
            val nums = v.lines().drop(1).take(2).joinToString(" | ") { it.trim() }
            sweepLines.add("${sn.name}: $tag  $nums")
            ui.postDelayed({ nextSweep() }, 500)
        }
    }

    private fun restoreSelection() {
        selected.clear(); selected.addAll(sweepRestore); syncChecks()
        if (emitterOn) setEmitter(true)
    }

    private fun verdict(): String {
        val onS = samples.filter { it.on }
        val offS = samples.filter { !it.on }
        if (onS.size < 10 || offS.size < 10) return "Not enough frames (on ${onS.size}, off ${offS.size}). Try again."
        fun stats(v: List<Double>): Pair<Double, Double> {
            val m = v.average()
            val sd = sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1))
            return m to sd
        }
        data class Cmp(val name: String, val mOn: Double, val mOff: Double, val delta: Double, val z: Double)
        fun cmp(name: String, on: List<Double>, off: List<Double>): Cmp {
            val (mOn, sOn) = stats(on)
            val (mOff, sOff) = stats(off)
            val se = sqrt(sOn * sOn / on.size + sOff * sOff / off.size)
            val d = mOn - mOff
            return Cmp(name, mOn, mOff, d, if (se > 0) d / se else 0.0)
        }
        val luma = cmp("luma", onS.map { it.mean }, offS.map { it.mean })
        val red = cmp("red ", onS.map { it.red }, offS.map { it.red })
        val seen = listOf(luma, red).any { it.delta > 0.5 && it.z > 4 }
        val head = when {
            seen -> "YES: the camera sees extra light while it is on."
            listOf(luma, red).any { abs(it.z) > 4 && it.delta < 0 } -> "Inconclusive: darker with emitter on (drift or movement)."
            else -> "NO: no measurable IR. The IR-cut filter blocks it, or the pulses are too short."
        }
        val exp = if (manualSupported) "manual ${manualExpNs / 1_000_000} ms ISO $manualIso" else "auto, locked"
        fun line(c: Cmp) = "${c.name} on ${"%.2f".format(c.mOn)} off ${"%.2f".format(c.mOff)} " +
            "delta ${"%.2f".format(c.delta)} z ${"%.1f".format(c.z)}"
        return "$head\n${line(luma)}\n${line(red)}\n" +
            "frames on ${onS.size} / off ${offS.size}, exposure $exp\n(YES needs z > 4 and delta > 0.5)"
    }

    companion object {
        private const val HALF_CYCLE_MS = 1500L
        private const val AB_HALF_CYCLES = 20 // 20 x 1.5 s = 30 s
        private const val SWEEP_HALF_CYCLES = 8 // 12 s per sensor
        private const val SETTLE_MS = 400L
    }
}
