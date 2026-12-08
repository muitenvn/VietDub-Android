package com.example.data.tts

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.example.domain.model.VietDubException
import com.example.domain.model.VoiceOption
import com.example.domain.model.VoiceProviderType
import com.example.domain.provider.TtsProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference

/**
 * Giọng đọc tiếng Việt trực tuyến miễn phí qua Google Dịch TTS (không cần API key),
 * tự giải mã MP3 -> WAV PCM 16-bit mono bằng MediaCodec của Android để ghép MP4 mượt mà.
 * Dùng cùng AndroidSystemTtsProvider thông qua CompositeTtsProvider.
 */
class GoogleTranslateTtsProvider(
    private val appContext: Context,
    private val httpClient: OkHttpClient,
) : TtsProvider {

    override val id: String = "google_translate_free_tts"
    override val displayName: String = "Google Dịch TTS (Miễn phí trực tuyến)"
    override val requiresApiKey: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val previewScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var previewJob: Job? = null
    private val activePreviewCall = AtomicReference<Call?>(null)
    private var mediaPlayer: MediaPlayer? = null
    private var previewCallback: ((Boolean) -> Unit)? = null

    override suspend fun listVoices(): List<VoiceOption> {
        return listOf(
            VoiceOption(
                id = VOICE_VI_FEMALE_ONLINE,
                name = "Google Dịch · Nữ trực tuyến",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.GOOGLE_TRANSLATE_FREE_ONLINE,
                isAvailableNow = true,
                badge = "Miễn phí · Online (nhanh)",
                pitch = 1.0f,
            ),
        )
    }

    override fun previewVoice(
        voice: VoiceOption,
        sampleText: String,
        onSpeakingStateChanged: (Boolean) -> Unit,
    ) {
        stopPreview()
        previewCallback = onSpeakingStateChanged
        val cleanText = TtsTextSanitizer.sanitizeForSpeech(sampleText).ifBlank { sampleText.trim() }
        if (cleanText.isBlank()) {
            onSpeakingStateChanged(false)
            return
        }

        mainHandler.post { onSpeakingStateChanged(true) }
        previewJob = previewScope.launch {
            val previewFile = File(appContext.cacheDir, "gtts_preview.mp3")
            try {
                val mp3Bytes = fetchMp3Chunk(cleanText.take(MAX_CHUNK_CHARS), isPreview = true)
                previewFile.writeBytes(mp3Bytes)
                mainHandler.post {
                    runCatching {
                        mediaPlayer?.release()
                        mediaPlayer = MediaPlayer().apply {
                            setDataSource(previewFile.absolutePath)
                            setOnCompletionListener {
                                previewCallback?.invoke(false)
                                runCatching { release() }
                                mediaPlayer = null
                            }
                            setOnErrorListener { _, _, _ ->
                                previewCallback?.invoke(false)
                                runCatching { release() }
                                mediaPlayer = null
                                true
                            }
                            prepare()
                            start()
                        }
                    }.onFailure {
                        previewCallback?.invoke(false)
                    }
                }
            } catch (_: Exception) {
                mainHandler.post { previewCallback?.invoke(false) }
            }
        }
    }

    override fun stopPreview() {
        previewJob?.cancel()
        previewJob = null
        activePreviewCall.getAndSet(null)?.cancel()
        mainHandler.post {
            runCatching {
                mediaPlayer?.stop()
                mediaPlayer?.release()
            }
            mediaPlayer = null
            previewCallback?.invoke(false)
        }
    }

    override suspend fun synthesizeToFile(
        text: String,
        voice: VoiceOption,
        speechRate: Float,
        outputFilePath: String,
    ): String = withContext(Dispatchers.IO) {
        val cleanText = TtsTextSanitizer.sanitizeForSpeech(text)
        if (cleanText.isEmpty()) return@withContext ""

        val chunks = splitIntoChunks(cleanText, MAX_CHUNK_CHARS)
        val outFile = File(outputFilePath)
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()

        val pcmOut = ByteArrayOutputStream(32768)
        var detectedSampleRate = 24000
        var detectedChannels = 1

        val tempMp3 = File(outFile.parentFile, "tmp_${outFile.nameWithoutExtension}.mp3")
        try {
            for (chunk in chunks) {
                currentCoroutineContext().ensureActive()
                val mp3Bytes = fetchMp3Chunk(chunk, isPreview = false)
                tempMp3.writeBytes(mp3Bytes)
                val decoded = decodeMp3FileToMonoPcm(tempMp3)
                if (decoded.pcmBytes.isNotEmpty()) {
                    detectedSampleRate = decoded.sampleRate
                    detectedChannels = 1
                    pcmOut.write(decoded.pcmBytes)
                }
            }
        } finally {
            runCatching { tempMp3.delete() }
        }

        val allPcm = pcmOut.toByteArray()
        if (allPcm.isEmpty()) return@withContext ""

        writeWavFile(outFile, allPcm, detectedSampleRate, detectedChannels)
        outFile.absolutePath
    }

    private fun fetchMp3Chunk(text: String, isPreview: Boolean): ByteArray {
        val url = "https://translate.google.com/translate_tts".toHttpUrl().newBuilder()
            .addQueryParameter("ie", "UTF-8")
            .addQueryParameter("tl", "vi")
            .addQueryParameter("client", "tw-ob")
            .addQueryParameter("ttsspeed", "1")
            .addQueryParameter("q", text)
            .build()

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_USER_AGENT)
            .header("Referer", "https://translate.google.com/")
            .build()

        val call = httpClient.newCall(request)
        if (isPreview) {
            activePreviewCall.set(call)
        }
        return try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw VietDubException.RateLimited("Google Dịch TTS tạm thời từ chối (HTTP ${resp.code}).")
                }
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                if (bytes.size < 128) {
                    throw IOException("Dữ liệu âm thanh Google Dịch TTS quá ngắn.")
                }
                bytes
            }
        } finally {
            if (isPreview) {
                activePreviewCall.compareAndSet(call, null)
            }
        }
    }

    private data class DecodedPcm(
        val pcmBytes: ByteArray,
        val sampleRate: Int,
    )

    private fun decodeMp3FileToMonoPcm(mp3File: File): DecodedPcm {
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

    private fun writeWavFile(outFile: File, pcmData: ByteArray, sampleRate: Int, channels: Int) {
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

    private fun splitIntoChunks(text: String, maxChars: Int): List<String> {
        if (text.length <= maxChars) return listOf(text)
        val result = mutableListOf<String>()
        var remaining = text.trim()
        while (remaining.length > maxChars) {
            var splitAt = remaining.lastIndexOfAny(charArrayOf('.', '!', '?', ',', ';'), startIndex = maxChars)
            if (splitAt < maxChars / 2) {
                splitAt = remaining.lastIndexOf(' ', startIndex = maxChars)
            }
            if (splitAt <= 0) splitAt = maxChars
            result.add(remaining.substring(0, splitAt + 1).trim())
            remaining = remaining.substring(splitAt + 1).trim()
        }
        if (remaining.isNotEmpty()) result.add(remaining)
        return result
    }

    override fun release() {
        stopPreview()
        previewScope.cancel()
    }

    companion object {
        const val VOICE_VI_FEMALE_ONLINE = "gtts:vi_female_online"
        private const val MAX_CHUNK_CHARS = 180
        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
