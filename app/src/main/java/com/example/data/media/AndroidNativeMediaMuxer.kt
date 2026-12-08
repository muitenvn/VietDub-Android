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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Ghép video lồng tiếng MP4 trực tiếp trên máy bằng Android MediaExtractor + MediaCodec + MediaMuxer:
 * - Tự giữ nguyên sample rate gốc của video (44100/48000Hz) -> không bị lệch nhịp tích lũy và giải mã nhanh hơn 3-5x.
 * - Nạp WAV lồng tiếng theo cửa sổ trượt (lazy window) -> không tốn RAM / không OOM với video dài.
 * - Mã hóa AAC và đan xen (interleave) trực tiếp khung hình + âm thanh theo PTS -> bỏ bước ghi tệp tạm AAC và phát mượt trên mọi trình phát.
 */
class AndroidNativeMediaMuxer : MediaMuxer {

    override val id: String = "android_native_media_muxer"
    override val displayName: String = "Ghép lồng tiếng MP4 trực tiếp trên máy (MediaCodec)"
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

        val tempDir = File(outFile.parentFile, "mux_tmp_${System.currentTimeMillis()}").apply { mkdirs() }
        val origPcmFile = File(tempDir, "orig.pcm")
        val mixedPcmFile = File(tempDir, "mixed.pcm")

