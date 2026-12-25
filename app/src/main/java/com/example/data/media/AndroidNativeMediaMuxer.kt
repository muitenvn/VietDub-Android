package com.example.data.media

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer as AndroidMediaMuxer
import com.example.domain.model.DubbedAudioSegment
import com.example.domain.model.VietDubException
import com.example.domain.provider.MediaMuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Ghép video lồng tiếng MP4 tốc độ cao trực tiếp trên máy bằng Android MediaExtractor + MediaCodec + MediaMuxer:
 * - Chạy 1 lượt song song (Producer giải mã + trộn PCM trong RAM -> Channel -> Consumer mã hóa AAC + đan xen video).
 * - Loại bỏ hoàn toàn 2 tệp tạm PCM khổng lồ (orig.pcm & mixed.pcm) -> tiết kiệm hàng trăm MB đọc/ghi bộ nhớ flash.
 * - Không ngủ chờ 1ms thừa giữa các khung AAC, dùng Direct ByteBuffer cho khung hình video (không sao chép JNI)
 *   và bộ lấy mẫu lại WAV bằng số nguyên cố định (fixed-point).
 * - Nếu tắt âm gốc (0%), tự dùng đúng tần số WAV của TTS (22050/24000Hz) -> bỏ hoàn toàn bước resample WAV và giảm nửa số mẫu AAC.
 */
class AndroidNativeMediaMuxer : MediaMuxer {

    override val id: String = "android_native_media_muxer"
    override val displayName: String = "Ghép lồng tiếng MP4 song song trên máy (MediaCodec)"
    override val isReady: Boolean = true

    override suspend fun muxDubbedVideo(
        videoPath: String,
        originalAudioVolume: Float,
        dubbedAudioVolume: Float,
        duckingReleaseMs: Long,
        segments: List<DubbedAudioSegment>,
        outputPath: String,
        onProgress: (Float) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val sourceFile = File(videoPath)
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            throw VietDubException.ExtractorFailed("Không tìm thấy tệp video gốc để ghép lồng tiếng.")
        }

        val outFile = File(outputPath)
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()

        onProgress(0.01f)
        val probe = probeSourceVideo(videoPath)
        if (probe.videoTrackIndex < 0) {
            throw VietDubException.ExtractorFailed("Tệp nguồn không chứa luồng hình ảnh hợp lệ.")
        }

        val safeOrigVolume = originalAudioVolume.coerceIn(0f, 1f)
        val safeDubVolume = dubbedAudioVolume.coerceIn(0f, 2f)
        val safeReleaseMs = duckingReleaseMs.coerceAtLeast(100L)
        val hasOrigAudio = probe.audioTrackIndex >= 0 && safeOrigVolume > 0.001f

        // Chọn tần số làm việc tối ưu:
        // - Có âm gốc -> giữ đúng tần số âm gốc (44100/48000Hz) để không resample cả video và không lệch nhịp.
        // - Tắt âm gốc (0%) -> giữ đúng tần số WAV của TTS (22050/24000Hz) để không resample WAV và giảm 50% khối lượng mã hóa AAC.
        val workingSampleRate = if (hasOrigAudio) {
            if (probe.audioSampleRate in SUPPORTED_AAC_SAMPLE_RATES) {
                probe.audioSampleRate
            } else {
                DEFAULT_SAMPLE_RATE
            }
        } else {
            val wavRate = probeFirstValidWavSampleRate(segments)
            if (wavRate != null && wavRate in SUPPORTED_AAC_SAMPLE_RATES) {
                wavRate
            } else if (probe.audioSampleRate in SUPPORTED_AAC_SAMPLE_RATES) {
                probe.audioSampleRate
            } else {
                DEFAULT_SAMPLE_RATE
            }
        }

        // Xếp lịch timeline chặt chẽ:
        // 1. Khi 2 câu cắt/chồng nhau -> ưu tiên chọn 1 giọng, không bao giờ phát chồng 2 giọng lên nhau.
        // 2. Giữ đúng mốc thời gian gốc của từng câu (không đẩy trễ dây chuyền về sau).
        // 3. Nếu WAV dài hơn khung trống trước câu tiếp theo hoặc cuối video -> nén nhịp giữ tông giọng (SOLA) không giới hạn tốc độ.
        // 4. Tổng độ dài âm thanh đầu ra khóa khớp tuyệt đối với thời lượng video gốc (không chạy quá hết video).
        val videoDurationSamples = if (probe.durationUs > 0L) {
            (probe.durationUs * workingSampleRate) / 1_000_000L
        } else {
            0L
        }

        val validInputs = ArrayList<TimelineInput>(segments.size)
        for (seg in segments) {
            currentCoroutineContext().ensureActive()
            val file = File(seg.audioFilePath)
            val estSamples = probeWavSampleCountAtRate(file, workingSampleRate)
            if (estSamples > 0) {
                validInputs.add(
                    TimelineInput(
                        cueIndex = seg.cueIndex,
                        startMs = seg.startMs,
                        endMs = seg.endMs,
                        audioFilePath = seg.audioFilePath,
                        estimatedSamples = estSamples,
                    )
                )
            }
        }

        val planned = planNonOverlappingTimeline(
            inputs = validInputs,
            workingSampleRate = workingSampleRate,
            videoDurationSamples = videoDurationSamples,
        )
        val scheduled = planned.map { slot ->
            ScheduledSegment(
                file = File(slot.audioFilePath),
                startSample = slot.startSample,
                maxSlotSamples = slot.maxSlotSamples,
                expectedOutputSamples = slot.expectedOutputSamples,
            )
        }

        val lastScheduledEnd = scheduled.lastOrNull()?.endSample ?: 0L
        val targetTotalSamples = if (videoDurationSamples > 0L) {
            videoDurationSamples
        } else {
            max(lastScheduledEnd + workingSampleRate / 8, workingSampleRate.toLong())
        }
        val maxSafetySamples = if (videoDurationSamples > 0L) {
            videoDurationSamples
        } else {
            targetTotalSamples
        }

        val pcmChannel = Channel<ByteArray>(capacity = PCM_CHANNEL_CAPACITY)

