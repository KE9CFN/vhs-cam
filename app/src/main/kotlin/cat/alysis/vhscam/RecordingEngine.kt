package cat.alysis.vhscam

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLExt
import android.os.Environment
import android.provider.MediaStore
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class RecordingEngine(
    private val context: Context,
    private val baseName: String,
    private val audioParameters: VhsAudioParameters,
    /** True records an upright 1080x1920 file with the 3:4 frame in it; false the usual 1920x1080. */
    val tall: Boolean,
    private val onFinished: (Result<RecordingResult>) -> Unit,
) {
    val videoWidth = if (tall) VIDEO_HEIGHT else VIDEO_WIDTH
    val videoHeight = if (tall) VIDEO_WIDTH else VIDEO_HEIGHT
    private val resolver = context.contentResolver
    private val videoCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val running = AtomicBoolean(true)
    private lateinit var inputSurface: Surface
    private lateinit var audioRecord: AudioRecord
    private lateinit var muxer: MediaMuxer
    private var outputUri: Uri? = null
    private var encoderEglSurface = EGL14.EGL_NO_SURFACE
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxerStarted = false
    private var audioSamples = 0L

    fun start() {
        val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, videoWidth, videoHeight).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 12_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
        }
        videoCodec.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = videoCodec.createInputSurface()

        val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        audioCodec.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        audioRecord = AudioRecord(
            MediaRecorder.AudioSource.CAMCORDER,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer * 2, 16_384),
        )
        check(audioRecord.state == AudioRecord.STATE_INITIALIZED) { "Microphone could not be initialized" }

        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$baseName.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/VHSCam")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        outputUri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
        val descriptor = checkNotNull(resolver.openFileDescriptor(outputUri!!, "rw"))
        muxer = MediaMuxer(descriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        descriptor.close()

        videoCodec.start()
        audioCodec.start()
        audioRecord.startRecording()
        Thread(::feedAudio, "vhs-audio-capture").start()
        Thread(::drainCodecs, "vhs-codec-drain").start()
    }

    fun renderVideoFrame(timestampNs: Long, draw: () -> Unit) {
        if (!running.get()) return
        if (encoderEglSurface == EGL14.EGL_NO_SURFACE) createEncoderEglSurface()
        val display = EGL14.eglGetCurrentDisplay()
        val drawSurface = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        val readSurface = EGL14.eglGetCurrentSurface(EGL14.EGL_READ)
        val context = EGL14.eglGetCurrentContext()
        check(EGL14.eglMakeCurrent(display, encoderEglSurface, encoderEglSurface, context))
        draw()
        EGLExt.eglPresentationTimeANDROID(display, encoderEglSurface, timestampNs)
        EGL14.eglSwapBuffers(display, encoderEglSurface)
        check(EGL14.eglMakeCurrent(display, drawSurface, readSurface, context))
    }

    private fun createEncoderEglSurface() {
        val display = EGL14.eglGetCurrentDisplay()
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        val count = IntArray(1)
        val attrs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, 0x0040,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            0x3142, 1, // EGL_RECORDABLE_ANDROID
            EGL14.EGL_NONE,
        )
        check(EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, count, 0) && count[0] > 0)
        encoderEglSurface = EGL14.eglCreateWindowSurface(display, configs[0], inputSurface, intArrayOf(EGL14.EGL_NONE), 0)
        check(encoderEglSurface != EGL14.EGL_NO_SURFACE) { "Could not create encoder EGL surface" }
    }

    fun releaseGl() {
        if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(EGL14.eglGetCurrentDisplay(), encoderEglSurface)
            encoderEglSurface = EGL14.EGL_NO_SURFACE
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        audioRecord.stop()
        videoCodec.signalEndOfInputStream()
    }

    private fun feedAudio() {
        val bytes = ByteArray(8_192)
        while (running.get()) {
            val read = audioRecord.read(bytes, 0, bytes.size, AudioRecord.READ_BLOCKING)
            if (read <= 0) continue
            queueAudio(bytes, read, false)
        }
        queueAudio(ByteArray(0), 0, true)
        audioRecord.release()
    }

    private fun queueAudio(bytes: ByteArray, count: Int, eos: Boolean) {
        while (true) {
            val index = audioCodec.dequeueInputBuffer(10_000)
            if (index < 0) continue
            val input = checkNotNull(audioCodec.getInputBuffer(index))
            input.clear()
            if (count > 0) input.put(bytes, 0, count)
            val pts = audioSamples * 1_000_000L / SAMPLE_RATE
            audioSamples += count / 2
            audioCodec.queueInputBuffer(index, 0, count, pts, if (eos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
            return
        }
    }

    private fun drainCodecs() {
        val videoInfo = MediaCodec.BufferInfo()
        val audioInfo = MediaCodec.BufferInfo()
        var videoDone = false
        var audioDone = false
        try {
            while (!videoDone || !audioDone) {
                if (!videoDone) videoDone = drainOne(videoCodec, true, videoInfo)
                if (!audioDone) audioDone = drainOne(audioCodec, false, audioInfo)
                if (running.get()) Thread.sleep(2)
            }
            finishOutput()
        } catch (error: Throwable) {
            cleanup(false)
            onFinished(Result.failure(error))
        }
    }

    private fun drainOne(codec: MediaCodec, video: Boolean, info: MediaCodec.BufferInfo): Boolean {
        when (val index = codec.dequeueOutputBuffer(info, 10_000)) {
            MediaCodec.INFO_TRY_AGAIN_LATER -> return false
            MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                if (video) videoTrack = muxer.addTrack(codec.outputFormat) else audioTrack = muxer.addTrack(codec.outputFormat)
                if (videoTrack >= 0 && audioTrack >= 0 && !muxerStarted) {
                    muxer.start()
                    muxerStarted = true
                }
            }
            else -> if (index >= 0) {
                val output = checkNotNull(codec.getOutputBuffer(index))
                if (info.size > 0 && muxerStarted) {
                    output.position(info.offset)
                    output.limit(info.offset + info.size)
                    muxer.writeSampleData(if (video) videoTrack else audioTrack, output, info)
                }
                codec.releaseOutputBuffer(index, false)
                return info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            }
        }
        return false
    }

    private fun finishOutput() {
        cleanup(true)
        val uri = checkNotNull(outputUri)
        resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        val sidecar = MediaSidecar.write(context, baseName, audioParameters)
        onFinished(Result.success(RecordingResult(uri, sidecar, baseName, audioParameters)))
    }

    private fun cleanup(success: Boolean) {
        runCatching { videoCodec.stop() }
        runCatching { audioCodec.stop() }
        videoCodec.release()
        audioCodec.release()
        inputSurface.release()
        if (muxerStarted) runCatching { muxer.stop() }
        muxer.release()
        if (!success) outputUri?.let { resolver.delete(it, null, null) }
    }

    companion object {
        const val VIDEO_WIDTH = 1920
        const val VIDEO_HEIGHT = 1080
        const val SAMPLE_RATE = 48_000
    }
}

data class RecordingResult(
    val videoUri: Uri,
    val sidecarUri: Uri,
    val baseName: String,
    val audioParameters: VhsAudioParameters,
)
