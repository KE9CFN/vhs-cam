package cat.alysis.vhscam

import android.Manifest
import android.app.AlertDialog
import android.content.ContentValues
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
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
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

class MainActivity : AppCompatActivity() {
    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: VhsRenderer
    private lateinit var recordButton: Button
    private lateinit var status: TextView
    private var preview: Preview? = null
    private var cameraSurface: Surface? = null
    private var recording: RecordingEngine? = null
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasPermissions()) bindCamera() else status.text = "Camera and microphone permissions are required"
        requestCrashNotificationPermission()
    }
    private val notificationPermissionRequest = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        setContentView(buildContent())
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
            preserveEGLContextOnPause = true
        }
        renderer = VhsRenderer(glView) { surface, _, _ ->
            cameraSurface?.release()
            cameraSurface = surface
            runOnUiThread { if (hasPermissions()) bindCamera() }
        }
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY

        recordButton = Button(this).apply {
            text = "●  REC"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(190, 20, 20))
            setOnClickListener { toggleRecording() }
        }
        val shutter = Button(this).apply {
            text = "PHOTO"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(210, 30, 30, 30))
            setOnClickListener { capturePhoto() }
        }
        status = TextView(this).apply {
            text = "VHS CAM  0.1.3"
            setTextColor(Color.rgb(255, 106, 0))
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            setPadding(20, 10, 20, 10)
        }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(24, 16, 24, 28)
            addView(shutter, LinearLayout.LayoutParams(0, 64.dp, 1f).apply { marginEnd = 12.dp })
            addView(recordButton, LinearLayout.LayoutParams(0, 64.dp, 1f).apply { marginStart = 12.dp })
        }
        return FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(glView, FrameLayout.LayoutParams(-1, -1))
            addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = 20.dp })
            addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
    }

    private fun bindCamera() {
        if (!hasPermissions()) return
        updateCameraTransform()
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
                status.text = "VHS CAM  0.1.3"
            }.onFailure { error ->
                status.text = "Camera unavailable"
                Toast.makeText(this, error.message ?: "Could not start camera", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun toggleRecording() {
        val active = recording
        if (active == null) startRecording() else {
            recording = null
            recordButton.isEnabled = false
            status.text = "Finishing clean recording…"
            glView.queueEvent {
                renderer.setRecording(null)
                active.releaseGl()
                active.stop()
            }
        }
    }

    private fun startRecording() {
        val baseName = "VHS_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}"
        val engine = RecordingEngine(this, baseName, VhsAudioParameters()) { result ->
            runOnUiThread {
                recordButton.isEnabled = true
                recordButton.text = "●  REC"
                result.onSuccess {
                    status.text = "Saved clean MP4 + audio settings"
                    showExportDialog(it)
                }.onFailure {
                    status.text = "Recording failed"
                    Toast.makeText(this, it.message ?: "Recording failed", Toast.LENGTH_LONG).show()
                }
            }
        }
        runCatching { engine.start() }.onFailure {
            Toast.makeText(this, it.message ?: "Could not start recording", Toast.LENGTH_LONG).show()
            return
        }
        recording = engine
        glView.queueEvent { renderer.setRecording(engine) }
        recordButton.text = "■  STOP"
        status.text = "REC — clean microphone track"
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
                status.text = "Exporting VHS audio…"
                AudioExportEngine.export(this, recording, parameters) { result ->
                    runOnUiThread {
                        result.onSuccess { status.text = "Processed copy saved to Movies/VHSCam" }
                            .onFailure {
                                status.text = "Export failed"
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
        status.text = "Capturing…"
        renderer.requestPhoto { bitmap ->
            ioExecutor.execute {
                val result = runCatching { savePhoto(bitmap) }
                bitmap.recycle()
                runOnUiThread {
                    result.onSuccess { status.text = "Photo saved to Pictures/VHSCam" }
                        .onFailure {
                            status.text = "Photo failed"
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

    private fun updateCameraTransform() {
        val cameraManager = getSystemService(CameraManager::class.java)
        val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_BACK
        } ?: return
        val characteristics = cameraManager.getCameraCharacteristics(cameraId)
        val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: return
        val frontCamera = characteristics.get(CameraCharacteristics.LENS_FACING) ==
            CameraCharacteristics.LENS_FACING_FRONT
        val displayDegrees = when (displayRotation()) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val rotationDegrees = if (frontCamera) {
            (sensorOrientation + displayDegrees) % 360
        } else {
            (sensorOrientation - displayDegrees + 360) % 360
        }
        renderer.setCameraTransform(rotationDegrees, frontCamera)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        preview?.targetRotation = displayRotation()
        updateCameraTransform()
    }

    override fun onPause() {
        if (recording != null) toggleRecording()
        glView.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        glView.onResume()
        updateCameraTransform()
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
}