        try {
            coroutineScope {
                // Luồng 1 (Producer): Giải mã âm gốc (nếu bật) + trộn/ducking với WAV trong RAM -> đẩy khối PCM vào Channel
                val producerJob = launch(Dispatchers.Default) {
                    try {
                        produceMixedPcmStream(
                            videoPath = videoPath,
                            audioTrackIndex = if (hasOrigAudio) probe.audioTrackIndex else -1,
                            workingSampleRate = workingSampleRate,
                            minTargetSamples = targetTotalSamples,
                            maxSafetySamples = maxSafetySamples,
                            scheduled = scheduled,
                            originalVolumeDucked = safeOrigVolume,
                            dubbedVolume = safeDubVolume,
                            duckingReleaseMs = safeReleaseMs,
                            pcmChannel = pcmChannel,
                        )
                        pcmChannel.close()
                    } catch (t: Throwable) {
                        pcmChannel.close(t)
                        throw t
                    }
                }

                // Luồng 2 (Consumer): Mã hóa AAC + đan xen trực tiếp với các gói hình ảnh vào tệp MP4
                try {
                    consumeEncodeAndInterleaveMp4(
                        videoPath = videoPath,
                        videoTrackIndex = probe.videoTrackIndex,
                        workingSampleRate = workingSampleRate,
                        estimatedTotalSamples = targetTotalSamples,
                        pcmChannel = pcmChannel,
                        outputPath = outFile.absolutePath,
                        onProgress = onProgress,
                    )
                } catch (t: Throwable) {
                    pcmChannel.cancel()
                    producerJob.cancel()
                    throw t
                }
            }
        } catch (t: Throwable) {
            runCatching { outFile.delete() }
            throw t
        }

        if (!outFile.exists() || outFile.length() == 0L) {
            throw VietDubException.ExtractorFailed("Xuất video MP4 thất bại (tệp đầu ra trống).")
        }

