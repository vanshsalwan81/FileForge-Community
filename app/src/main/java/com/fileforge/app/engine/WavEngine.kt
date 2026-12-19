package com.fileforge.app.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decodes a supported audio file (including MP3) to standard 16-bit PCM WAV locally. */
object WavEngine {
    fun convertToWav(context: Context, inputUri: Uri, outputUri: Uri) {
        val temp = File.createTempFile("fileforge_pcm_", ".wav", context.cacheDir)
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(context, inputUri, null)
            var track = -1
            var sourceFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i; sourceFormat = format; break
                }
            }
            if (track < 0 || sourceFormat == null) throw IOException("No supported audio track was found.")
            extractor.selectTrack(track)
            val mime = sourceFormat.getString(MediaFormat.KEY_MIME) ?: throw IOException("Unknown audio format.")
            val codec = MediaCodec.createDecoderByType(mime)
            decoder = codec
            codec.configure(sourceFormat, null, null, 0)
            codec.start()

            var sampleRate = sourceFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = sourceFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            if (channels !in 1..2) throw IOException("Only mono and stereo WAV output are supported.")
            var dataBytes = 0L
            RandomAccessFile(temp, "rw").use { wav ->
                wav.write(ByteArray(44)) // Header is finalized after decoding.
                val info = MediaCodec.BufferInfo()
                var inputEos = false
                var outputEos = false
                while (!outputEos) {
                    if (!inputEos) {
                        val inIndex = codec.dequeueInputBuffer(10_000)
                        if (inIndex >= 0) {
                            val inBuffer = codec.getInputBuffer(inIndex) ?: throw IOException("Decoder input buffer unavailable.")
                            inBuffer.clear()
                            val size = extractor.readSampleData(inBuffer, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEos = true
                            } else {
                                codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFormat = codec.outputFormat
                            sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            if (channels !in 1..2) throw IOException("Only mono and stereo WAV output are supported.")
                            if (android.os.Build.VERSION.SDK_INT >= 24 && outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) != android.media.AudioFormat.ENCODING_PCM_16BIT) {
                                throw IOException("This device returned unsupported PCM format.")
                            }
                        }
                        outIndex >= 0 -> {
                            val buffer = codec.getOutputBuffer(outIndex)
                            if (info.size > 0 && buffer != null) {
                                buffer.position(info.offset); buffer.limit(info.offset + info.size)
                                val bytes = ByteArray(info.size)
                                buffer.get(bytes)
                                wav.write(bytes)
                                dataBytes += bytes.size
                                if (dataBytes > 0xFFFF_FFFFL - 36L) throw IOException("Audio is too large for standard WAV output.")
                            }
                            outputEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            codec.releaseOutputBuffer(outIndex, false)
                        }
                    }
                }
                wav.seek(0)
                writeHeader(wav, dataBytes.toLong(), sampleRate, channels)
            }
            context.contentResolver.openOutputStream(outputUri, "w")?.use { out -> temp.inputStream().use { it.copyTo(out) } }
                ?: throw IOException("Unable to open WAV output destination.")
        } finally {
            try { decoder?.stop() } catch (_: Exception) {}
            try { decoder?.release() } catch (_: Exception) {}
            extractor.release()
            temp.delete()
        }
    }

    private fun writeHeader(file: RandomAccessFile, dataSize: Long, sampleRate: Int, channels: Int) {
        val byteRate = sampleRate * channels * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII)); header.putInt((36 + dataSize).toInt())
        header.put("WAVE".toByteArray(Charsets.US_ASCII)); header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16); header.putShort(1.toShort()); header.putShort(channels.toShort())
        header.putInt(sampleRate); header.putInt(byteRate); header.putShort((channels * 2).toShort())
        header.putShort(16.toShort()); header.put("data".toByteArray(Charsets.US_ASCII)); header.putInt(dataSize.toInt())
        file.write(header.array())
    }
}
