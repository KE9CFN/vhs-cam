package cat.alysis.vhscam

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Copies the already-filtered H.264 track and transcodes only clean AAC through [AudioDsp]. */
object AudioExportEngine {
    fun export(
        context: Context,
        source: RecordingResult,
        parameters: VhsAudioParameters,
        onFinished: (Result<Uri>) -> Unit,
    ) {
        Thread({ onFinished(runCatching { exportBlocking(context, source, parameters) }) }, "vhs-audio-export").start()
    }

    private fun exportBlocking(context: Context, source: RecordingResult, parameters: VhsAudioParameters): Uri {
        val resolver = context.contentResolver
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        resolver.openFileDescriptor(source.videoUri, "r")!!.use { descriptor ->
            videoExtractor.setDataSource(descriptor.fileDescriptor)
            audioExtractor.setDataSource(descriptor.fileDescriptor)
        }
        val videoIndex = findTrack(videoExtractor, "video/")
        val audioIndex = findTrack(audioExtractor, "audio/")
        check(videoIndex >= 0 && audioIndex >= 0) { "Recording does not contain both video and audio" }
        videoExtractor.selectTrack(videoIndex)
        audioExtractor.selectTrack(audioIndex)
        val sourceVideoFormat = videoExtractor.getTrackFormat(videoIndex)
        val sourceAudioFormat = audioExtractor.getTrackFormat(audioIndex)
        val sampleRate = sourceAudioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)

        val decoder = MediaCodec.createDecoderByType(sourceAudioFormat.getString(MediaFormat.KEY_MIME)!!)
        decoder.configure(sourceAudioFormat, null, null, 0)
        val encodedFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        encoder.configure(encodedFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)

        val exportName = "${source.baseName}-vhs"
        val outputUri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$exportName.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/VHSCam")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }))
        val descriptor = checkNotNull(resolver.openFileDescriptor(outputUri, "rw"))
        val muxer = MediaMuxer(descriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        descriptor.close()
        val videoTrack = muxer.addTrack(sourceVideoFormat)
        var audioTrack = -1
        var muxStarted = false
        val dsp = AudioDsp(sampleRate, parameters.lowPassHz, parameters.wobbleDepth, parameters.wobbleRateHz, parameters.hissLevel)
        val decoderInfo = MediaCodec.BufferInfo()
        val encoderInfo = MediaCodec.BufferInfo()
        var extractorDone = false
        var decoderDone = false
        var encoderDone = false

        try {
            decoder.start()
            encoder.start()
            while (!encoderDone) {
                if (!extractorDone) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val input = checkNotNull(decoder.getInputBuffer(inputIndex))
                        val size = audioExtractor.readSampleData(input, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            extractorDone = true
                        } else {
                            decoder.queueInputBuffer(inputIndex, 0, size, audioExtractor.sampleTime, audioExtractor.sampleFlags)
                            audioExtractor.advance()
                        }
                    }
                }

                if (!decoderDone) {
                    val decodedIndex = decoder.dequeueOutputBuffer(decoderInfo, 10_000)
                    if (decodedIndex >= 0) {
                        val decoded = checkNotNull(decoder.getOutputBuffer(decodedIndex))
                        val pcm = ShortArray(decoderInfo.size / 2)
                        decoded.position(decoderInfo.offset)
                        decoded.limit(decoderInfo.offset + decoderInfo.size)
                        decoded.order(ByteOrder.nativeOrder()).asShortBuffer().get(pcm)
                        val processed = if (pcm.isEmpty()) pcm else dsp.process(pcm)
                        queuePcm(encoder, processed, decoderInfo.presentationTimeUs, decoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)
                        decoder.releaseOutputBuffer(decodedIndex, false)
                        decoderDone = decoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    }
                }

                when (val encodedIndex = encoder.dequeueOutputBuffer(encoderInfo, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        audioTrack = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxStarted = true
                        copyVideo(videoExtractor, muxer, videoTrack)
                    }
                    else -> if (encodedIndex >= 0) {
                        if (encoderInfo.size > 0 && muxStarted) {
                            val encoded = checkNotNull(encoder.getOutputBuffer(encodedIndex))
                            encoded.position(encoderInfo.offset)
                            encoded.limit(encoderInfo.offset + encoderInfo.size)
                            muxer.writeSampleData(audioTrack, encoded, encoderInfo)
                        }
                        encoderDone = encoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        encoder.releaseOutputBuffer(encodedIndex, false)
                    }
                }
            }
            check(muxStarted)
            muxer.stop()
            resolver.update(outputUri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            MediaSidecar.write(context, exportName, parameters)
            return outputUri
        } catch (error: Throwable) {
            resolver.delete(outputUri, null, null)
            throw error
        } finally {
            runCatching { decoder.stop() }
            runCatching { encoder.stop() }
            decoder.release()
            encoder.release()
            runCatching { muxer.release() }
            videoExtractor.release()
            audioExtractor.release()
        }
    }

    private fun queuePcm(encoder: MediaCodec, samples: ShortArray, ptsUs: Long, eos: Boolean) {
        var offset = 0
        var eosQueued = false
        while (offset < samples.size || (eos && !eosQueued)) {
            val index = encoder.dequeueInputBuffer(10_000)
            if (index < 0) continue
            val input = checkNotNull(encoder.getInputBuffer(index)).order(ByteOrder.nativeOrder())
            input.clear()
            val sampleCount = minOf(samples.size - offset, input.remaining() / 2)
            for (i in 0 until sampleCount) input.putShort(samples[offset + i])
            offset += sampleCount
            val flags = if (eos && offset >= samples.size) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
            encoder.queueInputBuffer(index, 0, sampleCount * 2, ptsUs, flags)
            eosQueued = flags != 0
        }
    }

    private fun copyVideo(extractor: MediaExtractor, muxer: MediaMuxer, track: Int) {
        val buffer = ByteBuffer.allocate(2 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        while (true) {
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) return
            info.set(0, size, extractor.sampleTime, extractor.sampleFlags)
            muxer.writeSampleData(track, buffer, info)
            extractor.advance()
        }
    }

    private fun findTrack(extractor: MediaExtractor, prefix: String): Int =
        (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true
        } ?: -1
}