        onProgress(1.0f)
        outFile.absolutePath
    }

    private data class SourceProbe(
        val videoTrackIndex: Int,
        val audioTrackIndex: Int,
        val audioSampleRate: Int,
        val durationUs: Long,
    )

    private data class ScheduledSegment(
        val file: File,
        val startSample: Long,
        val maxSlotSamples: Int,
        val expectedOutputSamples: Int,
    ) {
        val endSample: Long get() = startSample + expectedOutputSamples
    }

    private data class QueuedAacFrame(
        val data: ByteArray,
        val ptsUs: Long,
        val flags: Int,
    )

    private fun probeSourceVideo(videoPath: String): SourceProbe {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(videoPath)
            var videoIdx = -1
            var audioIdx = -1
            var audioSampleRate = DEFAULT_SAMPLE_RATE
            var durationUs = 0L
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    durationUs = max(durationUs, format.getLong(MediaFormat.KEY_DURATION))
                }
                if (videoIdx < 0 && mime.startsWith("video/")) {
                    videoIdx = i
                } else if (audioIdx < 0 && mime.startsWith("audio/")) {
                    audioIdx = i
                    if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        audioSampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                }
            }
            SourceProbe(videoIdx, audioIdx, audioSampleRate, durationUs)
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun probeFirstValidWavSampleRate(segments: List<DubbedAudioSegment>): Int? {
        for (seg in segments) {
            val file = File(seg.audioFilePath)
            val info = readWavHeaderInfo(file) ?: continue
            if (info.sampleRate > 0 && info.srcFrames > 0) {
                return info.sampleRate
            }
        }
        return null
    }

    /**
     * Bộ giải mã luồng âm thanh gốc dạng kéo theo nhu cầu (streaming pull), trả trực tiếp PCM mono 16-bit
     * mà không cần ghi ra tệp tạm orig.pcm trên ổ cứng.
     */
    private inner class StreamingAudioDecoder(
        videoPath: String,
        audioTrackIndex: Int,
        private val targetSampleRate: Int,
    ) : Closeable {
        private val extractor = MediaExtractor()
        private var decoder: MediaCodec? = null
        private val bufferInfo = MediaCodec.BufferInfo()
        private var srcSampleRate = targetSampleRate
        private var srcChannels = 1
        private var inputDone = false
        private var outputDone = false
        private var fracAccumulator = 0.0

        private var pendingShorts = ShortArray(32768)
        private var pendingReadPos = 0
        private var pendingWritePos = 0
        private var decodeByteScratch = ByteArray(32768)

        init {
            try {
                extractor.setDataSource(videoPath)
                extractor.selectTrack(audioTrackIndex)
                val inputFormat = extractor.getTrackFormat(audioTrackIndex)
                val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                if (mime == null) {
                    outputDone = true
                } else {
                    if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        srcSampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        srcChannels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    decoder = MediaCodec.createDecoderByType(mime).apply {
                        configure(inputFormat, null, null, 0)
                        start()
                    }
                }
            } catch (t: Throwable) {
                close()
                throw t
            }
        }

        val isExhausted: Boolean
            get() = outputDone && pendingReadPos >= pendingWritePos

        suspend fun readMonoSamples(dst: ShortArray, count: Int): Int {
            var filled = 0
            while (filled < count) {
                val avail = pendingWritePos - pendingReadPos
                if (avail > 0) {
                    val toCopy = min(avail, count - filled)
                    System.arraycopy(pendingShorts, pendingReadPos, dst, filled, toCopy)
                    pendingReadPos += toCopy
                    filled += toCopy
                    if (pendingReadPos >= pendingWritePos) {
                        pendingReadPos = 0
                        pendingWritePos = 0
                    }
                    continue
                }
                if (outputDone) break
                pumpDecoderOnce()
            }
            return filled
        }

        private suspend fun pumpDecoderOnce() {
            val codec = decoder ?: run {
                outputDone = true
                return
            }
            currentCoroutineContext().ensureActive()

            var madeProgress = false
            // Nạp toàn bộ input buffer đang trống (không chờ)
            while (!inputDone) {
                val inIdx = codec.dequeueInputBuffer(0L)
                if (inIdx < 0) break
                madeProgress = true
                val inBuf = codec.getInputBuffer(inIdx)!!
                val sampleSize = extractor.readSampleData(inBuf, 0)
                if (sampleSize < 0) {
                    codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    val pts = extractor.sampleTime
                    codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                    extractor.advance()
                }
            }

            // Rút các gói PCM đã giải mã; chỉ chờ 500µs nếu vòng lặp chưa xử lý được gì
            while (!outputDone) {
                val timeoutUs = if (madeProgress) 0L else 500L
                val outIdx = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        madeProgress = true
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            srcSampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            srcChannels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                    outIdx >= 0 -> {
                        madeProgress = true
                        val size = bufferInfo.size
                        if (size > 0) {
                            val outBuf = codec.getOutputBuffer(outIdx)!!
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + size)
                            appendDecodedBuffer(outBuf, size)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                        if (pendingWritePos - pendingReadPos >= STREAM_CHUNK_SAMPLES) {
                            break
                        }
                    }
                    else -> break
                }
            }
        }

        private fun ensurePendingCapacity(additional: Int) {
            val used = pendingWritePos - pendingReadPos
            if (pendingReadPos > 0 && pendingShorts.size - pendingWritePos < additional) {
                System.arraycopy(pendingShorts, pendingReadPos, pendingShorts, 0, used)
                pendingReadPos = 0
                pendingWritePos = used
            }
            val required = pendingWritePos + additional
            if (required > pendingShorts.size) {
                val nextCap = max(required, pendingShorts.size * 2)
                pendingShorts = pendingShorts.copyOf(nextCap)
            }
        }

        private fun appendDecodedBuffer(outBuf: ByteBuffer, byteLen: Int) {
            if (srcSampleRate == targetSampleRate && srcChannels == 1) {
                val samples = byteLen / 2
                ensurePendingCapacity(samples)
                outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pendingShorts, pendingWritePos, samples)
                pendingWritePos += samples
            } else if (srcSampleRate == targetSampleRate && srcChannels == 2) {
                val frames = byteLen / 4
                ensurePendingCapacity(frames)
                if (decodeByteScratch.size < byteLen) {
                    decodeByteScratch = ByteArray(byteLen)
                }
                outBuf.get(decodeByteScratch, 0, byteLen)
                var dst = pendingWritePos
                for (i in 0 until frames) {
                    val sIdx = i shl 2
                    val left = (decodeByteScratch[sIdx + 1].toInt() shl 8) or (decodeByteScratch[sIdx].toInt() and 0xFF)
                    val right = (decodeByteScratch[sIdx + 3].toInt() shl 8) or (decodeByteScratch[sIdx + 2].toInt() and 0xFF)
                    pendingShorts[dst++] = ((left + right) shr 1).toShort()
                }
                pendingWritePos = dst
            } else {
                if (decodeByteScratch.size < byteLen) {
                    decodeByteScratch = ByteArray(byteLen)
                }
                outBuf.get(decodeByteScratch, 0, byteLen)
                val (monoShorts, nextFrac) = pcmBytesToMonoResampledContinuous(
                    bytes = decodeByteScratch,
                    byteLen = byteLen,
                    srcSampleRate = srcSampleRate,
                    srcChannels = srcChannels,
                    targetSampleRate = targetSampleRate,
                    initialFracOffset = fracAccumulator,
                )
                fracAccumulator = nextFrac
                if (monoShorts.isNotEmpty()) {
                    ensurePendingCapacity(monoShorts.size)
                    System.arraycopy(monoShorts, 0, pendingShorts, pendingWritePos, monoShorts.size)
                    pendingWritePos += monoShorts.size
                }
            }
        }

        override fun close() {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            decoder = null
            runCatching { extractor.release() }
        }
    }

    private suspend fun produceMixedPcmStream(
        videoPath: String,
        audioTrackIndex: Int,
        workingSampleRate: Int,
        minTargetSamples: Long,
        maxSafetySamples: Long,
        scheduled: List<ScheduledSegment>,
        originalVolumeDucked: Float,
        dubbedVolume: Float,
        duckingReleaseMs: Long,
        pcmChannel: Channel<ByteArray>,
    ) {
        val releaseSamples = (duckingReleaseMs * workingSampleRate) / 1000L
        val attackSamples = (80L * workingSampleRate) / 1000L
        val invAttack = if (attackSamples > 0L) (1f - originalVolumeDucked) / attackSamples.toFloat() else 0f
        val invRelease = if (releaseSamples > 0L) (1f - originalVolumeDucked) / releaseSamples.toFloat() else 0f

        val chunkSize = STREAM_CHUNK_SAMPLES
        val origShorts = ShortArray(chunkSize)
        val duckFactors = FloatArray(chunkSize)
        val dubSums = FloatArray(chunkSize)

        // Bộ nhớ đệm trượt: chỉ giữ PCM của các câu WAV nằm trong cửa sổ thời gian hiện tại
        val activeCache = HashMap<Int, ShortArray>()
        var firstPotentialIdx = 0
        val activeIndices = ArrayList<Int>(8)

        val decoder = if (audioTrackIndex >= 0) {
            StreamingAudioDecoder(videoPath, audioTrackIndex, workingSampleRate)
        } else {
            null
        }

        decoder.use { dec ->
            var cursor = 0L
            while (cursor < maxSafetySamples) {
                currentCoroutineContext().ensureActive()

                val decRead = if (dec != null && !dec.isExhausted) {
                    dec.readMonoSamples(origShorts, chunkSize)
                } else {
                    0
                }

                val rawCount: Int = if (decRead > 0) {
                    if (decRead < chunkSize && cursor + decRead < minTargetSamples) {
                        val targetEnd = min(chunkSize.toLong(), minTargetSamples - cursor).toInt()
                        origShorts.fill(0, decRead, targetEnd)
                        targetEnd
                    } else {
                        decRead
                    }
                } else {
                    if (cursor >= minTargetSamples) break
                    val remaining = min(chunkSize.toLong(), minTargetSamples - cursor).toInt()
                    origShorts.fill(0, 0, remaining)
                    remaining
                }
                // Khóa cứng không vượt quá maxSafetySamples (đúng thời lượng video gốc)
                val count = min(rawCount.toLong(), maxSafetySamples - cursor).toInt()
                if (count <= 0) break

                val windowStart = cursor - releaseSamples
                val windowEnd = cursor + count + attackSamples

                // Giải phóng ngay WAV của các câu đã qua khỏi cửa sổ
                while (firstPotentialIdx < scheduled.size && scheduled[firstPotentialIdx].endSample < windowStart) {
                    activeCache.remove(firstPotentialIdx)
                    firstPotentialIdx++
                }

                activeIndices.clear()
                var scanIdx = firstPotentialIdx
                while (scanIdx < scheduled.size && scheduled[scanIdx].startSample <= windowEnd) {
                    if (scheduled[scanIdx].endSample >= windowStart) {
                        activeIndices.add(scanIdx)
                    }
                    scanIdx++
                }

                val outBytes = ByteArray(count shl 1)
                if (activeIndices.isEmpty()) {
                    // Nhánh cực nhanh: không có câu lồng tiếng trong đoạn này
                    if (decRead > 0) {
                        for (i in 0 until count) {
                            val s = origShorts[i].toInt()
                            val bIdx = i shl 1
                            outBytes[bIdx] = (s and 0xFF).toByte()
                            outBytes[bIdx + 1] = ((s shr 8) and 0xFF).toByte()
                        }
                    }
                } else {
                    duckFactors.fill(1.0f, 0, count)
                    dubSums.fill(0f, 0, count)

                    for (k in 0 until activeIndices.size) {
                        val segIdx = activeIndices[k]
                        val sched = scheduled[segIdx]
                        val segSamples = activeCache.getOrPut(segIdx) {
                            val resampled = readWavToMonoResampled(sched.file, workingSampleRate)
                            if (resampled.isEmpty() || sched.maxSlotSamples <= 0) {
                                ShortArray(0)
                            } else if (resampled.size > sched.maxSlotSamples) {
                                // Nén nhịp giữ tông giọng (SOLA) không giới hạn tốc độ để vừa khít khung, không đè câu sau và không lố video
                                timeScaleMonoPcmSola(resampled, sched.maxSlotSamples, workingSampleRate)
                            } else {
                                applyEdgeFade(resampled, workingSampleRate)
                            }
                        }
                        if (segSamples.isEmpty()) continue
                        val actualEnd = sched.startSample + segSamples.size

                        // 1. Vùng attack (giảm dần âm gốc trước khi câu lồng bắt đầu)
                        val attStartGlobal = max(cursor, sched.startSample - attackSamples)
                        val attEndGlobal = min(cursor + count, sched.startSample)
                        if (attStartGlobal < attEndGlobal && attackSamples > 0L) {
                            val iStart = (attStartGlobal - cursor).toInt()
                            val iEnd = (attEndGlobal - cursor).toInt()
                            var distToStart = (sched.startSample - attStartGlobal).toFloat()
                            for (i in iStart until iEnd) {
                                val ramp = originalVolumeDucked + distToStart * invAttack
                                if (ramp < duckFactors[i]) duckFactors[i] = ramp
                                distToStart -= 1f
                            }
                        }

                        // 2. Vùng đang đọc lồng tiếng (chỉ phát đúng 1 giọng ưu tiên tại mọi thời điểm, không chồng giọng)
                        val segStartGlobal = max(cursor, sched.startSample)
                        val segEndGlobal = min(cursor + count, actualEnd)
                        if (segStartGlobal < segEndGlobal) {
                            val iStart = (segStartGlobal - cursor).toInt()
                            val iEnd = (segEndGlobal - cursor).toInt()
                            var segOffset = (segStartGlobal - sched.startSample).toInt()
                            for (i in iStart until iEnd) {
                                dubSums[i] = segSamples[segOffset++].toFloat()
                                if (originalVolumeDucked < duckFactors[i]) duckFactors[i] = originalVolumeDucked
                            }
                        }

                        // 3. Vùng release (tăng dần âm gốc trở lại 100% sau khi ngưng đọc)
                        val relStartGlobal = max(cursor, actualEnd)
                        val relEndGlobal = min(cursor + count, actualEnd + releaseSamples)
                        if (relStartGlobal < relEndGlobal && releaseSamples > 0L) {
                            val iStart = (relStartGlobal - cursor).toInt()
                            val iEnd = (relEndGlobal - cursor).toInt()
                            var distFromEnd = (relStartGlobal - actualEnd).toFloat()
                            for (i in iStart until iEnd) {
                                val ramp = originalVolumeDucked + distFromEnd * invRelease
                                if (ramp < duckFactors[i]) duckFactors[i] = ramp
                                distFromEnd += 1f
                            }
                        }
                    }

                    if (decRead > 0) {
                        for (i in 0 until count) {
                            val mixed = (origShorts[i] * duckFactors[i] + dubSums[i] * dubbedVolume).toInt()
                            val clamped = if (mixed > 32767) 32767 else if (mixed < -32768) -32768 else mixed
                            val bIdx = i shl 1
                            outBytes[bIdx] = (clamped and 0xFF).toByte()
                            outBytes[bIdx + 1] = ((clamped shr 8) and 0xFF).toByte()
                        }
                    } else {
                        for (i in 0 until count) {
                            val mixed = (dubSums[i] * dubbedVolume).toInt()
                            val clamped = if (mixed > 32767) 32767 else if (mixed < -32768) -32768 else mixed
                            val bIdx = i shl 1
                            outBytes[bIdx] = (clamped and 0xFF).toByte()
                            outBytes[bIdx + 1] = ((clamped shr 8) and 0xFF).toByte()
                        }
                    }
                }

                pcmChannel.send(outBytes)
                cursor += count
            }
        }
    }

    /**
     * Consumer: nhận khối PCM đã trộn trực tiếp từ Channel, mã hóa AAC và đan xen với khung hình video vào MediaMuxer.
     */
    private suspend fun consumeEncodeAndInterleaveMp4(
        videoPath: String,
        videoTrackIndex: Int,
        workingSampleRate: Int,
        estimatedTotalSamples: Long,
        pcmChannel: Channel<ByteArray>,
        outputPath: String,
        onProgress: (Float) -> Unit,
    ) {
        val extractor = MediaExtractor()
        var encoder: MediaCodec? = null
        var muxer: AndroidMediaMuxer? = null
        var muxerStarted = false

        try {
            extractor.setDataSource(videoPath)
            extractor.selectTrack(videoTrackIndex)
            val videoFormat = extractor.getTrackFormat(videoTrackIndex)

            val audioFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                workingSampleRate,
                1,
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, TARGET_AAC_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            muxer = AndroidMediaMuxer(outputPath, AndroidMediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                runCatching { muxer.setOrientationHint(videoFormat.getInteger(MediaFormat.KEY_ROTATION)) }
            }
            val muxVideoTrack = muxer.addTrack(videoFormat)
            var muxAudioTrack = -1

            val maxVideoBufSize = if (videoFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                videoFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(512 * 1024)
            } else {
                1024 * 1024
            }
            // Dùng Direct ByteBuffer để JNI truyền gói hình ảnh trực tiếp không cần sao chép qua mảng Java
            val videoBuf = ByteBuffer.allocateDirect(maxVideoBufSize)
            val videoInfo = MediaCodec.BufferInfo()
            val audioMuxInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var videoDone = false

            var currentChunk: ByteArray? = null
            var chunkOffset = 0
            var pcmDone = false
            var eosQueued = false
            var audioDone = false
            var samplesEncoded = 0L
            var lastAudioPtsUs = -1L
            var lastVideoPtsUs = -1L
            var lastProgressSamples = 0L
            val preStartAudioQueue = ArrayDeque<QueuedAacFrame>()

            fun writeVideoUntil(limitPtsUs: Long) {
                while (!videoDone) {
                    val samplePts = extractor.sampleTime
                    if (samplePts < 0L) {
                        videoDone = true
                        break
                    }
                    if (!audioDone && samplePts > limitPtsUs) break
                    videoBuf.clear()
                    val sampleSize = extractor.readSampleData(videoBuf, 0)
                    if (sampleSize < 0) {
                        videoDone = true
                        break
                    }
                    videoInfo.offset = 0
                    videoInfo.size = sampleSize
                    val monotonicVideoPts = if (samplePts <= lastVideoPtsUs) lastVideoPtsUs + 1L else samplePts
                    lastVideoPtsUs = monotonicVideoPts
                    videoInfo.presentationTimeUs = monotonicVideoPts
                    val extractorFlags = extractor.sampleFlags
                    var muxFlags = 0
                    if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        muxFlags = muxFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                    }
                    if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
                        muxFlags = muxFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
                    }
                    videoInfo.flags = muxFlags
                    muxer.writeSampleData(muxVideoTrack, videoBuf, videoInfo)
                    extractor.advance()
                }
            }

            fun writeAudioSample(buf: ByteBuffer, size: Int, ptsUs: Long, rawFlags: Int) {
                val monotonicPts = if (ptsUs <= lastAudioPtsUs) lastAudioPtsUs + 1L else ptsUs
                lastAudioPtsUs = monotonicPts
                // Đan xen các khung hình có PTS <= audio PTS trước khi ghi gói audio
                writeVideoUntil(monotonicPts)
                audioMuxInfo.offset = buf.position()
                audioMuxInfo.size = size
                audioMuxInfo.presentationTimeUs = monotonicPts
                audioMuxInfo.flags = rawFlags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
                muxer.writeSampleData(muxAudioTrack, buf, audioMuxInfo)
            }

            while (!audioDone) {
                currentCoroutineContext().ensureActive()
                var madeProgress = false

                // 1. Nạp tối đa các buffer đầu vào AAC đang trống mà không ngủ chờ
                while (!eosQueued) {
                    if (!pcmDone && currentChunk == null) {
                        val poll = pcmChannel.tryReceive()
                        if (poll.isSuccess) {
                            currentChunk = poll.getOrNull()
                            chunkOffset = 0
                        } else if (poll.isClosed) {
                            poll.exceptionOrNull()?.let { throw it }
                            pcmDone = true
                        } else {
                            // Producer đang xử lý khối kế tiếp -> chuyển qua rút output AAC trước rồi mới đợi
                            break
                        }
                    }

                    val inIdx = encoder.dequeueInputBuffer(0L)
                    if (inIdx < 0) break
                    madeProgress = true

                    if (pcmDone) {
                        encoder.queueInputBuffer(
                            inIdx,
                            0,
                            0,
                            (samplesEncoded * 1_000_000L) / workingSampleRate,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                        )
                        eosQueued = true
                    } else {
                        val chunk = currentChunk!!
                        val inBuf = encoder.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        val remaining = chunk.size - chunkOffset
                        val toCopy = min(inBuf.capacity(), remaining)
                        inBuf.put(chunk, chunkOffset, toCopy)
                        val ptsUs = (samplesEncoded * 1_000_000L) / workingSampleRate
                        encoder.queueInputBuffer(inIdx, 0, toCopy, ptsUs, 0)
                        samplesEncoded += (toCopy shr 1)
                        chunkOffset += toCopy
                        if (chunkOffset >= chunk.size) {
                            currentChunk = null
                            chunkOffset = 0
                        }
                        if (estimatedTotalSamples > 0L && samplesEncoded - lastProgressSamples >= workingSampleRate / 2) {
                            lastProgressSamples = samplesEncoded
                            onProgress((samplesEncoded.toFloat() / estimatedTotalSamples.toFloat()).coerceIn(0.02f, 0.97f))
                        }
                    }
                }

                // 2. Rút toàn bộ gói AAC đã mã hóa; chỉ chờ 500µs khi thực sự đang đợi encoder (không phải đợi producer)
                val waitingOnlyForProducer = !pcmDone && currentChunk == null
                while (!audioDone) {
                    val timeoutUs = if (madeProgress || waitingOnlyForProducer) 0L else 500L
                    val outIdx = encoder.dequeueOutputBuffer(encInfo, timeoutUs)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            madeProgress = true
                            if (!muxerStarted) {
                                muxAudioTrack = muxer.addTrack(encoder.outputFormat)
                                muxer.start()
                                muxerStarted = true
                                while (preStartAudioQueue.isNotEmpty()) {
                                    val queued = preStartAudioQueue.removeFirst()
                                    writeAudioSample(
                                        ByteBuffer.wrap(queued.data),
                                        queued.data.size,
                                        queued.ptsUs,
                                        queued.flags,
                                    )
                                }
                            }
                        }
                        outIdx >= 0 -> {
                            madeProgress = true
                            val isConfig = (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (!isConfig && encInfo.size > 0) {
                                val outBuf = encoder.getOutputBuffer(outIdx)!!
                                outBuf.position(encInfo.offset)
                                outBuf.limit(encInfo.offset + encInfo.size)
                                if (muxerStarted) {
                                    writeAudioSample(outBuf, encInfo.size, encInfo.presentationTimeUs, encInfo.flags)
                                } else {
                                    val copy = ByteArray(encInfo.size)
                                    outBuf.get(copy)
                                    preStartAudioQueue.addLast(
                                        QueuedAacFrame(copy, encInfo.presentationTimeUs, encInfo.flags)
                                    )
                                }
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                audioDone = true
                            }
                        }
                        else -> break
                    }
                }

                // 3. Nếu encoder rảnh và chỉ đang chờ khối PCM kế tiếp từ Producer -> suspend gọn không tốn CPU
                if (!madeProgress && waitingOnlyForProducer && !audioDone) {
                    val received = pcmChannel.receiveCatching()
                    if (received.isSuccess) {
                        currentChunk = received.getOrNull()
                        chunkOffset = 0
                    } else {
                        received.exceptionOrNull()?.let { throw it }
                        pcmDone = true
                    }
                }
            }

            if (!muxerStarted) {
                throw VietDubException.ExtractorFailed("Không thể khởi tạo định dạng âm thanh AAC.")
            }

            // Ghi nốt các khung hình còn lại ở cuối video (nếu video dài hơn audio)
            writeVideoUntil(Long.MAX_VALUE)
            onProgress(1.0f)
        } finally {
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { extractor.release() }
            if (muxerStarted) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
        }
    }

    private data class WavHeaderInfo(
        val channels: Int,
        val sampleRate: Int,
        val bitsPerSample: Int,
        val srcFrames: Int,
    )

    private fun readWavHeaderInfo(file: File): WavHeaderInfo? {
        if (!file.exists() || file.length() <= 44L) return null
        return runCatching {
            val header = ByteArray(min(file.length(), 2048L).toInt())
            FileInputStream(file).use { it.read(header) }
            val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            if (header[0] != 'R'.code.toByte() || header[1] != 'I'.code.toByte() ||
                header[2] != 'F'.code.toByte() || header[3] != 'F'.code.toByte()
            ) {
                return null
            }
            var channels = 1
            var sampleRate = 22050
            var bitsPerSample = 16
            var dataSize = 0
            var pos = 12
            while (pos + 8 <= header.size) {
                val chunkId = String(header, pos, 4, Charsets.US_ASCII)
                val chunkSize = bb.getInt(pos + 4)
                val payloadStart = pos + 8
                if (chunkId == "fmt " && payloadStart + 16 <= header.size) {
                    channels = bb.getShort(payloadStart + 2).toInt().coerceAtLeast(1)
                    sampleRate = bb.getInt(payloadStart + 4).coerceAtLeast(8000)
                    bitsPerSample = bb.getShort(payloadStart + 14).toInt().coerceAtLeast(8)
                } else if (chunkId == "data") {
                    dataSize = chunkSize.coerceAtLeast(0)
                    break
                }
                if (chunkSize < 0) break
                pos = payloadStart + chunkSize + (chunkSize and 1)
            }
            val bytesPerFrame = channels * (bitsPerSample / 8).coerceAtLeast(1)
            if (dataSize <= 0 || bytesPerFrame <= 0) return null
            WavHeaderInfo(
                channels = channels,
                sampleRate = sampleRate,
                bitsPerSample = bitsPerSample,
                srcFrames = dataSize / bytesPerFrame,
            )
        }.getOrNull()
    }

    private fun probeWavSampleCountAtRate(file: File, targetSampleRate: Int): Int {
        val info = readWavHeaderInfo(file) ?: return 0
        return if (info.sampleRate == targetSampleRate) {
            info.srcFrames
        } else {
            max(1, ((info.srcFrames.toDouble() * targetSampleRate.toDouble()) / info.sampleRate.toDouble()).roundToInt())
        }
    }

    private fun readWavToMonoResampled(file: File, targetSampleRate: Int): ShortArray {
        if (!file.exists() || file.length() <= 44L) return ShortArray(0)
        val bytes = file.readBytes()
        if (bytes.size < 44) return ShortArray(0)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        if (bytes[0] != 'R'.code.toByte() || bytes[1] != 'I'.code.toByte() ||
            bytes[2] != 'F'.code.toByte() || bytes[3] != 'F'.code.toByte()
        ) {
            return ShortArray(0)
        }

        var channels = 1
        var sampleRate = 22050
        var bitsPerSample = 16
        var dataOffset = -1
        var dataSize = 0

        var pos = 12
        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = bb.getInt(pos + 4)
            val payloadStart = pos + 8
            if (chunkId == "fmt " && payloadStart + 16 <= bytes.size) {
                channels = bb.getShort(payloadStart + 2).toInt().coerceAtLeast(1)
                sampleRate = bb.getInt(payloadStart + 4).coerceAtLeast(8000)
                bitsPerSample = bb.getShort(payloadStart + 14).toInt().coerceAtLeast(8)
            } else if (chunkId == "data") {
                dataOffset = payloadStart
                dataSize = min(chunkSize.coerceAtLeast(0), bytes.size - payloadStart)
                break
            }
            if (chunkSize < 0) break
            pos = payloadStart + chunkSize + (chunkSize and 1)
        }

        if (dataOffset < 0 || dataSize <= 0) return ShortArray(0)

        val mono: ShortArray = if (bitsPerSample == 16) {
            val safeChannels = channels.coerceAtLeast(1)
            val frameCount = (dataSize / 2) / safeChannels
            if (frameCount <= 0) return ShortArray(0)
            val out = ShortArray(frameCount)
            if (safeChannels == 1) {
                ByteBuffer.wrap(bytes, dataOffset, frameCount * 2)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .asShortBuffer()
                    .get(out, 0, frameCount)
            } else {
                for (i in 0 until frameCount) {
                    var sum = 0
                    val base = dataOffset + i * safeChannels * 2
                    for (c in 0 until safeChannels) {
                        sum += bb.getShort(base + c * 2).toInt()
                    }
                    out[i] = (sum / safeChannels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
            }
            out
        } else {
            val safeChannels = channels.coerceAtLeast(1)
            val frameCount = dataSize / safeChannels
            if (frameCount <= 0) return ShortArray(0)
            ShortArray(frameCount) { i ->
                var sum = 0
                val base = dataOffset + i * safeChannels
                for (c in 0 until safeChannels) {
                    sum += ((bytes[base + c].toInt() and 0xFF) - 128) shl 8
                }
                (sum / safeChannels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }

        if (sampleRate == targetSampleRate || sampleRate <= 0) {
            return mono
        }

        // Lấy mẫu lại tuyến tính bằng số nguyên cố định (fixed-point 16-bit vị trí, 14-bit nội suy):
        // nhanh gấp nhiều lần so với tính số thực Double + roundToInt() trên CPU ARM.
        val outLen = max(1, ((mono.size.toLong() * targetSampleRate.toLong()) / sampleRate.toLong()).toInt())
        val stepFp = (sampleRate.toLong() shl 16) / targetSampleRate.toLong()
        val resampled = ShortArray(outLen)
        val lastIdx = mono.size - 1
        var posFp = 0L
        for (i in 0 until outLen) {
            val idx0 = (posFp ushr 16).toInt().coerceAtMost(lastIdx)
            val idx1 = if (idx0 < lastIdx) idx0 + 1 else lastIdx
            val frac14 = ((posFp ushr 2) and 0x3FFFL).toInt()
            val s0 = mono[idx0].toInt()
            val s1 = mono[idx1].toInt()
            resampled[i] = (s0 + (((s1 - s0) * frac14) shr 14)).toShort()
            posFp += stepFp
        }
        return resampled
    }

    private fun pcmBytesToMonoResampledContinuous(
        bytes: ByteArray,
        byteLen: Int,
        srcSampleRate: Int,
        srcChannels: Int,
        targetSampleRate: Int,
        initialFracOffset: Double,
    ): Pair<ShortArray, Double> {
        val safeChannels = srcChannels.coerceAtLeast(1)
        val frameCount = (byteLen / 2) / safeChannels
        if (frameCount <= 0) return ShortArray(0) to initialFracOffset

        val mono = ShortArray(frameCount)
        val bb = ByteBuffer.wrap(bytes, 0, byteLen).order(ByteOrder.LITTLE_ENDIAN)
        if (safeChannels == 1) {
            bb.asShortBuffer().get(mono, 0, frameCount)
        } else {
            for (i in 0 until frameCount) {
                var sum = 0
                for (c in 0 until safeChannels) {
                    sum += bb.getShort((i * safeChannels + c) * 2).toInt()
                }
                mono[i] = (sum / safeChannels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }

        if (srcSampleRate == targetSampleRate || srcSampleRate <= 0) {
            return mono to 0.0
        }

        val step = srcSampleRate.toDouble() / targetSampleRate.toDouble()
        val exactOut = (frameCount.toDouble() - initialFracOffset) / step
        val outLen = max(0, ceil(exactOut).toInt())
        if (outLen == 0) return ShortArray(0) to (initialFracOffset - frameCount)

        val resampled = ShortArray(outLen)
        val lastIdx = frameCount - 1
        var srcPos = initialFracOffset
        for (i in 0 until outLen) {
            val idx0 = srcPos.toInt().coerceIn(0, lastIdx)
            val idx1 = min(idx0 + 1, lastIdx)
            val frac = (srcPos - idx0).coerceIn(0.0, 1.0)
            val sample = mono[idx0] + (mono[idx1] - mono[idx0]) * frac
            resampled[i] = sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            srcPos += step
        }
        val nextOffset = srcPos - frameCount.toDouble()
        return resampled to nextOffset
    }

    internal data class TimelineInput(
        val cueIndex: Int,
        val startMs: Long,
        val endMs: Long,
        val audioFilePath: String,
        val estimatedSamples: Int,
    )

    internal data class PlannedSlot(
        val cueIndex: Int,
        val audioFilePath: String,
        val startSample: Long,
        val maxSlotSamples: Int,
        val expectedOutputSamples: Int,
    ) {
        val endSample: Long get() = startSample + expectedOutputSamples
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE = 44100
        const val TARGET_AAC_BITRATE = 128_000
        private const val STREAM_CHUNK_SAMPLES = 16_384
        private const val PCM_CHANNEL_CAPACITY = 8
        private const val MIN_VOICE_GAP_MS = 20L
        private const val SIMULTANEOUS_COLLISION_MS = 280L
        private const val MIN_PLAYABLE_SLOT_MS = 160L
        private val SUPPORTED_AAC_SAMPLE_RATES = setOf(22050, 24000, 32000, 44100, 48000)

        /**
         * Lập lịch phát giọng lồng tiếng đảm bảo 3 bất biến tuyệt đối:
         * 1. Khi 2 giọng cắt/chồng sát nhau (< 280ms) -> chọn 1 giọng ưu tiên (câu chính dài hơn), bỏ câu phụ đè lên.
         * 2. Không bao giờ đẩy câu sau trễ dây chuyền — mọi câu bám đúng mốc thời gian gốc của video.
         * 3. Mọi câu có `maxSlotSamples` <= khoảng trống tới câu kế tiếp (trừ 20ms) và <= `videoDurationSamples`
         *    để bộ SOLA nén nhịp vừa khít, không chồng giọng và không bao giờ chạy quá hết video.
         */
        internal fun planNonOverlappingTimeline(
            inputs: List<TimelineInput>,
            workingSampleRate: Int,
            videoDurationSamples: Long,
        ): List<PlannedSlot> {
            if (inputs.isEmpty() || workingSampleRate <= 0) return emptyList()

            val minGapSamples = (MIN_VOICE_GAP_MS * workingSampleRate) / 1000L
            val collisionSamples = (SIMULTANEOUS_COLLISION_MS * workingSampleRate) / 1000L
            val minPlayableSamples = (MIN_PLAYABLE_SLOT_MS * workingSampleRate) / 1000L

            // Sắp theo mốc bắt đầu tăng dần; nếu cùng mốc thì ưu tiên câu dài hơn (lời thoại chính)
            val sorted = inputs
                .filter { it.estimatedSamples > 0 }
                .sortedWith(
                    compareBy<TimelineInput> { it.startMs.coerceAtLeast(0L) }
                        .thenByDescending { (it.endMs - it.startMs).coerceAtLeast(0L) }
                        .thenBy { it.cueIndex }
                )

            // Bước 1: Giải quyết va chạm đồng thời — ưu tiên 1 giọng, không cho 2 giọng cắt chồng lên nhau
            val prioritySelected = ArrayList<Pair<TimelineInput, Long>>(sorted.size)
            for (item in sorted) {
                val desiredStart = (item.startMs.coerceAtLeast(0L) * workingSampleRate) / 1000L
                if (videoDurationSamples > 0L && desiredStart + minPlayableSamples > videoDurationSamples) {
                    // Câu bắt đầu sát hoặc quá cuối video -> bỏ qua để âm thanh không chạy lố video
                    continue
                }

                val prevPair = prioritySelected.lastOrNull()
                if (prevPair != null) {
                    val (prevItem, prevStart) = prevPair
                    if (desiredStart - prevStart < collisionSamples) {
                        // Hai giọng nói bắt đầu cắt trực diện vào nhau -> chọn duy nhất 1 giọng ưu tiên
                        val prevCueDur = (prevItem.endMs - prevItem.startMs).coerceAtLeast(0L)
                        val curCueDur = (item.endMs - item.startMs).coerceAtLeast(0L)
                        if (curCueDur > prevCueDur + 400L && desiredStart - prevStart < collisionSamples / 2) {
                            prioritySelected[prioritySelected.lastIndex] = item to desiredStart
                        }
                        continue
                    }
                }
                prioritySelected.add(item to desiredStart)
            }

            // Bước 2: Gán giới hạn cửa sổ nghiêm ngặt cho từng câu đã chọn
            val result = ArrayList<PlannedSlot>(prioritySelected.size)
            for (i in prioritySelected.indices) {
                val (item, startSample) = prioritySelected[i]
                val nextStart = prioritySelected.getOrNull(i + 1)?.second
                val limitByNext = if (nextStart != null) nextStart - minGapSamples else Long.MAX_VALUE
                val limitByVideo = if (videoDurationSamples > 0L) videoDurationSamples else Long.MAX_VALUE
                val hardEnd = min(limitByNext, limitByVideo)
                val maxSlot = (hardEnd - startSample).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                if (maxSlot < minPlayableSamples) continue

                val expectedOut = min(item.estimatedSamples, maxSlot)
                result.add(
                    PlannedSlot(
                        cueIndex = item.cueIndex,
                        audioFilePath = item.audioFilePath,
                        startSample = startSample,
                        maxSlotSamples = maxSlot,
                        expectedOutputSamples = expectedOut,
                    )
                )
            }
            return result
        }

        /**
         * Nén thời lượng PCM mono 16-bit bằng thuật toán SOLA (Synchronized Overlap-Add) không giới hạn tốc độ tối đa:
         * - Rút ngắn độ dài từ `input.size` về đúng `targetSamples` trong < 1ms.
         * - Giữ nguyên tông giọng tự nhiên (không bị méo giọng sóc chuột như tăng tần số đơn thuần).
         * - Tự vuốt mượt đầu/cuối 6–8ms tránh tiếng tách (click/pop).
         */
        internal fun timeScaleMonoPcmSola(
            input: ShortArray,
            targetSamples: Int,
            sampleRate: Int,
        ): ShortArray {
            if (targetSamples <= 0 || input.isEmpty()) return ShortArray(0)
            if (input.size <= targetSamples) return applyEdgeFade(input.copyOf(), sampleRate)

            val win = (sampleRate * 22 / 1000).coerceIn(256, 1024)
            val ov = (win / 3).coerceAtLeast(64)
            val hopOut = (win - ov).coerceAtLeast(64)

            if (input.size <= win || targetSamples <= win) {
                val out = ShortArray(targetSamples)
                val lastIn = input.size - 1
                val ratio = input.size.toDouble() / targetSamples.toDouble()
                for (i in 0 until targetSamples) {
                    val pos = i * ratio
                    val idx0 = pos.toInt().coerceIn(0, lastIn)
                    val idx1 = min(idx0 + 1, lastIn)
                    val frac = pos - idx0
                    val v = input[idx0] + (input[idx1] - input[idx0]) * frac
                    out[i] = v.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
                return applyEdgeFade(out, sampleRate)
            }

            val out = ShortArray(targetSamples)
            val initCopy = min(win, min(input.size, targetSamples))
            System.arraycopy(input, 0, out, 0, initCopy)

            val speed = input.size.toDouble() / targetSamples.toDouble()
            val searchRadius = (ov / 3).coerceIn(16, 96)
            var outPos = hopOut

            while (outPos < targetSamples) {
                val idealIn = (outPos.toDouble() * speed).roundToInt().coerceIn(0, input.size - 1)
                val availOv = min(ov, min(targetSamples - outPos, input.size - idealIn))

                // Tìm độ lệch nhỏ quanh idealIn để khớp pha sóng âm ở vùng chuyển tiếp -> giọng mượt, không rè
                var bestIn = idealIn
                if (availOv >= 32) {
                    val minCandidate = max(0, idealIn - searchRadius)
                    val maxCandidate = min(input.size - availOv, idealIn + searchRadius)
                    var bestScore = Long.MIN_VALUE
                    val cmpStep = max(1, availOv / 24)
                    var cand = minCandidate
                    while (cand <= maxCandidate) {
                        var score = 0L
                        var j = 0
                        while (j < availOv) {
                            score += out[outPos + j].toLong() * input[cand + j].toLong()
                            j += cmpStep
                        }
                        if (score > bestScore) {
                            bestScore = score
                            bestIn = cand
                        }
                        cand += 2
                    }
                }

                // Trộn mờ (crossfade) vùng chồng lấp ov
                val crossLen = min(ov, min(targetSamples - outPos, input.size - bestIn))
                if (crossLen > 0) {
                    val invCross = 1f / crossLen.toFloat()
                    for (j in 0 until crossLen) {
                        val alpha = j * invCross
                        val blended = out[outPos + j] * (1f - alpha) + input[bestIn + j] * alpha
                        out[outPos + j] = blended.roundToInt()
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                            .toShort()
                    }
                }

                // Chép phần thân không chồng lấp của cửa sổ hiện tại
                val bodyStart = crossLen
                val bodyMaxOut = targetSamples - (outPos + bodyStart)
                val bodyMaxIn = input.size - (bestIn + bodyStart)
                val bodyLen = min(win - bodyStart, min(bodyMaxOut, bodyMaxIn))
                if (bodyLen > 0) {
                    System.arraycopy(input, bestIn + bodyStart, out, outPos + bodyStart, bodyLen)
                }

                outPos += hopOut
            }

            return applyEdgeFade(out, sampleRate)
        }

        internal fun applyEdgeFade(samples: ShortArray, sampleRate: Int): ShortArray {
            if (samples.size < 16 || sampleRate <= 0) return samples
            val fadeInLen = min(samples.size / 4, (sampleRate * 6) / 1000)
            val fadeOutLen = min(samples.size / 4, (sampleRate * 8) / 1000)
            for (i in 0 until fadeInLen) {
                val gain = i.toFloat() / fadeInLen.toFloat()
                samples[i] = (samples[i] * gain).roundToInt().toShort()
            }
            val startOut = samples.size - fadeOutLen
            for (i in 0 until fadeOutLen) {
                val gain = (fadeOutLen - i).toFloat() / fadeOutLen.toFloat()
                samples[startOut + i] = (samples[startOut + i] * gain).roundToInt().toShort()
            }
            return samples
        }
    }
}
