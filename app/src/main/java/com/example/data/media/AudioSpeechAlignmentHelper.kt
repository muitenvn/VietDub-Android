package com.example.data.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.example.domain.model.SubtitleCue
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class CueTimingWindow(
    val startMs: Long,
    val endMs: Long,
    val refinedByAudio: Boolean,
)

/**
 * Hỗ trợ bám sát lời nói thực tế bằng cách phân tích năng lượng âm thanh (RMS envelope)
 * của tệp video cục bộ/đã tải sẵn, và tính hệ số nén tốc độ SOLA không giới hạn trần
 * để giọng Việt khớp chính xác với thời lượng nói thực tế (1x, 2x, 3x...).
 */
object AudioSpeechAlignmentHelper {

    const val FRAME_DURATION_MS = 20L

    /**
     * Tính hệ số nén tốc độ cần thiết để tệp WAV đã tạo nằm gọn trong khoảng thời gian nói của câu.
     * Không đặt trần tốc độ tối đa khi bật tự động khớp mốc thời gian.
     */
    fun computeExactCompressionFactor(
        actualWavMs: Long,
        targetWindowMs: Long,
        toleranceMs: Long = 35L,
    ): Float {
        if (actualWavMs <= 0L || targetWindowMs <= 120L) return 1.0f
        if (actualWavMs <= targetWindowMs + toleranceMs) return 1.0f
        return (actualWavMs.toFloat() / targetWindowMs.toFloat()).coerceAtLeast(1.0f)
    }

    /**
     * Từ mảng năng lượng RMS theo từng khung 20ms, tìm điểm bắt đầu và kết thúc có tiếng nói thực sự
     * trong phạm vi câu phụ đề (cộng biên an toàn nhẹ để không bị cắt âm đầu/cuối).
     */
    fun findSpeechBoundsFromRmsEnvelope(
        rmsByFrame: FloatArray,
        frameMs: Long,
        windowStartMs: Long,
        windowEndMs: Long,
        searchPadMs: Long = 220L,
        edgeCushionMs: Long = 50L,
    ): CueTimingWindow {
        val fallback = CueTimingWindow(
            startMs = windowStartMs,
            endMs = max(windowStartMs + 250L, windowEndMs),
            refinedByAudio = false,
        )
        if (rmsByFrame.isEmpty() || frameMs <= 0L || windowEndMs <= windowStartMs) {
            return fallback
        }

        val maxFrame = rmsByFrame.size - 1
        val startIdx = (((windowStartMs - searchPadMs).coerceAtLeast(0L)) / frameMs).toInt().coerceIn(0, maxFrame)
        val endIdx = (((windowEndMs + searchPadMs).coerceAtLeast(0L)) / frameMs).toInt().coerceIn(startIdx, maxFrame)
        val count = endIdx - startIdx + 1
        if (count < 4) return fallback

        val sorted = FloatArray(count) { rmsByFrame[startIdx + it] }.apply { sort() }
        val noiseFloor = sorted[(count * 0.20f).toInt().coerceIn(0, count - 1)]
        val peak = sorted[count - 1]
        if (peak < 0.015f || peak <= noiseFloor * 1.4f) {
            // Âm thanh quá phẳng hoặc gần như im lặng -> giữ nguyên mốc phụ đề
            return fallback
        }

        val threshold = max(0.018f, max(noiseFloor * 2.2f, peak * 0.22f))
        var firstActive = -1
        var lastActive = -1
        for (i in startIdx..endIdx) {
            if (rmsByFrame[i] >= threshold) {
                if (firstActive == -1) firstActive = i
                lastActive = i
            }
        }
        if (firstActive == -1 || lastActive == -1 || lastActive <= firstActive) {
            return fallback
        }

        val detectedStart = (firstActive * frameMs - edgeCushionMs).coerceAtLeast(0L)
        val detectedEnd = ((lastActive + 1) * frameMs + edgeCushionMs)
        // Không thu hẹp quá mức gây nén giọng bất thường cho câu quá ngắn
        if (detectedEnd - detectedStart < 280L) {
            return fallback
        }
        // Không cho điểm bắt đầu lệch quá xa ngoài cửa sổ phụ đề gốc
        val safeStart = detectedStart.coerceIn(
            (windowStartMs - searchPadMs).coerceAtLeast(0L),
            max(windowStartMs, windowEndMs - 260L),
        )
        val safeEnd = detectedEnd.coerceIn(
            safeStart + 260L,
            windowEndMs + searchPadMs,
        )
        return CueTimingWindow(
            startMs = safeStart,
            endMs = safeEnd,
            refinedByAudio = true,
        )
    }

