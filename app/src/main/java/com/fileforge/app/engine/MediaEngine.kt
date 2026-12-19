package com.fileforge.app.engine

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.BufferedOutputStream
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.io.IOException
import kotlinx.coroutines.suspendCancellableCoroutine
import com.naman14.androidlame.AndroidLame
import com.naman14.androidlame.LameBuilder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object MediaEngine {
    suspend fun convertVideoToMp4(context: Context, inputUri: Uri, outputUri: Uri) {
        transcodeAndCopy(context, inputUri, outputUri, ".mp4", removeVideo = false)
    }

    suspend fun extractAudioToM4a(context: Context, inputUri: Uri, outputUri: Uri) {
        transcodeAndCopy(context, inputUri, outputUri, ".m4a", removeVideo = true)
    }


    /**
     * Extracts the first audio track from a local video/audio URI, decodes it to
     * 16-bit PCM with Android MediaCodec, and encodes real MPEG Layer III with LAME.
     * All processing is on-device. The caller should invoke this from a background coroutine.
     */
    fun extractAudioToMp3(
        context: Context,
        inputUri: Uri,
        outputUri: Uri,
        bitrateKbps: Int = 192
    ) {
        require(bitrateKbps in setOf(128, 192, 256, 320)) {
            "Unsupported MP3 bitrate."
        }

        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var lame: AndroidLame? = null
        var output: BufferedOutputStream? = null

        try {
            extractor.setDataSource(context, inputUri, null)

            var audioTrack = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    inputFormat = format
                    break
                }
            }
            if (audioTrack < 0 || inputFormat == null) {
                throw IOException("No audio track was found in this file.")
            }

            extractor.selectTrack(audioTrack)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IOException("Unknown audio codec.")
            val codec = MediaCodec.createDecoderByType(mime)
            decoder = codec
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            val stream = BufferedOutputStream(
                context.contentResolver.openOutputStream(outputUri, "w")
                    ?: throw IOException("Cannot open the MP3 output file.")
            )
            output = stream

            val info = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false
            var outputSampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var outputChannels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            fun createEncoder(sampleRate: Int, channels: Int): AndroidLame {
                if (channels !in 1..2) {
                    throw IOException("This MP3 encoder supports mono or stereo audio.")
                }
                return LameBuilder()
                    .setInSampleRate(sampleRate)
                    .setOutChannels(channels)
                    .setOutBitrate(bitrateKbps)
                    .setOutSampleRate(sampleRate)
                    .build()
            }

            fun encodePcm(buffer: java.nio.ByteBuffer, size: Int) {
                if (size <= 0) return
                val pcmEncoding = if (android.os.Build.VERSION.SDK_INT >= 24) {
                    codec.outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        ?: AudioFormat.ENCODING_PCM_16BIT
                } else {
                    AudioFormat.ENCODING_PCM_16BIT
                }
                if (pcmEncoding != AudioFormat.ENCODING_PCM_16BIT) {
                    throw IOException("Device decoder returned non-16-bit PCM. This input cannot be encoded by this build.")
                }

                val byteCount = size - (size % 2)
                val pcmBuffer = buffer.slice().order(java.nio.ByteOrder.LITTLE_ENDIAN)
                pcmBuffer.limit(byteCount)
                val shorts = ShortArray(byteCount / 2)
                pcmBuffer.asShortBuffer().get(shorts)
                val samplesPerChannel = shorts.size / outputChannels
                if (samplesPerChannel <= 0) return

                val mp3Buffer = ByteArray(7200 + (shorts.size * 2.5).toInt())
                val encoded = if (outputChannels == 2) {
                    lame!!.encodeBufferInterLeaved(shorts, samplesPerChannel, mp3Buffer)
                } else {
                    lame!!.encode(shorts, shorts, samplesPerChannel, mp3Buffer)
                }
                if (encoded > 0) stream.write(mp3Buffer, 0, encoded)
            }

            while (!outputEos) {
                if (!inputEos) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                            ?: throw IOException("Decoder input buffer unavailable.")
                        inputBuffer.clear()
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(
                                inputIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputEos = true
                        } else {
                            codec.queueInputBuffer(
                                inputIndex, 0, sampleSize,
                                extractor.sampleTime, 0
                            )
                            extractor.advance()
                        }
                    }
                }

                val outputIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val decodedFormat = codec.outputFormat
                        outputSampleRate = decodedFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        outputChannels = decodedFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        lame?.close()
                        lame = createEncoder(outputSampleRate, outputChannels)
                    }
                    outputIndex >= 0 -> {
                        val encodedBuffer = codec.getOutputBuffer(outputIndex)
                        if (info.size > 0 && encodedBuffer != null) {
                            if (lame == null) {
                                lame = createEncoder(outputSampleRate, outputChannels)
                            }
                            encodedBuffer.position(info.offset)
                            encodedBuffer.limit(info.offset + info.size)
                            encodePcm(encodedBuffer.slice(), info.size)
                        }
                        outputEos =
                            (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }

            val finalBuffer = ByteArray(7200)
            val flushed = lame?.flush(finalBuffer) ?: 0
            if (flushed > 0) stream.write(finalBuffer, 0, flushed)
            stream.flush()
        } finally {
            try { output?.close() } catch (_: Exception) {}
            try { lame?.close() } catch (_: Exception) {}
            try { decoder?.stop() } catch (_: Exception) {}
            try { decoder?.release() } catch (_: Exception) {}
            extractor.release()
        }
    }

    private suspend fun transcodeAndCopy(
        context: Context,
        inputUri: Uri,
        outputUri: Uri,
        extension: String,
        removeVideo: Boolean
    ) {
        val temp = File.createTempFile("fileforge_", extension, context.cacheDir)
        try {
            val edited = EditedMediaItem.Builder(MediaItem.fromUri(inputUri))
                .setRemoveVideo(removeVideo)
                .build()

            suspendCancellableCoroutine<Unit> { continuation ->
                val transformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(
                            composition: androidx.media3.transformer.Composition,
                            exportResult: ExportResult
                        ) {
                            if (continuation.isActive) continuation.resume(Unit)
                        }

                        override fun onError(
                            composition: androidx.media3.transformer.Composition,
                            exportResult: ExportResult,
                            exportException: ExportException
                        ) {
                            if (continuation.isActive) continuation.resumeWithException(exportException)
                        }
                    })
                    .build()

                continuation.invokeOnCancellation { transformer.cancel() }
                try {
                    transformer.start(edited, temp.absolutePath)
                } catch (e: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
            }

            context.contentResolver.openOutputStream(outputUri, "w")?.use { output ->
                temp.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IOException("Cannot open output destination.")
        } finally {
            temp.delete()
        }
    }
}
