package com.example.data.tts

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.example.data.media.AndroidNativeMediaMuxer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Bộ giải mã MP3 -> PCM mono 16-bit và ghi tệp WAV dùng chung cho các nguồn giọng trực tuyến
 * (Edge Neural TTS & Google Dịch TTS), kèm nén/giãn tốc độ giữ tông giọng (SOLA) không giới hạn trần tốc độ.
 */
internal object Mp3ToWavDecoder {

    data class DecodedPcm(
        val pcmBytes: ByteArray,
        val sampleRate: Int,
    )

    fun decodeMp3FileToMonoPcm(mp3File: File): DecodedPcm {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        val out = ByteArrayOutputStream(32768)
        var sampleRate = 24000
        var channels = 1

        try {
            extractor.setDataSource(mp3File.absolutePath)
            var audioTrack = -1
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    break
                }
            }
            if (audioTrack < 0) return DecodedPcm(ByteArray(0), sampleRate)

            extractor.selectTrack(audioTrack)
            val format = extractor.getTrackFormat(audioTrack)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return DecodedPcm(ByteArray(0), sampleRate)

            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(format, null, null, 0)
            decoder.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var scratch = ByteArray(16384)

            while (!outputDone) {
                var madeProgress = false
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(0L)
                    if (inIdx >= 0) {
                        madeProgress = true
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(inBuf, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = decoder.dequeueOutputBuffer(info, if (madeProgress) 0L else 1_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = decoder.outputFormat
                        if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                    outIdx >= 0 -> {
                        if (info.size > 0) {
                            val outBuf = decoder.getOutputBuffer(outIdx)!!
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            if (scratch.size < info.size) scratch = ByteArray(info.size)
                            outBuf.get(scratch, 0, info.size)
                            if (channels <= 1) {
                                out.write(scratch, 0, info.size)
                            } else {
                                val frames = (info.size / 2) / channels
                                val monoBytes = ByteArray(frames * 2)
                                for (i in 0 until frames) {
                                    var sum = 0
                                    val base = i * channels * 2
                                    for (c in 0 until channels) {
                                        val idx = base + c * 2
                                        sum += (scratch[idx + 1].toInt() shl 8) or (scratch[idx].toInt() and 0xFF)
                                    }
                                    val mono = (sum / channels).coerceIn(-32768, 32767)
                                    monoBytes[i * 2] = (mono and 0xFF).toByte()
                                    monoBytes[i * 2 + 1] = ((mono shr 8) and 0xFF).toByte()
                                }
                                out.write(monoBytes)
                            }
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
        return DecodedPcm(out.toByteArray(), sampleRate)
    }

    /**
     * Đổi tốc độ PCM mono 16-bit bằng thuật toán SOLA giữ nguyên tông giọng (không bị giọng sóc chuột).
     * - speedFactor > 1.02f: nén nhanh bằng SOLA (không giới hạn trần tốc độ).
     * - speedFactor < 0.98f: kéo giãn chậm bằng SOLA overlap-add.
     */
    fun applySpeedToMonoPcmBytes(
        pcmBytes: ByteArray,
        sampleRate: Int,
        speedFactor: Float,
    ): ByteArray {
        val sampleCount = pcmBytes.size / 2
        if (sampleCount <= 0 || kotlin.math.abs(speedFactor - 1.0f) <= 0.02f) {
            return pcmBytes
        }
        val safeSpeed = speedFactor.coerceAtLeast(0.5f)
        val inputShorts = bytesToShortsLe(pcmBytes, sampleCount)
        val targetSamples = max(1, (sampleCount.toDouble() / safeSpeed.toDouble()).roundToInt())

        val scaled = if (targetSamples < sampleCount) {
            AndroidNativeMediaMuxer.timeScaleMonoPcmSola(
                input = inputShorts,
                targetSamples = targetSamples,
                sampleRate = sampleRate,
            )
        } else {
            stretchMonoPcmSola(
                input = inputShorts,
                targetSamples = targetSamples,
                sampleRate = sampleRate,
            )
        }
        return shortsToBytesLe(scaled)
    }

    private fun stretchMonoPcmSola(
        input: ShortArray,
        targetSamples: Int,
        sampleRate: Int,
    ): ShortArray {
        if (targetSamples <= input.size || input.size < 256) return input
        val win = (sampleRate * 24 / 1000).coerceIn(256, 1024)
        val ov = (win / 3).coerceAtLeast(64)
        val hopOut = (win - ov).coerceAtLeast(64)
        if (input.size <= win) return input

        val out = ShortArray(targetSamples)
        System.arraycopy(input, 0, out, 0, min(win, targetSamples))
        val speed = input.size.toDouble() / targetSamples.toDouble() // < 1.0
        var outPos = hopOut

        while (outPos < targetSamples) {
            val inPos = (outPos.toDouble() * speed).roundToInt().coerceIn(0, input.size - 1)
            val crossLen = min(ov, min(targetSamples - outPos, input.size - inPos))
            if (crossLen > 0) {
                val invCross = 1f / crossLen.toFloat()
                for (j in 0 until crossLen) {
                    val alpha = j * invCross
                    val blended = out[outPos + j] * (1f - alpha) + input[inPos + j] * alpha
                    out[outPos + j] = blended.roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        .toShort()
                }
            }
            val bodyStart = crossLen
            val bodyLen = min(
                win - bodyStart,
                min(targetSamples - (outPos + bodyStart), input.size - (inPos + bodyStart))
            )
            if (bodyLen > 0) {
                System.arraycopy(input, inPos + bodyStart, out, outPos + bodyStart, bodyLen)
            }
            outPos += hopOut
        }
        return AndroidNativeMediaMuxer.applyEdgeFade(out, sampleRate)
    }

    fun writeWavFile(outFile: File, pcmData: ByteArray, sampleRate: Int, channels: Int = 1) {
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val dataSize = pcmData.size
        val riffChunkSize = 36 + dataSize

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffChunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        FileOutputStream(outFile).use { fos ->
            fos.write(header)
            fos.write(pcmData)
        }
    }

    fun bytesToShortsLe(bytes: ByteArray, count: Int = bytes.size / 2): ShortArray {
        val out = ShortArray(count)
        for (i in 0 until count) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort()
        }
        return out
    }

    fun shortsToBytesLe(shorts: ShortArray): ByteArray {
        val out = ByteArray(shorts.size * 2)
        for (i in shorts.indices) {
            val v = shorts[i].toInt()
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        return out
    }
}