    /**
     * Giải mã tuần tự luồng âm thanh của tệp video cục bộ/đã tải sẵn để dựng đường bao năng lượng RMS (mỗi 20ms),
     * từ đó căn lại mốc bắt đầu/kết thúc từng câu theo tiếng nói thật.
     */
    fun refineCueWindowsFromVideoAudio(
        context: Context,
        videoSourceUri: String,
        cues: List<SubtitleCue>,
    ): Map<Int, CueTimingWindow> {
        if (videoSourceUri.isBlank() || cues.isEmpty()) return emptyMap()
        val isLocal = videoSourceUri.startsWith("content://", ignoreCase = true) ||
            videoSourceUri.startsWith("file://", ignoreCase = true) ||
            (videoSourceUri.startsWith("/") && File(videoSourceUri).exists())
        if (!isLocal) return emptyMap()

        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        return try {
            when {
                videoSourceUri.startsWith("content://", ignoreCase = true) ||
                    videoSourceUri.startsWith("file://", ignoreCase = true) -> {
                    extractor.setDataSource(context, Uri.parse(videoSourceUri), null)
                }
                else -> extractor.setDataSource(videoSourceUri)
            }

            var audioTrack = -1
            var sampleRate = 44100
            var channels = 1
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    }
                    break
                }
            }
            if (audioTrack < 0) return emptyMap()

            extractor.selectTrack(audioTrack)
            val format = extractor.getTrackFormat(audioTrack)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return emptyMap()
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(format, null, null, 0)
            decoder.start()

            val info = MediaCodec.BufferInfo()
            val samplesPerFrame = max(1, (sampleRate * FRAME_DURATION_MS / 1000L).toInt())
            val maxFrames = (60 * 60 * 1000L / FRAME_DURATION_MS).toInt() // Tối đa 60 phút để tránh tốn RAM
            val rmsList = ArrayList<Float>(4096)
            var frameSumSq = 0.0
            var frameSampleCount = 0
            var scratch = ByteArray(16384)
            var inputDone = false
            var outputDone = false

            while (!outputDone && rmsList.size < maxFrames) {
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

                val outIdx = decoder.dequeueOutputBuffer(info, if (madeProgress) 0L else 1_500L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = decoder.outputFormat
                        if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                        }
                        if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                    }
                    outIdx >= 0 -> {
                        if (info.size > 0) {
                            val outBuf = decoder.getOutputBuffer(outIdx)!!
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            if (scratch.size < info.size) scratch = ByteArray(info.size)
                            outBuf.get(scratch, 0, info.size)

                            val frameByteStep = channels * 2
                            val framesInChunk = info.size / frameByteStep
                            for (f in 0 until framesInChunk) {
                                var monoSum = 0
                                val base = f * frameByteStep
                                for (c in 0 until channels) {
                                    val idx = base + c * 2
                                    val lo = scratch[idx].toInt() and 0xFF
                                    val hi = scratch[idx + 1].toInt()
                                    monoSum += ((hi shl 8) or lo).toShort().toInt()
                                }
                                val norm = (monoSum / channels) / 32768.0
                                frameSumSq += norm * norm
                                frameSampleCount++
                                if (frameSampleCount >= samplesPerFrame) {
                                    rmsList.add(sqrt(frameSumSq / frameSampleCount).toFloat())
                                    frameSumSq = 0.0
                                    frameSampleCount = 0
                                    if (rmsList.size >= maxFrames) break
                                }
                            }
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            if (frameSampleCount > 0 && rmsList.size < maxFrames) {
                rmsList.add(sqrt(frameSumSq / frameSampleCount).toFloat())
            }
            if (rmsList.isEmpty()) return emptyMap()

            val envelope = FloatArray(rmsList.size) { rmsList[it] }
            val result = HashMap<Int, CueTimingWindow>(cues.size)
            for (cue in cues) {
                val refined = findSpeechBoundsFromRmsEnvelope(
                    rmsByFrame = envelope,
                    frameMs = FRAME_DURATION_MS,
                    windowStartMs = cue.startMs,
                    windowEndMs = cue.endMs,
                )
                result[cue.index] = refined
            }
            result
        } catch (_: Exception) {
            emptyMap()
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }
}