        try {
            onProgress(0.02f)
            val probe = probeSourceVideo(videoPath)
            if (probe.videoTrackIndex < 0) {
                throw VietDubException.ExtractorFailed("Tệp nguồn không chứa luồng hình ảnh hợp lệ.")
            }

            // Dùng đúng sample rate của audio gốc (44100/48000Hz) để không cần resample cả video -> hết lệch nhịp & nhanh gấp nhiều lần
            val workingSampleRate = if (probe.audioSampleRate in SUPPORTED_AAC_SAMPLE_RATES) {
                probe.audioSampleRate
            } else {
                DEFAULT_SAMPLE_RATE
            }

            val safeOrigVolume = originalAudioVolume.coerceIn(0f, 1f)
            val origSampleCount: Long = if (probe.audioTrackIndex >= 0 && safeOrigVolume > 0.001f) {
                decodeAudioTrackToMonoPcm(
                    videoPath = videoPath,
                    audioTrackIndex = probe.audioTrackIndex,
                    durationUs = probe.durationUs,
                    targetSampleRate = workingSampleRate,
                    outPcmFile = origPcmFile,
                    onProgress = { p -> onProgress(0.02f + p * 0.28f) },
                )
            } else {
                onProgress(0.30f)
                0L
            }

            currentCoroutineContext().ensureActive()

            val videoDurationSamples = if (probe.durationUs > 0L) {
                (probe.durationUs * workingSampleRate) / 1_000_000L
            } else {
                0L
            }
            val maxSegmentEndMs = segments.maxOfOrNull { it.endMs } ?: 0L
            val segmentSamples = (maxSegmentEndMs * workingSampleRate) / 1000L + (workingSampleRate / 2)
            val totalSamples = max(max(origSampleCount, videoDurationSamples), segmentSamples)
                .coerceAtLeast(workingSampleRate.toLong())

            val effectiveSamples = mixAudioTimelineStreaming(
                origPcmFile = if (origPcmFile.exists()) origPcmFile else null,
                totalSamples = totalSamples,
                workingSampleRate = workingSampleRate,
                segments = segments,
                originalVolumeDucked = safeOrigVolume,
                dubbedVolume = dubbedAudioVolume.coerceIn(0f, 2f),
                duckingReleaseMs = duckingReleaseMs.coerceAtLeast(100L),
                mixedPcmFile = mixedPcmFile,
                onProgress = { p -> onProgress(0.30f + p * 0.30f) },
            )

            // Xóa ngay orig.pcm khi đã trộn xong để giải phóng bộ nhớ trống cho thiết bị
            runCatching { origPcmFile.delete() }
            currentCoroutineContext().ensureActive()

            encodeAndInterleaveMp4(
                videoPath = videoPath,
                videoTrackIndex = probe.videoTrackIndex,
                mixedPcmFile = mixedPcmFile,
                workingSampleRate = workingSampleRate,
                totalSamples = effectiveSamples,
                outputPath = outFile.absolutePath,
                onProgress = { p -> onProgress(0.60f + p * 0.40f) },
            )

            if (!outFile.exists() || outFile.length() == 0L) {
                throw VietDubException.ExtractorFailed("Xuất video MP4 thất bại (tệp đầu ra trống).")
            }

            onProgress(1.0f)
            outFile.absolutePath
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private data class SourceProbe(
        val videoTrackIndex: Int,
        val audioTrackIndex: Int,
        val audioSampleRate: Int,
        val durationUs: Long,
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

    private suspend fun decodeAudioTrackToMonoPcm(
        videoPath: String,
        audioTrackIndex: Int,
        durationUs: Long,
        targetSampleRate: Int,
        outPcmFile: File,
        onProgress: (Float) -> Unit,
    ): Long {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var writtenSamples = 0L

        try {
            extractor.setDataSource(videoPath)
            extractor.selectTrack(audioTrackIndex)
            val inputFormat = extractor.getTrackFormat(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return 0L

            var srcSampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                targetSampleRate
            }
            var srcChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }

            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var reusableChunk = ByteArray(32768)
            var reusableWriteBuf = ByteArray(32768)
            var fracAccumulator = 0.0
            var lastProgressReportUs = 0L

            BufferedOutputStream(FileOutputStream(outPcmFile), IO_BUFFER_BYTES).use { bos ->
                while (!outputDone) {
                    currentCoroutineContext().ensureActive()

                    while (!inputDone) {
                        val inIdx = decoder.dequeueInputBuffer(0L)
                        if (inIdx < 0) break
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val pts = extractor.sampleTime
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                            if (durationUs > 0L && pts - lastProgressReportUs >= 500_000L) {
                                lastProgressReportUs = pts
                                onProgress((pts.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                    }

                    var firstWait = true
                    while (!outputDone) {
                        val outIdx = decoder.dequeueOutputBuffer(bufferInfo, if (firstWait) 1_000L else 0L)
                        firstWait = false
                        when {
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                val newFmt = decoder.outputFormat
                                if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                    srcSampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                }
                                if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                    srcChannels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                }
                            }
                            outIdx >= 0 -> {
                                if (bufferInfo.size > 0) {
                                    val outBuf = decoder.getOutputBuffer(outIdx)!!
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                    if (reusableChunk.size < bufferInfo.size) {
                                        reusableChunk = ByteArray(bufferInfo.size)
                                    }
                                    outBuf.get(reusableChunk, 0, bufferInfo.size)

                                    if (srcSampleRate == targetSampleRate && srcChannels == 1) {
                                        // Đường cực nhanh: không copy, không resample, ghi thẳng PCM mono!
                                        bos.write(reusableChunk, 0, bufferInfo.size)
                                        writtenSamples += (bufferInfo.size / 2)
                                    } else if (srcSampleRate == targetSampleRate && srcChannels == 2) {
                                        // Đường nhanh stereo -> mono (không resample)
                                        val frames = bufferInfo.size / 4
                                        val neededBytes = frames * 2
                                        if (reusableWriteBuf.size < neededBytes) {
                                            reusableWriteBuf = ByteArray(neededBytes)
                                        }
                                        downmixStereoToMonoBytes(reusableChunk, frames, reusableWriteBuf)
                                        bos.write(reusableWriteBuf, 0, neededBytes)
                                        writtenSamples += frames
                                    } else {
                                        val (monoShorts, nextFrac) = pcmBytesToMonoResampledContinuous(
                                            bytes = reusableChunk,
                                            byteLen = bufferInfo.size,
                                            srcSampleRate = srcSampleRate,
                                            srcChannels = srcChannels,
                                            targetSampleRate = targetSampleRate,
                                            initialFracOffset = fracAccumulator,
                                        )
                                        fracAccumulator = nextFrac
                                        val neededBytes = monoShorts.size * 2
                                        if (reusableWriteBuf.size < neededBytes) {
                                            reusableWriteBuf = ByteArray(neededBytes)
                                        }
                                        writeShortsLittleEndian(bos, monoShorts, reusableWriteBuf)
                                        writtenSamples += monoShorts.size
                                    }
                                }
                                decoder.releaseOutputBuffer(outIdx, false)
                                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                    outputDone = true
                                }
                            }
                            else -> break
                        }
                    }
                }
            }
            return writtenSamples
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private data class ScheduledSegment(
        val file: File,
        val startSample: Long,
        val sampleCount: Int,
    ) {
        val endSample: Long get() = startSample + sampleCount
    }

    private suspend fun mixAudioTimelineStreaming(
        origPcmFile: File?,
        totalSamples: Long,
        workingSampleRate: Int,
        segments: List<DubbedAudioSegment>,
        originalVolumeDucked: Float,
        dubbedVolume: Float,
        duckingReleaseMs: Long,
        mixedPcmFile: File,
        onProgress: (Float) -> Unit,
    ): Long {
        // Chỉ đọc header WAV (~44 byte) để xếp lịch timeline -> gần như 0 RAM kể cả video dài 2 giờ
        val scheduled = ArrayList<ScheduledSegment>(segments.size)
        var previousEndSample = 0L
        val sortedSegments = segments.sortedBy { it.startMs }

        for (seg in sortedSegments) {
            currentCoroutineContext().ensureActive()
            val file = File(seg.audioFilePath)
            val estSamples = probeWavSampleCountAtRate(file, workingSampleRate)
            if (estSamples > 0) {
                val desiredStart = (seg.startMs.coerceAtLeast(0L) * workingSampleRate) / 1000L
                val actualStart = max(desiredStart, previousEndSample)
                scheduled.add(ScheduledSegment(file, actualStart, estSamples))
                previousEndSample = actualStart + estSamples
            }
        }

        val effectiveTotalSamples = max(totalSamples, previousEndSample + workingSampleRate / 4)
        val releaseSamples = (duckingReleaseMs * workingSampleRate) / 1000L
        val attackSamples = (80L * workingSampleRate) / 1000L

        val chunkSize = workingSampleRate * 2 // 2 giây mỗi khối I/O
        val origBuf = ByteArray(chunkSize * 2)
        val outBuf = ByteArray(chunkSize * 2)
        val duckFactors = FloatArray(chunkSize)
        val dubSums = FloatArray(chunkSize)

        // Bộ nhớ đệm trượt: chỉ giữ PCM của những đoạn nằm trong cửa sổ hiện tại
        val activeCache = HashMap<Int, ShortArray>()
        var firstPotentialIdx = 0

        val origStream = origPcmFile?.let { BufferedInputStream(FileInputStream(it), IO_BUFFER_BYTES) }
        val mixedStream = BufferedOutputStream(FileOutputStream(mixedPcmFile), IO_BUFFER_BYTES)

        origStream.use { ois ->
            mixedStream.use { mos ->
                var cursor = 0L
                while (cursor < effectiveTotalSamples) {
                    currentCoroutineContext().ensureActive()
                    val count = min(chunkSize.toLong(), effectiveTotalSamples - cursor).toInt()
                    val bytesNeeded = count * 2

                    var readTotal = 0
                    if (ois != null) {
                        while (readTotal < bytesNeeded) {
                            val r = ois.read(origBuf, readTotal, bytesNeeded - readTotal)
                            if (r <= 0) break
                            readTotal += r
                        }
                    }
                    if (readTotal < bytesNeeded) {
                        origBuf.fill(0, readTotal, bytesNeeded)
                    }

                    val windowStart = cursor - releaseSamples
                    val windowEnd = cursor + count + attackSamples

                    // Giải phóng các đoạn đã đi qua cửa sổ
                    while (firstPotentialIdx < scheduled.size && scheduled[firstPotentialIdx].endSample < windowStart) {
                        activeCache.remove(firstPotentialIdx)
                        firstPotentialIdx++
                    }

                    val activeIndices = mutableListOf<Int>()
                    var scanIdx = firstPotentialIdx
                    while (scanIdx < scheduled.size && scheduled[scanIdx].startSample <= windowEnd) {
                        if (scheduled[scanIdx].endSample >= windowStart) {
                            activeIndices.add(scanIdx)
                        }
                        scanIdx++
                    }

                    if (activeIndices.isEmpty()) {
                        mos.write(origBuf, 0, bytesNeeded)
                    } else {
                        duckFactors.fill(1.0f, 0, count)
                        dubSums.fill(0f, 0, count)

                        for (segIdx in activeIndices) {
                            val sched = scheduled[segIdx]
                            val segSamples = activeCache.getOrPut(segIdx) {
                                readWavToMonoResampled(sched.file, workingSampleRate)
                            }
                            if (segSamples.isEmpty()) continue
                            val actualEnd = sched.startSample + segSamples.size

                            // 1. Vùng attack (giảm dần âm gốc trước khi câu lồng bắt đầu)
                            val attStartGlobal = max(cursor, sched.startSample - attackSamples)
                            val attEndGlobal = min(cursor + count, sched.startSample)
                            if (attStartGlobal < attEndGlobal) {
                                val iStart = (attStartGlobal - cursor).toInt()
                                val iEnd = (attEndGlobal - cursor).toInt()
                                val invAttack = (1f - originalVolumeDucked) / attackSamples.toFloat()
                                for (i in iStart until iEnd) {
                                    val ramp = originalVolumeDucked + (sched.startSample - (cursor + i)).toFloat() * invAttack
                                    if (ramp < duckFactors[i]) duckFactors[i] = ramp
                                }
                            }

                            // 2. Vùng đang đọc lồng tiếng
                            val segStartGlobal = max(cursor, sched.startSample)
                            val segEndGlobal = min(cursor + count, actualEnd)
                            if (segStartGlobal < segEndGlobal) {
                                val iStart = (segStartGlobal - cursor).toInt()
                                val iEnd = (segEndGlobal - cursor).toInt()
                                var segOffset = (segStartGlobal - sched.startSample).toInt()
                                for (i in iStart until iEnd) {
                                    dubSums[i] += segSamples[segOffset++].toFloat()
                                    if (originalVolumeDucked < duckFactors[i]) duckFactors[i] = originalVolumeDucked
                                }
                            }

                            // 3. Vùng release (tăng dần âm gốc trở lại 100% sau khi ngưng đọc)
                            val relStartGlobal = max(cursor, actualEnd)
                            val relEndGlobal = min(cursor + count, actualEnd + releaseSamples)
                            if (relStartGlobal < relEndGlobal) {
                                val iStart = (relStartGlobal - cursor).toInt()
                                val iEnd = (relEndGlobal - cursor).toInt()
                                val invRelease = (1f - originalVolumeDucked) / releaseSamples.toFloat()
                                for (i in iStart until iEnd) {
                                    val ramp = originalVolumeDucked + ((cursor + i) - actualEnd).toFloat() * invRelease
                                    if (ramp < duckFactors[i]) duckFactors[i] = ramp
                                }
                            }
                        }

                        for (i in 0 until count) {
                            val bIdx = i shl 1
                            val lo = origBuf[bIdx].toInt() and 0xFF
                            val hi = origBuf[bIdx + 1].toInt()
                            val origSample = (hi shl 8) or lo
                            val mixedFloat = origSample * duckFactors[i] + dubSums[i] * dubbedVolume
                            val clamped = mixedFloat.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                            outBuf[bIdx] = (clamped and 0xFF).toByte()
                            outBuf[bIdx + 1] = ((clamped shr 8) and 0xFF).toByte()
                        }
                        mos.write(outBuf, 0, bytesNeeded)
                    }

                    cursor += count
                    onProgress((cursor.toFloat() / effectiveTotalSamples.toFloat()).coerceIn(0f, 1f))
                }
            }
        }
        return effectiveTotalSamples
    }

    private data class QueuedAacFrame(
        val data: ByteArray,
        val ptsUs: Long,
        val flags: Int,
    )

    /**
     * Mã hóa PCM -> AAC và đan xen (interleave) trực tiếp với các gói hình ảnh vào MediaMuxer trong 1 lượt duy nhất.
     */
    private suspend fun encodeAndInterleaveMp4(
        videoPath: String,
        videoTrackIndex: Int,
        mixedPcmFile: File,
        workingSampleRate: Int,
        totalSamples: Long,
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
            val videoBuf = ByteBuffer.allocate(maxVideoBufSize)
            val videoInfo = MediaCodec.BufferInfo()
            var videoDone = false

            val pcmReadBuf = ByteArray(16384)
            val encInfo = MediaCodec.BufferInfo()
            var pcmDone = false
            var audioDone = false
            var samplesEncoded = 0L
            var lastAudioPtsUs = -1L
            var lastVideoPtsUs = -1L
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
                val info = MediaCodec.BufferInfo().apply {
                    offset = 0
                    this.size = size
                    presentationTimeUs = monotonicPts
                    flags = rawFlags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
                }
                muxer.writeSampleData(muxAudioTrack, buf, info)
            }

            var lastProgressSamples = 0L
            BufferedInputStream(FileInputStream(mixedPcmFile), IO_BUFFER_BYTES).use { pis ->
                while (!audioDone) {
                    currentCoroutineContext().ensureActive()

                    while (!pcmDone) {
                        val inIdx = encoder.dequeueInputBuffer(0L)
                        if (inIdx < 0) break
                        val inBuf = encoder.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        val maxBytes = min(inBuf.capacity(), pcmReadBuf.size)
                        val read = pis.read(pcmReadBuf, 0, maxBytes)
                        if (read <= 0) {
                            encoder.queueInputBuffer(
                                inIdx,
                                0,
                                0,
                                (samplesEncoded * 1_000_000L) / workingSampleRate,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            pcmDone = true
                        } else {
                            inBuf.put(pcmReadBuf, 0, read)
                            val ptsUs = (samplesEncoded * 1_000_000L) / workingSampleRate
                            encoder.queueInputBuffer(inIdx, 0, read, ptsUs, 0)
                            samplesEncoded += (read / 2)
                            if (totalSamples > 0L && samplesEncoded - lastProgressSamples >= workingSampleRate / 2) {
                                lastProgressSamples = samplesEncoded
                                onProgress((samplesEncoded.toFloat() / totalSamples.toFloat()).coerceIn(0f, 0.95f))
                            }
                        }
                    }

                    var firstWait = true
                    while (!audioDone) {
                        val outIdx = encoder.dequeueOutputBuffer(encInfo, if (firstWait) 1_000L else 0L)
                        firstWait = false
                        when {
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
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

    private fun probeWavSampleCountAtRate(file: File, targetSampleRate: Int): Int {
        if (!file.exists() || file.length() <= 44L) return 0
        return runCatching {
            val header = ByteArray(min(file.length(), 2048L).toInt())
            FileInputStream(file).use { it.read(header) }
            val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            if (header[0] != 'R'.code.toByte() || header[1] != 'I'.code.toByte() ||
                header[2] != 'F'.code.toByte() || header[3] != 'F'.code.toByte()
            ) {
                return 0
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
            if (dataSize <= 0 || bytesPerFrame <= 0) return 0
            val srcFrames = dataSize / bytesPerFrame
            if (sampleRate == targetSampleRate) {
                srcFrames
            } else {
                max(1, ((srcFrames.toDouble() * targetSampleRate.toDouble()) / sampleRate.toDouble()).roundToInt())
            }
        }.getOrDefault(0)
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

        val ratio = sampleRate.toDouble() / targetSampleRate.toDouble()
        val outLen = max(1, (mono.size / ratio).roundToInt())
        val resampled = ShortArray(outLen)
        val lastIdx = mono.size - 1
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, lastIdx)
            val idx1 = min(idx0 + 1, lastIdx)
            val frac = srcPos - idx0
            val sample = mono[idx0] * (1.0 - frac) + mono[idx1] * frac
            resampled[i] = sample.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return resampled
    }

    private fun downmixStereoToMonoBytes(stereo: ByteArray, frames: Int, outMonoBytes: ByteArray) {
        for (i in 0 until frames) {
            val sIdx = i shl 2
            val left = (stereo[sIdx + 1].toInt() shl 8) or (stereo[sIdx].toInt() and 0xFF)
            val right = (stereo[sIdx + 3].toInt() shl 8) or (stereo[sIdx + 2].toInt() and 0xFF)
            val mono = (left + right) shr 1
            val oIdx = i shl 1
            outMonoBytes[oIdx] = (mono and 0xFF).toByte()
            outMonoBytes[oIdx + 1] = ((mono shr 8) and 0xFF).toByte()
        }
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
        val outLen = max(0, kotlin.math.ceil(exactOut).toInt())
        if (outLen == 0) return ShortArray(0) to (initialFracOffset - frameCount)

        val resampled = ShortArray(outLen)
        val lastIdx = frameCount - 1
        var srcPos = initialFracOffset
        for (i in 0 until outLen) {
            val idx0 = srcPos.toInt().coerceIn(0, lastIdx)
            val idx1 = min(idx0 + 1, lastIdx)
            val frac = (srcPos - idx0).coerceIn(0.0, 1.0)
            val sample = mono[idx0] * (1.0 - frac) + mono[idx1] * frac
            resampled[i] = sample.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            srcPos += step
        }
        val nextOffset = srcPos - frameCount.toDouble()
        return resampled to nextOffset
    }

    private fun writeShortsLittleEndian(out: BufferedOutputStream, shorts: ShortArray, buf: ByteArray) {
        val needed = shorts.size * 2
        for (i in shorts.indices) {
            val v = shorts[i].toInt()
            val bIdx = i shl 1
            buf[bIdx] = (v and 0xFF).toByte()
            buf[bIdx + 1] = ((v shr 8) and 0xFF).toByte()
        }
        out.write(buf, 0, needed)
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE = 44100
        const val TARGET_AAC_BITRATE = 128_000
        private const val IO_BUFFER_BYTES = 262_144
        private val SUPPORTED_AAC_SAMPLE_RATES = setOf(22050, 24000, 32000, 44100, 48000)
    }
}
