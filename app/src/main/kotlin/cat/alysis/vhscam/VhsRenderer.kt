package cat.alysis.vhscam

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.BatteryManager
import android.util.Log
import android.view.Surface
import android.widget.Toast
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class VhsRenderer(
    private val view: GLSurfaceView,
    private val onCameraSurface: (Surface, Int, Int) -> Unit,
) : GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {
    private var program = 0
    private var positionBuffer = 0
    private var positionAttribute = -1
    private var cameraTexture = 0
    private var overlayTexture = 0
    private var cameraSurfaceTexture: SurfaceTexture? = null
    private var glReady = false
    private val textureMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val orientedTextureMatrix = FloatArray(16)
    private val uniforms = HashMap<String, Int>()
    @Volatile private var look = VhsParameters()
    @Volatile private var overlay = OverlaySettings()
    @Volatile private var overlayDirty = true
    /** True shows and records the camera picture as it is: no look, no text, the whole frame. */
    @Volatile private var clean = false
    /** When the next camera frame is due on screen, for looks that run slower than the camera. */
    private var nextFrameDueNs = 0L
    private var lastEncodedNs = 0L
    /** Published as one value so a frame never mixes an old turn with a new frame shape. */
    private class Orientation(val naturalAspect: Float, val displayDegrees: Int, val userDegrees: Int, val mode: FrameMode)
    @Volatile private var orientation = Orientation(CAMERA_HEIGHT.toFloat() / CAMERA_WIDTH, 0, 0, FrameMode.AUTO)
    private var overlayTall = false
    private var recordingStartNs = 0L
    private var frameAvailable = false
    private var startNs = 0L
    private var outputWidth = 1
    private var outputHeight = 1
    private var overlaySecond = -1L
    @Volatile private var recordingEngine: RecordingEngine? = null
    @Volatile private var isRecording = false
    @Volatile private var photoCallback: ((Bitmap) -> Unit)? = null

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        glReady = false
        try {
            releaseGlResources()
            val selectedProgram = Gl.createProgramWithFallback()
            program = selectedProgram.handle
            if (selectedProgram.needsPositionBuffer) {
                positionAttribute = GLES30.glGetAttribLocation(program, "aPosition")
                check(positionAttribute >= 0) { "GL fallback program has no aPosition attribute" }
                positionBuffer = Gl.createPositionBuffer()
            }
            cameraTexture = Gl.createExternalTexture()
            overlayTexture = Gl.createTexture2d()
            cameraSurfaceTexture = SurfaceTexture(cameraTexture).also {
                it.setDefaultBufferSize(CAMERA_WIDTH, CAMERA_HEIGHT)
                it.setOnFrameAvailableListener(this)
                onCameraSurface(Surface(it), CAMERA_WIDTH, CAMERA_HEIGHT)
            }
            startNs = System.nanoTime()
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            glReady = true
        } catch (error: Throwable) {
            releaseGlResources()
            Log.e(TAG, "OpenGL initialization failed", error)
            val message = error.message ?: error.javaClass.simpleName
            view.post {
                Toast.makeText(view.context, "VHS renderer failed: $message", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        outputWidth = width
        outputHeight = height
    }

    override fun onDrawFrame(gl: GL10?) {
        if (!glReady) return
        synchronized(this) {
            if (frameAvailable) {
                cameraSurfaceTexture?.updateTexImage()
                cameraSurfaceTexture?.getTransformMatrix(textureMatrix)
                frameAvailable = false
            }
        }
        val elapsed = (System.nanoTime() - startNs) / 1_000_000_000f
        val engine = recordingEngine
        // While a recording runs, the frame keeps the shape it started with.
        val held = orientation
        val tall = engine?.tall ?: FrameGeometry.isTall(held.mode, outputWidth, outputHeight)
        updateOverlayIfNeeded(elapsed, tall)
        render(outputWidth, outputHeight, elapsed, tall, held)
        photoCallback?.let { callback ->
            photoCallback = null
            callback(readCurrentFrame())
        }
        val timestampNs = cameraSurfaceTexture?.timestamp ?: System.nanoTime()
        // A redraw with no new camera frame (a slider, CLEAN, a photo) must not send the same time twice.
        if (engine != null && timestampNs > lastEncodedNs) {
            lastEncodedNs = timestampNs
            try {
                engine.renderVideoFrame(timestampNs) {
                    render(engine.videoWidth, engine.videoHeight, elapsed, tall, held)
                }
            } catch (error: Throwable) {
                // A recording that can't go on ends with a message, never by taking the app down.
                Log.e(TAG, "Recording stopped", error)
                recordingEngine = null
                isRecording = false
                overlayDirty = true
                runCatching { engine.releaseGl() }
                engine.abort(error)
            }
        }
    }

    private fun uniform(name: String): Int = uniforms.getOrPut(name) { GLES30.glGetUniformLocation(program, name) }

    private fun set(name: String, value: Float) = GLES30.glUniform1f(uniform(name), value)

    private fun render(width: Int, height: Int, time: Float, tall: Boolean, held: Orientation) {
        val parameters = look
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES30.glUniform1i(uniform("uCamera"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, overlayTexture)
        GLES30.glUniform1i(uniform("uOverlay"), 1)
        val plain = clean
        val frameAspect = when {
            plain -> if (tall) 9f / 16f else 16f / 9f
            tall -> FrameGeometry.TALL_ASPECT
            else -> FrameGeometry.WIDE_ASPECT
        }
        val turns = FrameGeometry.quarterTurns(held.displayDegrees, held.userDegrees)
        val (cropX, cropY) = FrameGeometry.cropFractions(held.naturalAspect, turns, frameAspect)
        Matrix.multiplyMM(orientedTextureMatrix, 0, textureMatrix, 0, FrameGeometry.textureMatrix(turns, cropX, cropY), 0)
        GLES30.glUniformMatrix4fv(uniform("uTexMatrix"), 1, false, orientedTextureMatrix, 0)
        set("uTime", time)
        set("uAspect", width.toFloat() / height)
        set("uTarget", frameAspect)
        set("uLumaBlur", parameters.lumaBlurPixels / CAMERA_WIDTH)
        set("uChromaBleed", parameters.chromaBleedPixels / CAMERA_WIDTH)
        set("uColorNoise", parameters.colorNoise)
        set("uHeadHeight", parameters.headSwitchHeight)
        set("uHeadStrength", parameters.headSwitchStrength)
        set("uJitter", parameters.verticalJitter)
        set("uTear", parameters.lineTearStrength)
        set("uGrain", parameters.grain)
        set("uVignette", parameters.vignette)
        set("uGlitch", parameters.glitchRate)
        set("uSat", parameters.saturation)
        set("uWarm", parameters.warmth)
        set("uFade", parameters.fade)
        set("uScan", parameters.scanlines)
        set("uScanCount", if (tall) 320f else 240f)
        set("uTrack", parameters.trackingBar)
        set("uDropout", parameters.dropouts)
        set("uWobble", parameters.wobble)
        set("uGhost", parameters.ghost)
        set("uCurve", parameters.crtCurve)
        val style = parameters.tone.style
        set("uMono", if (style == ToneStyle.MONO || style == ToneStyle.ORTHO) 1f else 0f)
        set("uOrtho", if (style == ToneStyle.ORTHO) 1f else 0f)
        set("uTwo", if (style == ToneStyle.TWO_STRIP) 1f else 0f)
        set("uContrast", parameters.contrast)
        set("uFlicker", parameters.flicker)
        set("uScratch", parameters.scratches)
        set("uDust", parameters.dust)
        set("uWeave", parameters.weave)
        set("uGate", parameters.gate)
        set("uLeak", parameters.leak)
        set("uPixel", parameters.pixelRows)
        set("uLevels", parameters.posterizeLevels)
        set("uClean", if (plain) 1f else 0f)
        GLES30.glUniform3f(uniform("uTint"), parameters.tone.red, parameters.tone.green, parameters.tone.blue)
        if (positionBuffer != 0) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, positionBuffer)
            GLES30.glEnableVertexAttribArray(positionAttribute)
            GLES30.glVertexAttribPointer(positionAttribute, 2, GLES30.GL_FLOAT, false, 0, 0)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        if (positionBuffer != 0) {
            GLES30.glDisableVertexAttribArray(positionAttribute)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        }
    }

    private fun updateOverlayIfNeeded(elapsed: Float, tall: Boolean) {
        val second = elapsed.toLong()
        if (second == overlaySecond && tall == overlayTall && !overlayDirty) return
        overlaySecond = second
        overlayTall = tall
        overlayDirty = false
        val settings = overlay
        val width = if (tall) 768 else 1024
        val height = if (tall) 1024 else 768
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (!settings.enabled) {
            uploadOverlay(bitmap)
            return
        }
        val ink = Color.rgb(Color.red(settings.color.rgb), Color.green(settings.color.rgb), Color.blue(settings.color.rgb))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 42f
            isFakeBoldText = true
            setShadowLayer(2f, 2f, 2f, Color.BLACK)
        }
        val left = 52f
        val right = width - 52f
        val bottomLine = height - 68f
        val upperLine = bottomLine - 54f
        if (settings.dateStamp) {
            val lines = OverlayText.dateLines(Date(), settings.dateStyle, settings.throwbackYear)
            lines.forEachIndexed { index, line ->
                canvas.drawText(line, left, bottomLine - 54f * (lines.size - 1 - index), paint)
            }
        }
        if (settings.cornerLabel != CornerLabel.OFF) canvas.drawText(settings.cornerLabel.text, left, 72f, paint)
        if (isRecording && second % 2L == 0L) canvas.drawText("REC \u25CF", width - 204f, 72f, paint)
        if (settings.caption.isNotBlank()) canvas.drawText(settings.caption.uppercase(Locale.US), left, 128f, paint)
        if (settings.tapeCounter) {
            val seconds = if (isRecording) (System.nanoTime() - recordingStartNs) / 1_000_000_000L else 0L
            paint.textAlign = Paint.Align.RIGHT
            canvas.drawText(OverlayText.counter(seconds), right, upperLine, paint)
            paint.textAlign = Paint.Align.LEFT
        }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            style = Paint.Style.STROKE
            strokeWidth = 4f
            setShadowLayer(2f, 2f, 2f, Color.BLACK)
        }
        if (settings.battery) {
            val x = width - 294f
            canvas.drawRect(x, 42f, x + 62f, 72f, stroke)
            canvas.drawRect(x + 62f, 51f, x + 68f, 63f, paint)
            val level = runCatching {
                view.context.getSystemService(BatteryManager::class.java)
                    .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            }.getOrDefault(100)
            val bars = ((level + 24) / 25).coerceIn(0, 4)
            for (bar in 0 until bars) canvas.drawRect(x + 6f + bar * 13f, 48f, x + 16f + bar * 13f, 66f, paint)
        }
        if (settings.viewfinderMarks) {
            val inset = 22f
            val arm = 70f
            for ((cx, dx) in listOf(inset to 1f, width - inset to -1f)) {
                for ((cy, dy) in listOf(inset to 1f, height - inset to -1f)) {
                    canvas.drawLine(cx, cy, cx + dx * arm, cy, stroke)
                    canvas.drawLine(cx, cy, cx, cy + dy * arm, stroke)
                }
            }
            canvas.drawLine(width / 2f - 26f, height / 2f, width / 2f + 26f, height / 2f, stroke)
            canvas.drawLine(width / 2f, height / 2f - 26f, width / 2f, height / 2f + 26f, stroke)
        }
        uploadOverlay(bitmap)
    }

    private fun uploadOverlay(bitmap: Bitmap) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, overlayTexture)
        android.opengl.GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        bitmap.recycle()
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture?) {
        val rate = if (clean) FULL_RATE else look.frameRate
        if (rate < FULL_RATE - 1f) {
            // Slow looks show only the frames that are due. The others are taken and dropped on the GL
            // thread so the camera never waits on us.
            val now = System.nanoTime()
            val period = (1_000_000_000f / rate).toLong()
            if (now < nextFrameDueNs - FRAME_TOLERANCE_NS) {
                view.queueEvent { runCatching { cameraSurfaceTexture?.updateTexImage() } }
                return
            }
            nextFrameDueNs = maxOf(nextFrameDueNs, now - period) + period
        }
        synchronized(this) { frameAvailable = true }
        view.requestRender()
    }

    fun setRecording(engine: RecordingEngine?) {
        recordingEngine = engine
        isRecording = engine != null
        if (engine != null) {
            recordingStartNs = System.nanoTime()
            lastEncodedNs = 0L
        }
        overlayDirty = true
    }

    fun setLook(value: VhsParameters) {
        look = value
        view.requestRender()
    }

    fun setClean(value: Boolean) {
        clean = value
        view.requestRender()
    }

    fun setOverlay(value: OverlaySettings) {
        overlay = value
        overlayDirty = true
        view.requestRender()
    }

    /**
     * [sensorOrientationDegrees] is the camera's mounting angle, [displayRotationDegrees] how far the screen
     * is turned from the phone's natural hold, [userRotationDegrees] the extra turn chosen with ROTATE.
     */
    fun setOrientation(sensorOrientationDegrees: Int, displayRotationDegrees: Int, userRotationDegrees: Int, mode: FrameMode) {
        val naturalAspect = if (sensorOrientationDegrees % 180 == 0) {
            CAMERA_WIDTH.toFloat() / CAMERA_HEIGHT
        } else {
            CAMERA_HEIGHT.toFloat() / CAMERA_WIDTH
        }
        orientation = Orientation(naturalAspect, displayRotationDegrees, userRotationDegrees, mode)
        view.requestRender()
    }

    fun requestPhoto(callback: (Bitmap) -> Unit) {
        photoCallback = callback
        view.requestRender()
    }

    private fun readCurrentFrame(): Bitmap {
        val pixels = ByteBuffer.allocateDirect(outputWidth * outputHeight * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, outputWidth, outputHeight, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
        val colors = IntArray(outputWidth * outputHeight)
        for (sourceY in 0 until outputHeight) {
            val destinationY = outputHeight - sourceY - 1
            for (x in 0 until outputWidth) {
                val source = (sourceY * outputWidth + x) * 4
                val r = pixels.get(source).toInt() and 0xff
                val g = pixels.get(source + 1).toInt() and 0xff
                val b = pixels.get(source + 2).toInt() and 0xff
                // Always opaque: the surface now has an alpha channel, and a photo must not pick it up.
                colors[destinationY * outputWidth + x] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(colors, outputWidth, outputHeight, Bitmap.Config.ARGB_8888)
    }

    fun release() {
        releaseGlResources()
    }

    private fun releaseGlResources() {
        cameraSurfaceTexture?.release()
        cameraSurfaceTexture = null
        if (positionBuffer != 0) GLES30.glDeleteBuffers(1, intArrayOf(positionBuffer), 0)
        if (cameraTexture != 0 || overlayTexture != 0) {
            GLES30.glDeleteTextures(2, intArrayOf(cameraTexture, overlayTexture), 0)
        }
        if (program != 0) GLES30.glDeleteProgram(program)
        uniforms.clear()
        positionBuffer = 0
        positionAttribute = -1
        cameraTexture = 0
        overlayTexture = 0
        program = 0
        glReady = false
    }

    private object Gl {
        data class Program(val handle: Int, val needsPositionBuffer: Boolean)

        fun createProgramWithFallback(): Program {
            return try {
                Program(createProgram(VERTEX_SHADER_300, FRAGMENT_SHADER_300), false)
            } catch (primaryError: Throwable) {
                Log.w(TAG, "OpenGL ES 3 external-texture shader failed; trying ES 2 shader", primaryError)
                try {
                    Program(createProgram(VERTEX_SHADER_100, FRAGMENT_SHADER_100), true)
                } catch (fallbackError: Throwable) {
                    fallbackError.addSuppressed(primaryError)
                    throw IllegalStateException(
                        "Both external-texture shaders failed: ${fallbackError.message}",
                        fallbackError,
                    )
                }
            }
        }

        private fun createProgram(vertexSource: String, fragmentSource: String): Int {
            val vertex = compile(GLES30.GL_VERTEX_SHADER, vertexSource)
            val fragment = try {
                compile(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
            } catch (error: Throwable) {
                GLES30.glDeleteShader(vertex)
                throw error
            }
            val handle = GLES30.glCreateProgram()
            GLES30.glAttachShader(handle, vertex)
            GLES30.glAttachShader(handle, fragment)
            GLES30.glLinkProgram(handle)
            val status = IntArray(1)
            GLES30.glGetProgramiv(handle, GLES30.GL_LINK_STATUS, status, 0)
            val log = GLES30.glGetProgramInfoLog(handle)
            GLES30.glDeleteShader(vertex)
            GLES30.glDeleteShader(fragment)
            if (status[0] != GLES30.GL_TRUE) {
                GLES30.glDeleteProgram(handle)
                error("GL program link failed: $log")
            }
            return handle
        }

        private fun compile(type: Int, source: String): Int {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            val status = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
            if (status[0] != GLES30.GL_TRUE) {
                val log = GLES30.glGetShaderInfoLog(shader)
                GLES30.glDeleteShader(shader)
                error("GL shader compile failed: $log")
            }
            return shader
        }

        fun createPositionBuffer(): Int {
            val vertices = ByteBuffer.allocateDirect(8 * Float.SIZE_BYTES)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
                .apply { position(0) }
            return IntArray(1).also {
                GLES30.glGenBuffers(1, it, 0)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, it[0])
                GLES30.glBufferData(
                    GLES30.GL_ARRAY_BUFFER,
                    vertices.capacity() * Float.SIZE_BYTES,
                    vertices,
                    GLES30.GL_STATIC_DRAW,
                )
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
            }[0]
        }

        fun createExternalTexture(): Int = IntArray(1).also {
            GLES30.glGenTextures(1, it, 0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, it[0])
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        }[0]

        fun createTexture2d(): Int = IntArray(1).also {
            GLES30.glGenTextures(1, it, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, it[0])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        }[0]
    }

    companion object {
        const val CAMERA_WIDTH = 1920
        const val CAMERA_HEIGHT = 1080

        private const val TAG = "VhsRenderer"
        private const val FULL_RATE = 30f
        private const val FRAME_TOLERANCE_NS = 6_000_000L

        private const val VERTEX_SHADER_300 = """#version 300 es
out vec2 vUv;
const vec2 POSITIONS[4] = vec2[4](vec2(-1.,-1.), vec2(1.,-1.), vec2(-1.,1.), vec2(1.,1.));
void main() { vec2 p=POSITIONS[gl_VertexID]; gl_Position=vec4(p,0.,1.); vUv=p*.5+.5; }
"""
        private const val VERTEX_SHADER_100 = """#version 100
attribute vec2 aPosition;
varying vec2 vUv;
void main() { gl_Position=vec4(aPosition,0.,1.); vUv=aPosition*.5+.5; }
"""
        private val FRAGMENT_SHADER_300 = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : enable
precision highp float;
in vec2 vUv;
out vec4 outColor;
#define VHS_TEXTURE texture
#define VHS_OUTPUT outColor
""" + FRAGMENT_SHADER_BODY

        private val FRAGMENT_SHADER_100 = """#version 100
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vUv;
#define VHS_TEXTURE texture2D
#define VHS_OUTPUT gl_FragColor
""" + FRAGMENT_SHADER_BODY

        private const val FRAGMENT_SHADER_BODY = """
uniform samplerExternalOES uCamera;
uniform sampler2D uOverlay;
uniform mat4 uTexMatrix;
uniform vec3 uTint;
uniform float uTime,uAspect,uTarget,uLumaBlur,uChromaBleed,uColorNoise,uHeadHeight,uHeadStrength,uJitter,uTear,uGrain,uVignette;
uniform float uGlitch,uSat,uWarm,uFade,uScan,uScanCount,uTrack,uDropout,uWobble,uGhost,uCurve,uMono;
uniform float uContrast,uFlicker,uScratch,uDust,uWeave,uGate,uLeak,uPixel,uLevels,uOrtho,uTwo,uClean;
float hash(vec2 p){ return fract(sin(dot(p,vec2(127.1,311.7))+uTime*41.3)*43758.5453); }
float still(vec2 p){ return fract(sin(dot(p,vec2(12.9898,78.233)))*43758.5453); }
float bayer(vec2 a){ return fract(a.x*.5+a.y*a.y*.75); }
vec3 rgb2yiq(vec3 c){ return mat3(.299,.596,.211,.587,-.274,-.523,.114,-.322,.312)*c; }
vec3 yiq2rgb(vec3 c){ return mat3(1.,1.,1.,.956,-.272,-1.106,.621,-.647,1.703)*c; }
vec3 sampleCamera(vec2 uv){ return VHS_TEXTURE(uCamera,(uTexMatrix*vec4(uv,0.,1.)).xy).rgb; }
void main(){
  vec2 uv=vUv; bool bars=false;
  if(uAspect>uTarget){ float w=uTarget/uAspect; bars=abs(uv.x-.5)>.5*w; uv.x=(uv.x-(.5-.5*w))/w; }
  else { float h=uAspect/uTarget; bars=abs(uv.y-.5)>.5*h; uv.y=(uv.y-(.5-.5*h))/h; }
  if(bars){ VHS_OUTPUT=vec4(0.,0.,0.,1.); return; }
  if(uClean>.5){ VHS_OUTPUT=vec4(sampleCamera(uv),1.); return; }
  vec2 cc=uv-.5; uv=.5+cc*(1.+uCurve*dot(cc,cc));
  if(uv.x<0.||uv.x>1.||uv.y<0.||uv.y>1.){ VHS_OUTPUT=vec4(0.,0.,0.,1.); return; }
  vec2 gate=uv;
  float line=floor(uv.y*1080.); float event=step(1.-uGlitch,hash(vec2(floor(uTime*3.),17.)));
  float tearBand=smoothstep(.018,0.,abs(uv.y-hash(vec2(floor(uTime*3.),9.))));
  uv.y=fract(uv.y+sin(uTime*47.)*uJitter*event);
  uv.x+=tearBand*uTear*event*sin(line*.31+uTime*13.);
  uv.x+=uWobble*sin(uv.y*38.+uTime*5.)*(.6+.4*sin(uTime*1.7));
  float film=floor(uTime*18.);
  uv=.5+(uv-.5)*(1.-3.2*uWeave)+uWeave*vec2(sin(uTime*2.3)+.5*sin(uTime*7.1),sin(uTime*1.7)+.8*(still(vec2(film,1.))-.5));
  float track=uTrack*(1.-smoothstep(0.,.07,abs(uv.y-fract(uTime*.11))));
  float lineNoise=hash(vec2(line,floor(uTime*60.)));
  uv.x+=track*.05*(lineNoise-.5);
  float head=1.-smoothstep(0.,max(uHeadHeight,.0001),uv.y);
  vec2 ouv=uv;
  uv.x+=head*uHeadStrength*sin(uv.y*180.+uTime*28.);
  vec2 cell=floor(gl_FragCoord.xy);
  if(uPixel>0.){ vec2 grid=vec2(floor(uPixel*uTarget),floor(uPixel)); cell=floor(uv*grid); uv=(cell+.5)/grid; }
  vec3 center=sampleCamera(uv); vec3 left=sampleCamera(uv-vec2(uLumaBlur,0.)); vec3 right=sampleCamera(uv+vec2(uLumaBlur,0.));
  float y=(rgb2yiq(left).x+2.*rgb2yiq(center).x+rgb2yiq(right).x)*.25;
  if(uGhost>0.){ y=mix(y,rgb2yiq(sampleCamera(uv-vec2(.035,0.))).x,uGhost*.5); }
  vec3 c1=rgb2yiq(sampleCamera(uv-vec2(uChromaBleed,0.))); vec3 c2=rgb2yiq(sampleCamera(uv+vec2(uChromaBleed,0.)));
  float n=hash(vec2(line,floor(uTime*30.)))-.5;
  vec3 color=yiq2rgb(vec3(y,(c1.y+c2.y)*.5*uSat+n*uColorNoise+uWarm*.07,(c1.z+c2.z)*.5*uSat-n*uColorNoise));
  color=mix(color,vec3(.52,.5,.55),uFade);
  color=(color-.5)*uContrast+.5;
  float teal=mix(color.g,color.b,.5);
  color=mix(color,vec3(color.r,teal*.95,teal*.82),uTwo);
  float grey=dot(color,mix(vec3(.299,.587,.114),vec3(.06,.52,.42),uOrtho));
  color=mix(color,vec3(grey),uMono);
  if(uLevels>0.){ float d=bayer(floor(cell*.5))*.25+bayer(cell); color=floor(clamp(color,0.,1.)*(uLevels-1.)+d)/(uLevels-1.); }
  color*=mix(vec3(1.),uTint,uMono);
  color+=(hash(gl_FragCoord.xy+uTime)-.5)*uGrain;
  color*=1.+uFlicker*(still(vec2(film,4.))-.5+.3*sin(uTime*11.));
  if(uScratch>0.){
    float t1=floor(uTime*.8); float t2=floor(uTime*1.3+.5);
    float s1=step(1.-uScratch,still(vec2(t1,21.)))*step(.2,still(vec2(film,23.)))*(1.-smoothstep(0.,.0016,abs(ouv.x-still(vec2(t1,22.))-.003*sin(uTime*9.))));
    float s2=step(1.-uScratch*.7,still(vec2(t2,31.)))*(1.-smoothstep(0.,.0012,abs(ouv.x-still(vec2(t2,32.)))));
    color=mix(color,vec3(.92),s1*.55); color=mix(color,vec3(.04),s2*.6);
  }
  if(uDust>0.){
    vec2 dg=ouv*vec2(9.*uTarget,9.); vec2 di=floor(dg)+film*vec2(3.1,7.7);
    float dr=.03+.09*still(di+5.);
    float speck=step(1.-uDust*.1,still(di))*(1.-smoothstep(dr*.5,dr,length(fract(dg)-vec2(still(di+1.3),still(di+2.7)))));
    color=mix(color,vec3(step(.75,still(di+9.))),speck*.85);
  }
  if(uLeak>0.){ color+=uLeak*max(0.,sin(uTime*.37))*(1.-smoothstep(0.,.5,ouv.x+.12*sin(uTime*.8+ouv.y*2.)))*vec3(.9,.38,.07); }
  color-=head*.08*(.5+.5*sin(line*2.1+uTime*31.));
  color=mix(color,vec3(hash(vec2(floor(uv.x*220.),line))),track*.65);
  float streakLine=floor(line*.5);
  float streakStart=hash(vec2(streakLine,7.));
  float streak=step(1.-uDropout*.02,hash(vec2(streakLine,3.)))*step(streakStart,uv.x)*step(uv.x,streakStart+.06+.2*hash(vec2(streakLine,5.)));
  color=mix(color,vec3(1.),streak*.85);
  color*=1.-uScan*(.5+.5*sin(uv.y*uScanCount*6.2831853));
  vec2 q=uv*(1.-uv.yx); color*=1.-uVignette*(1.-16.*q.x*q.y);
  vec2 gq=abs(gate-.5)*2.; color*=mix(1.,1.-smoothstep(.09,.14,length(max(gq-.86,0.))),uGate);
  vec4 osd=VHS_TEXTURE(uOverlay,vec2(ouv.x,1.-ouv.y)); color=mix(color,osd.rgb,osd.a);
  VHS_OUTPUT=vec4(clamp(color,0.,1.),1.);
}
"""
    }
}
