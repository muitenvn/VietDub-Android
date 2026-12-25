package com.example.data.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log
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
import java.io.FileInputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Giọng đọc tiếng Việt trực tuyến miễn phí qua Google Dịch TTS (không cần API key):
 * - Xoay vòng nhiều cổng Google Dịch để tăng tốc tạo âm thanh song song & giảm giới hạn tần suất.
 * - Giải mã MP3 -> PCM mono 16-bit và ÁP DỤNG TRỰC TIẾP `speechRate` bằng thuật toán SOLA giữ tông giọng
 *   (khắc phục triệt để lỗi giọng Google Dịch bị chậm cố định 1.0x so với video).
 */
class GoogleTranslateTtsProvider(
    private val appContext: Context,
    private val httpClient: OkHttpClient,
) : TtsProvider {

    override val id: String = "google_translate_free_tts"
    override val displayName: String = "Google Dịch TTS (Miễn phí · Chỉnh tốc độ)"
    override val requiresApiKey: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val previewScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var previewJob: Job? = null
    private val activePreviewCall = AtomicReference<Call?>(null)
    private var mediaPlayer: MediaPlayer? = null
    private var previewCallback: ((Boolean) -> Unit)? = null
    private val previewToken = AtomicLong(0L)
    private val hostRotation = AtomicInteger(0)

    private val ttsEndpoints = listOf(
        "https://translate.google.com/translate_tts" to "tw-ob",
        "https://translate.googleapis.com/translate_tts" to "gtx",
        "https://translate.google.com.vn/translate_tts" to "tw-ob",
    )

    override suspend fun listVoices(): List<VoiceOption> {
        return listOf(
            VoiceOption(
                id = VOICE_VI_FEMALE_ONLINE,
                name = "Google Dịch · Nữ chuẩn (Online)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.GOOGLE_TRANSLATE_FREE_ONLINE,
                isAvailableNow = true,
                badge = "Google Online · Chỉnh tốc độ",
                pitch = 1.0f,
            ),
            VoiceOption(
                id = VOICE_VI_FEMALE_FAST,
                name = "Google Dịch · Nữ đọc nhanh (1.25x)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.GOOGLE_TRANSLATE_FREE_ONLINE,
                isAvailableNow = true,
                badge = "Google Online · Nhanh",
                pitch = 1.0f,
            ),
        )
    }

    override fun previewVoice(
        voice: VoiceOption,
        sampleText: String,
        onSpeakingStateChanged: (Boolean) -> Unit,
        onError: ((String) -> Unit)?,
    ) {
        val token = previewToken.incrementAndGet()
        stopPreviewInternal(notifyOldCallback = true)
        previewCallback = onSpeakingStateChanged
        val cleanText = TtsTextSanitizer.sanitizeForSpeech(sampleText).ifBlank { sampleText.trim() }
        if (cleanText.isBlank()) {
            onSpeakingStateChanged(false)
            return
        }

        val previewSpeed = if (voice.id == VOICE_VI_FEMALE_FAST) 1.25f else 1.0f
        mainHandler.post {
            if (previewToken.get() == token) onSpeakingStateChanged(true)
        }
        previewJob = previewScope.launch {
            val previewMp3 = File(appContext.cacheDir, "gtts_preview_${token}.mp3")
            val previewWav = File(appContext.cacheDir, "gtts_preview_${token}.wav")
            try {
                val mp3Bytes = fetchMp3Chunk(cleanText.take(MAX_CHUNK_CHARS), isPreview = true)
                if (previewToken.get() != token) return@launch
                previewMp3.writeBytes(mp3Bytes)
                val playFile = if (previewSpeed > 1.02f) {
                    val decoded = Mp3ToWavDecoder.decodeMp3FileToMonoPcm(previewMp3)
                    if (decoded.pcmBytes.isNotEmpty()) {
                        val scaled = Mp3ToWavDecoder.applySpeedToMonoPcmBytes(
                            pcmBytes = decoded.pcmBytes,
                            sampleRate = decoded.sampleRate,
                            speedFactor = previewSpeed,
                        )
                        Mp3ToWavDecoder.writeWavFile(previewWav, scaled, decoded.sampleRate, channels = 1)
                        runCatching { previewMp3.delete() }
                        previewWav
                    } else {
                        previewMp3
                    }
                } else {
                    previewMp3
                }

                mainHandler.post {
                    if (previewToken.get() != token) {
                        runCatching { playFile.delete() }
                        return@post
                    }
                    playPreviewFile(
                        file = playFile,
                        token = token,
                        onSpeakingStateChanged = onSpeakingStateChanged,
                        onError = onError,
                    )
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                runCatching { previewMp3.delete() }
                runCatching { previewWav.delete() }
                throw ce
            } catch (e: Exception) {
                runCatching { previewMp3.delete() }
                runCatching { previewWav.delete() }
                val detail = (e as? VietDubException)?.userMessage
                    ?: e.message
                    ?: "Google Dịch TTS không phản hồi."
                Log.w(TAG, "Google TTS preview failed: $detail", e)
                mainHandler.post {
                    if (previewToken.get() == token) {
                        onSpeakingStateChanged(false)
                        onError?.invoke(detail)
                    }
                }
            }
        }
    }

    private fun playPreviewFile(
        file: File,
        token: Long,
        onSpeakingStateChanged: (Boolean) -> Unit,
        onError: ((String) -> Unit)?,
    ) {
        var fis: FileInputStream? = null
        runCatching {
            releaseCurrentMediaPlayer()
            fis = FileInputStream(file)
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(fis!!.fd)
            mp.setVolume(1.0f, 1.0f)
            mp.setOnPreparedListener { prepared ->
                if (previewToken.get() != token) {
                    runCatching { prepared.release() }
                    runCatching { file.delete() }
                    return@setOnPreparedListener
                }
                runCatching { prepared.start() }.onFailure { err ->
                    if (previewToken.get() == token) {
                        onSpeakingStateChanged(false)
                        onError?.invoke("Không phát được giọng Google Dịch: ${err.message ?: "lỗi MediaPlayer"}.")
                    }
                    releaseCurrentMediaPlayer()
                    runCatching { file.delete() }
                }
            }
            mp.setOnCompletionListener {
                if (previewToken.get() == token) {
                    onSpeakingStateChanged(false)
                }
                releaseCurrentMediaPlayer()
                runCatching { file.delete() }
            }
            mp.setOnErrorListener { _, what, extra ->
                if (previewToken.get() == token) {
                    onSpeakingStateChanged(false)
                    onError?.invoke("Lỗi trình phát âm thanh Google Dịch (mã $what/$extra).")
                }
                releaseCurrentMediaPlayer()
                runCatching { file.delete() }
                true
            }
            mediaPlayer = mp
            mp.prepareAsync()
        }.onFailure { err ->
            releaseCurrentMediaPlayer()
            runCatching { file.delete() }
            if (previewToken.get() == token) {
                onSpeakingStateChanged(false)
                onError?.invoke("Không mở được âm thanh Google Dịch: ${err.message ?: "lỗi không rõ"}.")
            }
        }
        runCatching { fis?.close() }
    }

    private fun releaseCurrentMediaPlayer() {
        val old = mediaPlayer
        mediaPlayer = null
        if (old != null) {
            runCatching {
                old.setOnPreparedListener(null)
                old.setOnCompletionListener(null)
                old.setOnErrorListener(null)
                if (old.isPlaying) old.stop()
                old.release()
            }
        }
    }

    private fun stopPreviewInternal(notifyOldCallback: Boolean) {
        val oldCallback = previewCallback
        previewCallback = null
        previewJob?.cancel()
        previewJob = null
        activePreviewCall.getAndSet(null)?.cancel()
        mainHandler.post {
            releaseCurrentMediaPlayer()
            if (notifyOldCallback) {
                oldCallback?.invoke(false)
            }
        }
    }

    override fun stopPreview() {
        previewToken.incrementAndGet()
        stopPreviewInternal(notifyOldCallback = true)
    }

    override suspend fun synthesizeToFile(
        text: String,
        voice: VoiceOption,
        speechRate: Float,
        outputFilePath: String,
    ): String = withContext(Dispatchers.IO) {
        val cleanText = TtsTextSanitizer.sanitizeForSpeech(text)
        if (cleanText.isEmpty()) return@withContext ""

        val voiceMultiplier = if (voice.id == VOICE_VI_FEMALE_FAST) 1.25f else 1.0f
        val effectiveSpeed = (speechRate * voiceMultiplier).coerceAtLeast(0.5f)

        val chunks = splitIntoChunks(cleanText, MAX_CHUNK_CHARS)
        val outFile = File(outputFilePath)
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()

        val pcmOut = ByteArrayOutputStream(32768)
        var detectedSampleRate = 24000

        val tempMp3 = File(
            outFile.parentFile,
            "tmp_gtts_${outFile.nameWithoutExtension}_${UUID.randomUUID().toString().take(6)}.mp3",
        )
        try {
            for (chunk in chunks) {
                currentCoroutineContext().ensureActive()
                val mp3Bytes = fetchMp3Chunk(chunk, isPreview = false)
                tempMp3.writeBytes(mp3Bytes)
                val decoded = Mp3ToWavDecoder.decodeMp3FileToMonoPcm(tempMp3)
                if (decoded.pcmBytes.isNotEmpty()) {
                    detectedSampleRate = decoded.sampleRate
                    pcmOut.write(decoded.pcmBytes)
                }
            }
        } finally {
            runCatching { tempMp3.delete() }
        }

        val allPcm = pcmOut.toByteArray()
        if (allPcm.isEmpty()) return@withContext ""

        val speedAdjustedPcm = Mp3ToWavDecoder.applySpeedToMonoPcmBytes(
            pcmBytes = allPcm,
            sampleRate = detectedSampleRate,
            speedFactor = effectiveSpeed,
        )

        Mp3ToWavDecoder.writeWavFile(outFile, speedAdjustedPcm, detectedSampleRate, channels = 1)
        outFile.absolutePath
    }

    private fun fetchMp3Chunk(text: String, isPreview: Boolean): ByteArray {
        val startIdx = Math.floorMod(hostRotation.getAndIncrement(), ttsEndpoints.size)
        var lastError: Exception? = null

        for (attempt in ttsEndpoints.indices) {
            val (baseUrl, clientParam) = ttsEndpoints[(startIdx + attempt) % ttsEndpoints.size]
            val url = baseUrl.toHttpUrl().newBuilder()
                .addQueryParameter("ie", "UTF-8")
                .addQueryParameter("tl", "vi")
                .addQueryParameter("client", clientParam)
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
            try {
                call.execute().use { resp ->
                    if (resp.isSuccessful) {
                        val bytes = resp.body?.bytes() ?: ByteArray(0)
                        if (bytes.size >= 128) {
                            return bytes
                        }
                        lastError = IOException("Dữ liệu âm thanh Google Dịch TTS quá ngắn.")
                    } else {
                        lastError = VietDubException.RateLimited(
                            "Google Dịch TTS tạm thời từ chối (HTTP ${resp.code})."
                        )
                    }
                }
            } catch (e: IOException) {
                lastError = e
            } finally {
                if (isPreview) {
                    activePreviewCall.compareAndSet(call, null)
                }
            }
        }

        throw lastError ?: VietDubException.RateLimited("Google Dịch TTS không phản hồi.")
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
        private const val TAG = "GoogleTranslateTts"
        const val VOICE_VI_FEMALE_ONLINE = "gtts:vi_female_online"
        const val VOICE_VI_FEMALE_FAST = "gtts:vi_female_fast"
        private const val MAX_CHUNK_CHARS = 180
        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Mobile Safari/537.36"
    }
}
