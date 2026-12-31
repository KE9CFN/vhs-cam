package cat.alysis.vhscam

import android.Manifest
import android.app.AlertDialog
import android.content.ContentValues
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.SeekBar
import android.text.InputFilter
import android.graphics.Typeface
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {
    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: VhsRenderer
    private lateinit var recordButton: Button
    private lateinit var cleanButton: Button
    /** True shows and records the plain camera picture. Starts off every launch, on purpose. */
    private var clean = false
    private val hideStatus = Runnable { status.visibility = View.GONE }
    private lateinit var status: TextView
    private var preview: Preview? = null
    private var cameraSurface: Surface? = null
    private var recording: RecordingEngine? = null
    private lateinit var prefs: SharedPreferences
    private lateinit var controls: LinearLayout
    private lateinit var panel: FrameLayout
    private var look = VhsParameters()
    private var overlay = OverlaySettings()
    private var frameMode = FrameMode.AUTO
    private var sensorOrientation = 90
    /** Re-reads every panel control from the current settings. */
    private val panelRefreshers = mutableListOf<() -> Unit>()
    private var refreshingPanel = false
    private val orange = Color.rgb(255, 106, 0)
    /** Back closes the look panel while it is open; otherwise back leaves the app as usual. */
    private val closePanelOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = showPanel(false)
    }
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasPermissions()) bindCamera() else say("Camera and microphone permissions are required")
        requestCrashNotificationPermission()
    }
    private val notificationPermissionRequest = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        prefs = getSharedPreferences("vhs_settings", MODE_PRIVATE)
        loadSettings()
        setContentView(buildContent())
        renderer.setLook(look)
        renderer.setOverlay(overlay)
        arrangeForOrientation()
        onBackPressedDispatcher.addCallback(this, closePanelOnBack)
        if (hasPermissions()) {
            bindCamera()
            requestCrashNotificationPermission()
        } else {
            permissionRequest.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
    }

    private fun buildContent(): View {
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(RecordableConfigChooser())
            preserveEGLContextOnPause = true
        }
        renderer = VhsRenderer(glView) { surface, _, _ ->
            cameraSurface?.release()
            cameraSurface = surface
            runOnUiThread { if (hasPermissions()) bindCamera() }
        }
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY

        recordButton = barButton("\u25CF  REC", Color.rgb(190, 20, 20)) { toggleRecording() }
        val shutter = barButton("PHOTO") { capturePhoto() }
        val rotate = barButton("ROTATE") { rotatePicture() }
        val effects = barButton("FX") { showPanel(true) }
        cleanButton = barButton("CLEAN") { toggleClean() }
        status = TextView(this).apply {
            visibility = View.GONE
            setTextColor(orange)
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            setPadding(20, 10, 20, 10)
        }
        controls = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(rotate); addView(effects); addView(cleanButton); addView(shutter); addView(recordButton)
        }
        panel = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(170, 0, 0, 0))
            visibility = View.GONE
            isClickable = true
            addView(buildPanel(), FrameLayout.LayoutParams(-1, -1))
        }
        return FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(glView, FrameLayout.LayoutParams(-1, -1))
            addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = 20.dp })
            addView(controls)
            addView(panel)
        }
    }

    private fun barButton(label: String, background: Int = Color.argb(210, 30, 30, 30), onClick: () -> Unit) =
        Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setBackgroundColor(background)
            setPadding(0, 0, 0, 0)
            setOnClickListener { onClick() }
        }

    private fun versionLabel(): String =
        "VERSION ${runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""}"

    /** Shows a short message over the picture, then clears it so nothing stays on top of the view. */
    private fun say(message: String) {
        status.removeCallbacks(hideStatus)
        status.text = message
        status.visibility = View.VISIBLE
        status.postDelayed(hideStatus, STATUS_MILLIS)
    }

    private fun toggleClean() {
        clean = !clean
        renderer.setClean(clean)
        cleanButton.setBackgroundColor(if (clean) Color.rgb(20, 130, 60) else Color.argb(210, 30, 30, 30))
        say(if (clean) "CLEAN: plain full picture, no look, no text" else "LOOK BACK ON")
    }

    /** Portrait: buttons along the bottom. Landscape: a column in the black bar at the right, clear of the picture. */
    private fun arrangeForOrientation() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val metrics = resources.displayMetrics
        controls.orientation = if (landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        val weights = floatArrayOf(0.9f, 0.6f, 0.9f, 1f, 1.2f)
        for (index in 0 until controls.childCount) {
            controls.getChildAt(index).layoutParams = if (landscape) {
                LinearLayout.LayoutParams(-1, 0, weights[index]).apply { setMargins(0, 5.dp, 0, 5.dp) }
            } else {
                LinearLayout.LayoutParams(0, 64.dp, weights[index]).apply { setMargins(5.dp, 0, 5.dp, 0) }
            }
        }
        if (landscape) {
            controls.setPadding(8.dp, 12.dp, 16.dp, 12.dp)
            controls.layoutParams = FrameLayout.LayoutParams(120.dp, -1, Gravity.END)
            glView.layoutParams = FrameLayout.LayoutParams(-1, -1).apply { marginEnd = 120.dp }
            panel.layoutParams = FrameLayout.LayoutParams((metrics.widthPixels * 0.46f).toInt(), -1, Gravity.END)
        } else {
            controls.setPadding(16.dp, 12.dp, 16.dp, 28.dp)
            controls.layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
            glView.layoutParams = FrameLayout.LayoutParams(-1, -1)
            panel.layoutParams = FrameLayout.LayoutParams(-1, (metrics.heightPixels * 0.44f).toInt(), Gravity.BOTTOM)
        }
    }

    private fun showPanel(show: Boolean) {
        panel.visibility = if (show) View.VISIBLE else View.GONE
        controls.visibility = if (show) View.GONE else View.VISIBLE
        closePanelOnBack.isEnabled = show
        if (show) refreshPanel()
    }

    private fun refreshPanel() {
        refreshingPanel = true
        panelRefreshers.forEach { it() }
        refreshingPanel = false
    }

    private fun buildPanel(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 10.dp, 16.dp, 24.dp)
        }
        fun heading(text: String) = column.addView(TextView(this).apply {
            this.text = text
            setTextColor(orange)
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setPadding(0, 16.dp, 0, 4.dp)
        })
        fun panelButton(label: () -> String, onClick: () -> Unit): Button = Button(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(200, 45, 45, 45))
            typeface = Typeface.MONOSPACE
            textSize = 12f
            isAllCaps = false
            setOnClickListener { onClick(); refreshPanel() }
            panelRefreshers += { text = label() }
        }
        fun addButton(label: () -> String, onClick: () -> Unit) =
            column.addView(panelButton(label, onClick), LinearLayout.LayoutParams(-1, 44.dp).apply { topMargin = 6.dp })
        fun onOff(value: Boolean) = if (value) "ON" else "OFF"

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp, 8.dp, 16.dp, 4.dp)
            addView(TextView(this@MainActivity).apply {
                text = "LOOK"
                setTextColor(orange)
                typeface = Typeface.MONOSPACE
                textSize = 16f
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(panelButton({ "CLOSE" }) { showPanel(false) }, LinearLayout.LayoutParams(-2, 40.dp))
        }

        heading("PICTURE DIRECTION")
        addButton({ "FRAME SHAPE: ${frameMode.label}" }) {
            if (recording != null) {
                Toast.makeText(this, "Stop recording to change the frame shape", Toast.LENGTH_SHORT).show()
            } else {
                frameMode = FrameMode.entries[(frameMode.ordinal + 1) % FrameMode.entries.size]
                prefs.edit().putString(KEY_FRAME_MODE, frameMode.name).apply()
                applyOrientation()
            }
        }
        addButton({ "TURN PICTURE: ${userRotation()}\u00B0" }) { rotatePicture() }

        for (group in PresetGroup.entries) {
            heading("${group.label} LOOKS")
            val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (preset in LookPreset.ALL.filter { it.group == group }) {
                val button = panelButton({ if (look == preset.look) "\u25B6 ${preset.name}" else preset.name }) {
                    updateLook(preset.look)
                    applyPresetDisplay(preset.display)
                }
                button.setPadding(14.dp, 0, 14.dp, 0)
                presetRow.addView(button, LinearLayout.LayoutParams(-2, 44.dp).apply { marginEnd = 6.dp })
            }
            column.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(presetRow)
            })
        }

        heading("PICTURE")
        addButton({ "TONE: ${look.tone.label}" }) {
            updateLook(look.copy(tone = Tone.entries[(look.tone.ordinal + 1) % Tone.entries.size]))
        }
        for (control in LookControl.ALL) {
            val label = TextView(this).apply {
                setTextColor(Color.WHITE)
                typeface = Typeface.MONOSPACE
                textSize = 12f
                setPadding(0, 10.dp, 0, 0)
            }
            val bar = SeekBar(this).apply {
                max = SLIDER_STEPS
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                        if (!fromUser || refreshingPanel) return
                        val value = control.min + (control.max - control.min) * progress / SLIDER_STEPS
                        look = control.set(look, value)
                        renderer.setLook(look)
                        label.text = "${control.label}  ${(progress * 100f / SLIDER_STEPS).roundToInt()}%"
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                    override fun onStopTrackingTouch(seekBar: SeekBar) {
                        updateLook(look)
                        refreshPanel()
                    }
                })
            }
            panelRefreshers += {
                val fraction = (control.get(look) - control.min) / (control.max - control.min)
                label.text = "${control.label}  ${(fraction * 100).roundToInt()}%"
                val progress = (fraction * SLIDER_STEPS).roundToInt()
                if (bar.progress != progress) bar.progress = progress
            }
            column.addView(label)
            column.addView(bar, LinearLayout.LayoutParams(-1, 36.dp))
        }

        heading("ON-SCREEN DISPLAY")
        addButton({ "TEXT ON PICTURE: ${onOff(overlay.enabled)}" }) {
            prefs.edit().putBoolean(KEY_HIDDEN_BY_PRESET, false).apply()
            updateOverlay(overlay.copy(enabled = !overlay.enabled))
        }
        addButton({ "CORNER LABEL: ${overlay.cornerLabel.label}" }) {
            updateOverlay(overlay.copy(cornerLabel = CornerLabel.entries[(overlay.cornerLabel.ordinal + 1) % CornerLabel.entries.size]))
        }
        addButton({ "DATE STAMP: ${onOff(overlay.dateStamp)}" }) { updateOverlay(overlay.copy(dateStamp = !overlay.dateStamp)) }
        addButton({ "DATE STYLE: ${overlay.dateStyle.label}" }) {
            updateOverlay(overlay.copy(dateStyle = DateStyle.entries[(overlay.dateStyle.ordinal + 1) % DateStyle.entries.size]))
        }
        addButton({ "YEAR ON STAMP: ${if (overlay.throwbackYear == 0) "REAL" else overlay.throwbackYear.toString()}" }) {
            val years = OverlaySettings.THROWBACK_YEARS
            updateOverlay(overlay.copy(throwbackYear = years[(years.indexOf(overlay.throwbackYear) + 1) % years.size]))
        }
        addButton({ "TAPE COUNTER: ${onOff(overlay.tapeCounter)}" }) { updateOverlay(overlay.copy(tapeCounter = !overlay.tapeCounter)) }
        addButton({ "BATTERY ICON: ${onOff(overlay.battery)}" }) { updateOverlay(overlay.copy(battery = !overlay.battery)) }
        addButton({ "VIEWFINDER MARKS: ${onOff(overlay.viewfinderMarks)}" }) {
            updateOverlay(overlay.copy(viewfinderMarks = !overlay.viewfinderMarks))
        }
        addButton({ "TEXT COLOR: ${overlay.color.label}" }) {
            updateOverlay(overlay.copy(color = OverlayColor.entries[(overlay.color.ordinal + 1) % OverlayColor.entries.size]))
        }
        addButton({ "TITLE TEXT: ${overlay.caption.ifBlank { "NONE" }}" }) { showCaptionDialog() }

        heading("START OVER")
        addButton({ "RESET LOOK AND DISPLAY" }) {
            prefs.edit().putBoolean(KEY_HIDDEN_BY_PRESET, false).apply()
            updateLook(VhsParameters())
            updateOverlay(OverlaySettings())
        }
        column.addView(TextView(this).apply {
            text = versionLabel()
            setTextColor(Color.GRAY)
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setPadding(0, 16.dp, 0, 0)
        })
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header)
            addView(ScrollView(this@MainActivity).apply { addView(column) }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun showCaptionDialog() {
        val field = EditText(this).apply {
            hint = "e.g. BIRTHDAY '94"
            setText(this@MainActivity.overlay.caption)
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(OverlaySettings.MAX_CAPTION))
        }
        AlertDialog.Builder(this)
            .setTitle("Title text on the picture")
            .setView(field)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Clear") { _, _ ->
                updateOverlay(overlay.copy(caption = ""))
                refreshPanel()
            }
            .setPositiveButton("OK") { _, _ ->
                updateOverlay(overlay.copy(caption = field.text.toString().trim()))
                refreshPanel()
            }
            .show()
    }

    /**
     * Film and most digital cameras printed nothing on the picture, so their presets hide the text. A tape
     * preset brings it back only if a preset hid it; text the user turned off by hand stays off.
     */
    private fun applyPresetDisplay(display: Boolean) {
        val hiddenByPreset = prefs.getBoolean(KEY_HIDDEN_BY_PRESET, false)
        if (!display && overlay.enabled) {
            prefs.edit().putBoolean(KEY_HIDDEN_BY_PRESET, true).apply()
            updateOverlay(overlay.copy(enabled = false))
        } else if (display && hiddenByPreset) {
            prefs.edit().putBoolean(KEY_HIDDEN_BY_PRESET, false).apply()
            updateOverlay(overlay.copy(enabled = true))
        }
    }

    private fun updateLook(value: VhsParameters) {
        look = value
        renderer.setLook(value)
        prefs.edit().apply { value.toMap().forEach { (key, text) -> putString(PREFIX_LOOK + key, text) } }.apply()
    }

    private fun updateOverlay(value: OverlaySettings) {
        overlay = value
        renderer.setOverlay(value)
        prefs.edit().apply { value.toMap().forEach { (key, text) -> putString(PREFIX_OVERLAY + key, text) } }.apply()
    }

    private fun loadSettings() {
        fun section(prefix: String) = prefs.all
            .filter { (key, value) -> key.startsWith(prefix) && value is String }
            .map { (key, value) -> key.removePrefix(prefix) to value as String }
            .toMap()
        look = VhsParameters.fromMap(section(PREFIX_LOOK))
        overlay = OverlaySettings.fromMap(section(PREFIX_OVERLAY))
        frameMode = FrameMode.entries.firstOrNull { it.name == prefs.getString(KEY_FRAME_MODE, null) } ?: FrameMode.AUTO
    }

    /** The extra turn chosen with ROTATE, remembered separately for each way of holding the phone. */
    private fun userRotation(): Int = prefs.getInt(PREFIX_ROTATE + displayDegrees(), 0)

    private fun rotatePicture() {
        val turned = (userRotation() + 90) % 360
        prefs.edit().putInt(PREFIX_ROTATE + displayDegrees(), turned).apply()
        applyOrientation()
        say("PICTURE TURNED $turned\u00B0")
    }

    private fun bindCamera() {
        if (!hasPermissions()) return
        applyOrientation()
        val surface = cameraSurface ?: return
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            runCatching {
                val provider = future.get()
                provider.unbindAll()
                preview = Preview.Builder()
                    .setTargetResolution(Size(VhsRenderer.CAMERA_WIDTH, VhsRenderer.CAMERA_HEIGHT))
                    .setTargetRotation(displayRotation())
                    .build()
                    .also { useCase ->
                        useCase.setSurfaceProvider { request ->
                            request.provideSurface(surface, ContextCompat.getMainExecutor(this)) { }
                        }
                    }
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview)
            }.onFailure { error ->
                say("Camera unavailable")
                Toast.makeText(this, error.message ?: "Could not start camera", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun toggleRecording() {
        val active = recording
        if (active == null) startRecording() else {
            recording = null
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            recordButton.isEnabled = false
            say("Finishing recording…")
            glView.queueEvent {
                renderer.setRecording(null)
                active.releaseGl()
                active.stop()
            }
        }
    }

    private fun startRecording() {
        val baseName = "VHS_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}"
        val tall = FrameGeometry.isTall(frameMode, glView.width, glView.height)
        lateinit var engine: RecordingEngine
        engine = RecordingEngine(this, baseName, VhsAudioParameters(), tall) { result ->
            runOnUiThread {
                // A recording that ended by itself (it failed) still has to be let go of here.
                if (recording === engine) {
                    recording = null
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                    glView.queueEvent {
                        renderer.setRecording(null)
                        engine.releaseGl()
                    }
                }
                recordButton.isEnabled = true
                recordButton.text = "●  REC"
                result.onSuccess {
                    say(if (it.sidecarUri != null) "Saved MP4 + audio settings" else "Saved MP4")
                    showExportDialog(it)
                }.onFailure {
                    val reason = it.message ?: it.javaClass.simpleName
                    say("Recording failed: $reason")
                    Toast.makeText(this, "Recording failed: $reason", Toast.LENGTH_LONG).show()
                }
            }
        }
        runCatching { engine.start() }.onFailure {
            Toast.makeText(this, it.message ?: "Could not start recording", Toast.LENGTH_LONG).show()
            return
        }
        recording = engine
        // The file keeps the shape it starts with, so the screen stays put until the recording stops.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        glView.queueEvent { renderer.setRecording(engine) }
        recordButton.text = "■  STOP"
        say(if (clean) "REC, plain picture" else "REC")
    }

    private fun showExportDialog(recording: RecordingResult) {
        val lowPass = numberField("Low-pass Hz", recording.audioParameters.lowPassHz)
        val depth = numberField("Pitch wobble depth", recording.audioParameters.wobbleDepth)
        val rate = numberField("Pitch wobble Hz", recording.audioParameters.wobbleRateHz)
        val hiss = numberField("Hiss level", recording.audioParameters.hissLevel)
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 8, 40, 0)
            addView(lowPass); addView(depth); addView(rate); addView(hiss)
        }
        AlertDialog.Builder(this)
            .setTitle("Export VHS audio copy")
            .setMessage("The original MP4 keeps its clean mic track. Edit the sidecar parameters, then export a processed copy.")
            .setView(fields)
            .setNegativeButton("Keep clean", null)
            .setPositiveButton("EXPORT") { _, _ ->
                val parameters = runCatching {
                    VhsAudioParameters(
                        lowPass.text.toString().toFloat().coerceIn(1_000f, 18_000f),
                        depth.text.toString().toFloat().coerceIn(0f, 0.02f),
                        rate.text.toString().toFloat().coerceIn(0.05f, 10f),
                        hiss.text.toString().toFloat().coerceIn(0f, 0.1f),
                    )
                }.getOrElse {
                    Toast.makeText(this, "Invalid audio values", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                say("Exporting VHS audio…")
                AudioExportEngine.export(this, recording, parameters) { result ->
                    runOnUiThread {
                        result.onSuccess { say("Processed copy saved to Movies/VHSCam") }
                            .onFailure {
                                say("Export failed")
                                Toast.makeText(this, it.message ?: "Export failed", Toast.LENGTH_LONG).show()
                            }
                    }
                }
            }.show()
    }

    private fun numberField(label: String, value: Float) = EditText(this).apply {
        hint = label
        setText(value.toString())
        inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
    }

    private fun capturePhoto() {
        say("Capturing…")
        renderer.requestPhoto { bitmap ->
            ioExecutor.execute {
                val result = runCatching { savePhoto(bitmap) }
                bitmap.recycle()
                runOnUiThread {
                    result.onSuccess { say("Photo saved to Pictures/VHSCam") }
                        .onFailure {
                            say("Photo failed")
                            Toast.makeText(this, it.message ?: "Photo failed", Toast.LENGTH_LONG).show()
                        }
                }
            }
        }
    }

    private fun savePhoto(bitmap: Bitmap): Uri {
        val name = "VHS_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
        val uri = checkNotNull(contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/VHSCam")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        contentResolver.openOutputStream(uri, "w")!!.use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it)) }
        contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun applyOrientation() {
        val cameraManager = getSystemService(CameraManager::class.java)
        runCatching {
            cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            }?.let { id ->
                cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.SENSOR_ORIENTATION)
            }
        }.getOrNull()?.let { sensorOrientation = it }
        renderer.setOrientation(sensorOrientation, displayDegrees(), userRotation(), frameMode)
    }

    private fun displayDegrees(): Int = when (displayRotation()) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        preview?.targetRotation = displayRotation()
        arrangeForOrientation()
        applyOrientation()
    }

    override fun onPause() {
        if (recording != null) toggleRecording()
        glView.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        glView.onResume()
        applyOrientation()
    }

    override fun onDestroy() {
        glView.queueEvent { renderer.release() }
        cameraSurface?.release()
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun hasPermissions() = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO).all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestCrashNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @Suppress("DEPRECATION")
    private fun displayRotation(): Int = windowManager.defaultDisplay.rotation
    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()

    private companion object {
        const val SLIDER_STEPS = 1000
        const val STATUS_MILLIS = 4000L
        const val PREFIX_LOOK = "look."
        const val PREFIX_OVERLAY = "overlay."
        const val PREFIX_ROTATE = "rotate."
        const val KEY_FRAME_MODE = "frameMode"
        const val KEY_HIDDEN_BY_PRESET = "displayHiddenByPreset"
    }
}
