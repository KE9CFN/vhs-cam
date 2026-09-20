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
    private val parameters: VhsParameters = VhsParameters(),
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
    private val orientationMatrix = FloatArray(16)
    @Volatile private var cameraRotationDegrees = 0
    @Volatile private var mirrorCamera = false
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
        updateOverlayIfNeeded(elapsed)
        render(outputWidth, outputHeight, elapsed)
        photoCallback?.let { callback ->
            photoCallback = null
            callback(readCurrentFrame())
        }
        val timestampNs = cameraSurfaceTexture?.timestamp ?: System.nanoTime()
        recordingEngine?.renderVideoFrame(timestampNs) {
            render(RecordingEngine.VIDEO_WIDTH, RecordingEngine.VIDEO_HEIGHT, elapsed)
        }
    }

    private fun render(width: Int, height: Int, time: Float) {
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uCamera"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, overlayTexture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uOverlay"), 1)
        val rotationDegrees = cameraRotationDegrees
        Matrix.setIdentityM(orientationMatrix, 0)
        Matrix.translateM(orientationMatrix, 0, 0.5f, 0.5f, 0f)
        if (mirrorCamera) Matrix.scaleM(orientationMatrix, 0, -1f, 1f, 1f)
        Matrix.rotateM(orientationMatrix, 0, rotationDegrees.toFloat(), 0f, 0f, 1f)
        Matrix.translateM(orientationMatrix, 0, -0.5f, -0.5f, 0f)
        Matrix.multiplyMM(orientedTextureMatrix, 0, textureMatrix, 0, orientationMatrix, 0)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, "uTexMatrix"), 1, false, orientedTextureMatrix, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uTime"), time)
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uAspect"),
            if (rotationDegrees % 180 == 0) width.toFloat() / height else height.toFloat() / width,
        )
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uLumaBlur"), parameters.lumaBlurPixels / CAMERA_WIDTH)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uChromaBleed"), parameters.chromaBleedPixels / CAMERA_WIDTH)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uColorNoise"), parameters.colorNoise)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uHeadHeight"), parameters.headSwitchHeight)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uHeadStrength"), parameters.headSwitchStrength)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uJitter"), parameters.verticalJitter)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uTear"), parameters.lineTearStrength)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uGrain"), parameters.grain)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uVignette"), parameters.vignette)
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

    private fun updateOverlayIfNeeded(elapsed: Float) {
        val second = elapsed.toLong()
        if (second == overlaySecond) return
        overlaySecond = second
        val bitmap = Bitmap.createBitmap(1024, 768, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 106, 0)
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 42f
            isFakeBoldText = true
            setShadowLayer(2f, 2f, 2f, Color.BLACK)
        }
        val date = SimpleDateFormat("dd MM yyyy  HH:mm:ss", Locale.US).format(Date())
        canvas.drawText(date, 52f, 700f, paint)
        canvas.drawText("PLAY ▶", 52f, 72f, paint)
        if (isRecording && second % 2L == 0L) canvas.drawText("REC ●", 820f, 72f, paint)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, overlayTexture)
        android.opengl.GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        bitmap.recycle()
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture?) {
        synchronized(this) { frameAvailable = true }
        view.requestRender()
    }

    fun setRecording(engine: RecordingEngine?) {
        recordingEngine = engine
        isRecording = engine != null
        overlaySecond = -1
    }

    fun setCameraTransform(rotationDegrees: Int, mirror: Boolean) {
        cameraRotationDegrees = ((rotationDegrees % 360) + 360) % 360
        mirrorCamera = mirror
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
                val a = pixels.get(source + 3).toInt() and 0xff
                colors[destinationY * outputWidth + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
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
uniform float uTime,uAspect,uLumaBlur,uChromaBleed,uColorNoise,uHeadHeight,uHeadStrength,uJitter,uTear,uGrain,uVignette;
float hash(vec2 p){ return fract(sin(dot(p,vec2(127.1,311.7))+uTime*41.3)*43758.5453); }
vec3 rgb2yiq(vec3 c){ return mat3(.299,.596,.211,.587,-.274,-.523,.114,-.322,.312)*c; }
vec3 yiq2rgb(vec3 c){ return mat3(1.,1.,1.,.956,-.272,-1.106,.621,-.647,1.703)*c; }
vec3 sampleCamera(vec2 uv){ return VHS_TEXTURE(uCamera,(uTexMatrix*vec4(uv,0.,1.)).xy).rgb; }
void main(){
  const float target=1.3333333;
  vec2 uv=vUv; bool bars=false;
  if(uAspect>target){ float w=target/uAspect; bars=abs(uv.x-.5)>.5*w; uv.x=(uv.x-(.5-.5*w))/w; }
  else { float h=uAspect/target; bars=abs(uv.y-.5)>.5*h; uv.y=(uv.y-(.5-.5*h))/h; }
  if(bars){ VHS_OUTPUT=vec4(0.,0.,0.,1.); return; }
  float line=floor(uv.y*1080.); float event=step(.965,hash(vec2(floor(uTime*3.),17.)));
  float tearBand=smoothstep(.018,0.,abs(uv.y-hash(vec2(floor(uTime*3.),9.))));
  uv.y=fract(uv.y+sin(uTime*47.)*uJitter*event);
  uv.x+=tearBand*uTear*event*sin(line*.31+uTime*13.);
  float head=smoothstep(1.-uHeadHeight,1.,uv.y);
  uv.x+=head*uHeadStrength*sin(uv.y*180.+uTime*28.);
  vec3 center=sampleCamera(uv); vec3 left=sampleCamera(uv-vec2(uLumaBlur,0.)); vec3 right=sampleCamera(uv+vec2(uLumaBlur,0.));
  float y=(rgb2yiq(left).x+2.*rgb2yiq(center).x+rgb2yiq(right).x)*.25;
  vec3 c1=rgb2yiq(sampleCamera(uv-vec2(uChromaBleed,0.))); vec3 c2=rgb2yiq(sampleCamera(uv+vec2(uChromaBleed,0.)));
  float n=hash(vec2(line,floor(uTime*30.)))-.5;
  vec3 color=yiq2rgb(vec3(y,(c1.y+c2.y)*.5+n*uColorNoise,(c1.z+c2.z)*.5-n*uColorNoise));
  color+=(hash(gl_FragCoord.xy+uTime)-.5)*uGrain;
  color-=head*.08*(.5+.5*sin(line*2.1+uTime*31.));
  vec2 q=uv*(1.-uv.yx); color*=1.-uVignette*(1.-16.*q.x*q.y);
  vec4 osd=VHS_TEXTURE(uOverlay,vec2(uv.x,1.-uv.y)); color=mix(color,osd.rgb,osd.a);
  VHS_OUTPUT=vec4(clamp(color,0.,1.),1.);
}
"""
    }
}
