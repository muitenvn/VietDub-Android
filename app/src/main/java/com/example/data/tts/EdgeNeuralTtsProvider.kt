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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * Kho giọng đọc tiếng Việt Neural siêu tự nhiên và tốc độ tạo âm thanh cao qua Microsoft Edge Read Aloud
 * (`vi-VN-HoaiMyNeural` & `vi-VN-NamMinhNeural`), miễn phí không cần API key:
 * - Dùng chuẩn xác thực `Sec-MS-GEC` v2 (CS64 + SHA-256) kèm tự hiệu chuẩn lệch giờ máy chủ (clock skew).
 * - Hỗ trợ chỉnh tốc độ trực tiếp ngay trong SSML (`<prosody rate="..." pitch="...">`) nên giọng rất tự nhiên;
 *   nếu tốc độ yêu cầu vượt +100% (2.0x), phần vượt được nén mượt tiếp bằng SOLA không giới hạn tốc độ.
 * - Hoàn toàn stateless & thread-safe -> có thể gọi song song nhiều luồng khi xuất video để tạo giọng nhanh gấp 5-6 lần.
 */
class EdgeNeuralTtsProvider(
    private val appContext: Context,
    private val httpClient: OkHttpClient,
) : TtsProvider {

    override val id: String = "edge_neural_free_tts"
    override val displayName: String = "Microsoft Edge Neural (Hoài My · Nam Minh)"
    override val requiresApiKey: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val previewScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var previewJob: Job? = null
    private val activePreviewSocket = AtomicReference<WebSocket?>(null)
    private var mediaPlayer: MediaPlayer? = null
    private var previewCallback: ((Boolean) -> Unit)? = null
    private val previewToken = AtomicLong(0L)

    private data class EdgeVoiceSpec(
        val id: String,
        val displayName: String,
        val badge: String,
        val neuralVoiceShortName: String,
        val neuralVoiceFullName: String,
        val pitchHz: Int,
        val baseRateMultiplier: Float = 1.0f,
    )

    private val voiceSpecs: List<EdgeVoiceSpec> = listOf(
        EdgeVoiceSpec(
            id = VOICE_HOAIMY_CHUAN,
            displayName = "Hoài My · Nữ chuẩn (Tự nhiên)",
            badge = "Edge Neural · Nhanh · Chỉnh tốc độ",
            neuralVoiceShortName = "vi-VN-HoaiMyNeural",
            neuralVoiceFullName = "Microsoft Server Speech Text to Speech Voice (vi-VN, HoaiMyNeural)",
            pitchHz = 0,
        ),
        EdgeVoiceSpec(
            id = VOICE_NAMMINH_CHUAN,
            displayName = "Nam Minh · Nam chuẩn (Dẫn chuyện)",
            badge = "Edge Neural · Nhanh · Chỉnh tốc độ",
            neuralVoiceShortName = "vi-VN-NamMinhNeural",
            neuralVoiceFullName = "Microsoft Server Speech Text to Speech Voice (vi-VN, NamMinhNeural)",
            pitchHz = 0,
        ),
        EdgeVoiceSpec(
            id = VOICE_HOAIMY_TRE,
            displayName = "Hoài My · Nữ trẻ (Sáng, hoạt bát)",
            badge = "Edge Neural · Nhanh · Chỉnh tốc độ",
            neuralVoiceShortName = "vi-VN-HoaiMyNeural",
            neuralVoiceFullName = "Microsoft Server Speech Text to Speech Voice (vi-VN, HoaiMyNeural)",
            pitchHz = 14,
        ),
        EdgeVoiceSpec(
            id = VOICE_NAMMINH_TRAM,
            displayName = "Nam Minh · Nam trầm (Review phim)",
            badge = "Edge Neural · Nhanh · Chỉnh tốc độ",
            neuralVoiceShortName = "vi-VN-NamMinhNeural",
            neuralVoiceFullName = "Microsoft Server Speech Text to Speech Voice (vi-VN, NamMinhNeural)",
            pitchHz = -14,
        ),
        EdgeVoiceSpec(
            id = VOICE_HOAIMY_DIU,
            displayName = "Hoài My · Nữ ấm áp (Kể chuyện)",
            badge = "Edge Neural · Nhanh · Chỉnh tốc độ",
            neuralVoiceShortName = "vi-VN-HoaiMyNeural",
            neuralVoiceFullName = "Microsoft Server Speech Text to Speech Voice (vi-VN, HoaiMyNeural)",
            pitchHz = -8,
        ),
        EdgeVoiceSpec(
            id = VOICE_NAMMINH_TRE,
            displayName = "Nam Minh · Nam trẻ (Năng động)",
            badge = "Edge Neural · Nhanh · Chỉnh tốc độ",
            neuralVoiceShortName = "vi-VN-NamMinhNeural",
            neuralVoiceFullName = "Microsoft Server Speech Text to Speech Voice (vi-VN, NamMinhNeural)",
            pitchHz = 12,
        ),
        EdgeVoiceSpec(
            id = VOICE_HOAIMY_REVIEW,
            displayName = "Hoài My · Nữ review nhanh (Sắc nét)",
            badge = "Edge Neural · Rất nhanh",
            neuralVoiceShortName = "vi-VN-HoaiMyNeural",
            neuralVoiceFullName = "Microsoft Server Speech Text to Speech Voice (vi-VN, HoaiMyNeural)",
            pitchHz = 6,
            baseRateMultiplier = 1.12f,
        ),
        EdgeVoiceSpec(
            id = VOICE_NAMMINH_TINTUC,
            displayName = "Nam Minh · Nam tin tức (Rõ ràng)",
            badge = "Edge Neural · Rất nhanh",
            neuralVoiceShortName = "vi-VN-NamMinhNeural",
            neuralVoiceFullName = "Microsoft Server Speech Text to Speech Voice (vi-VN, NamMinhNeural)",
            pitchHz = -5,
            baseRateMultiplier = 1.08f,
        ),
        EdgeVoiceSpec(
            id = VOICE_TRE_EM,
            displayName = "Bé nhỏ · Hoạt hình (Trẻ em / Nữ)",
            badge = "Edge Neural · Nhanh",
            neuralVoiceShortName = "vi-VN-HoaiMyNeural",
            neuralVoiceFullName = "Microsoft Server Speech Text to Speech Voice (vi-VN, HoaiMyNeural)",
            pitchHz = 30,
        ),
    )

    private val specById: Map<String, EdgeVoiceSpec> = voiceSpecs.associateBy { it.id }

    override suspend fun listVoices(): List<VoiceOption> {
        return voiceSpecs.map { spec ->
            VoiceOption(
                id = spec.id,
                name = spec.displayName,
                languageTag = "vi-VN",
                providerType = VoiceProviderType.FREE_ONLINE_EDGE_STAGE2,
                isAvailableNow = true,
                badge = spec.badge,
                pitch = 1.0f,
                nativeVoiceKey = spec.neuralVoiceShortName,
            )
        }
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

        val spec = specById[voice.id] ?: voiceSpecs.first()
        mainHandler.post {
            if (previewToken.get() == token) onSpeakingStateChanged(true)
        }
        previewJob = previewScope.launch {
            val previewFile = File(appContext.cacheDir, "edge_preview_${token}.mp3")
            try {
                val mp3Bytes = synthesizeMp3WithRetry(
                    text = cleanText.take(400),
                    spec = spec,
                    ssmlRate = spec.baseRateMultiplier.coerceIn(0.6f, 2.0f),
                    isPreview = true,
                )
                if (previewToken.get() != token) {
                    runCatching { previewFile.delete() }
                    return@launch
                }
                previewFile.writeBytes(mp3Bytes)
                mainHandler.post {
                    if (previewToken.get() != token) {
                        runCatching { previewFile.delete() }
                        return@post
                    }
                    playPreviewFile(
                        file = previewFile,
                        token = token,
                        onSpeakingStateChanged = onSpeakingStateChanged,
                        onError = onError,
                    )
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                runCatching { previewFile.delete() }
                throw ce
            } catch (e: Exception) {
                runCatching { previewFile.delete() }
                val detail = (e as? VietDubException)?.userMessage
                    ?: e.message
                    ?: "Edge Neural không phản hồi."
                Log.w(TAG, "Edge Neural preview failed: $detail", e)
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
                    Log.w(TAG, "Edge Neural start failed", err)
                    if (previewToken.get() == token) {
                        onSpeakingStateChanged(false)
                        onError?.invoke("Không phát được âm thanh nghe thử: ${err.message ?: "lỗi MediaPlayer"}.")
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
                Log.w(TAG, "Edge Neural MediaPlayer error what=$what extra=$extra")
                if (previewToken.get() == token) {
                    onSpeakingStateChanged(false)
                    onError?.invoke("Lỗi trình phát âm thanh (mã $what/$extra).")
                }
                releaseCurrentMediaPlayer()
                runCatching { file.delete() }
                true
            }
            mediaPlayer = mp
            mp.prepareAsync()
        }.onFailure { err ->
            Log.w(TAG, "Edge Neural MediaPlayer init failed", err)
            releaseCurrentMediaPlayer()
            runCatching { file.delete() }
            if (previewToken.get() == token) {
                onSpeakingStateChanged(false)
                onError?.invoke("Không mở được tệp âm thanh nghe thử: ${err.message ?: "lỗi không rõ"}.")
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
        activePreviewSocket.getAndSet(null)?.cancel()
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

        val spec = specById[voice.id] ?: voiceSpecs.first()
        val effectiveTargetRate = (speechRate * spec.baseRateMultiplier).coerceAtLeast(0.5f)
        // Edge Neural SSML xử lý cực mượt từ 0.5x đến 2.0x; phần vượt 2.0x (không giới hạn tốc độ) nén mượt tiếp bằng SOLA
        val ssmlRate = effectiveTargetRate.coerceIn(0.5f, 2.0f)
        val extraSolaFactor = effectiveTargetRate / ssmlRate

        val chunks = splitIntoChunks(cleanText, MAX_CHUNK_CHARS)
        val outFile = File(outputFilePath)
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()

        val pcmOut = ByteArrayOutputStream(32768)
        var detectedSampleRate = 24000
        val tempMp3 = File(outFile.parentFile, "tmp_edge_${outFile.nameWithoutExtension}_${UUID.randomUUID().toString().take(6)}.mp3")

        try {
            for (chunk in chunks) {
                currentCoroutineContext().ensureActive()
                val mp3Bytes = synthesizeMp3WithRetry(
                    text = chunk,
                    spec = spec,
                    ssmlRate = ssmlRate,
                    isPreview = false,
                )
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

        val rawPcm = pcmOut.toByteArray()
        if (rawPcm.isEmpty()) return@withContext ""

        val finalPcm = if (extraSolaFactor > 1.02f) {
            Mp3ToWavDecoder.applySpeedToMonoPcmBytes(
                pcmBytes = rawPcm,
                sampleRate = detectedSampleRate,
                speedFactor = extraSolaFactor,
            )
        } else {
            rawPcm
        }

        Mp3ToWavDecoder.writeWavFile(outFile, finalPcm, detectedSampleRate, channels = 1)
        outFile.absolutePath
    }

    private suspend fun synthesizeMp3WithRetry(
        text: String,
        spec: EdgeVoiceSpec,
        ssmlRate: Float,
        isPreview: Boolean,
    ): ByteArray {
        var lastError: Throwable? = null
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            try {
                return fetchEdgeAudioOverWebSocket(
                    text = text,
                    spec = spec,
                    ssmlRate = ssmlRate,
                    isPreview = isPreview,
                )
            } catch (e: ClockSkewRetryException) {
                lastError = e
                // Đã cập nhật clockSkewSeconds từ header Date của máy chủ -> thử lại ngay
            } catch (e: Exception) {
                lastError = e
                if (attempt == 1) break
            }
        }
        throw VietDubException.ExtractorFailed(
            "Edge Neural TTS tạm không phản hồi: ${lastError?.message ?: "Lỗi kết nối."}",
            lastError,
        )
    }

    private class ClockSkewRetryException(message: String) : IOException(message)

    private suspend fun fetchEdgeAudioOverWebSocket(
        text: String,
        spec: EdgeVoiceSpec,
        ssmlRate: Float,
        isPreview: Boolean,
    ): ByteArray {
        val connectionId = UUID.randomUUID().toString().replace("-", "")
        val requestId = UUID.randomUUID().toString().replace("-", "")
        val secMsGec = generateSecMsGecV2()
        val muid = generateRandomMuid()

        val wsUrl = "$WSS_ENDPOINT?TrustedClientToken=$TRUSTED_CLIENT_TOKEN" +
            "&Sec-MS-GEC=$secMsGec" +
            "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION" +
            "&ConnectionId=$connectionId"

        val request = Request.Builder()
            .url(wsUrl)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", EDGE_ORIGIN)
            .header("User-Agent", EDGE_USER_AGENT)
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "muid=$muid;")
            .build()

        val resultDeferred = CompletableDeferred<ByteArray>()
        val audioBuffer = ByteArrayOutputStream(24576)

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val timestamp = formatJsUtcDate()
                val configPayload = "X-Timestamp:$timestamp\r\n" +
                    "Content-Type:application/json; charset=utf-8\r\n" +
                    "Path:speech.config\r\n\r\n" +
                    "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"},\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}\r\n"
                webSocket.send(configPayload)

                val ssml = buildSsml(
                    voiceFullName = spec.neuralVoiceFullName,
                    text = text,
                    rate = ssmlRate,
                    pitchHz = spec.pitchHz,
                )
                val ssmlPayload = "X-RequestId:$requestId\r\n" +
                    "Content-Type:application/ssml+xml\r\n" +
                    "X-Timestamp:${timestamp}Z\r\n" +
                    "Path:ssml\r\n\r\n" +
                    ssml
                webSocket.send(ssmlPayload)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.contains("Path:turn.end")) {
                    val bytes = audioBuffer.toByteArray()
                    if (bytes.size >= 128) {
                        resultDeferred.complete(bytes)
                    } else {
                        resultDeferred.completeExceptionally(IOException("Edge TTS trả về âm thanh rỗng."))
                    }
                    runCatching { webSocket.close(1000, "done") }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val raw = bytes.toByteArray()
                if (raw.size < 2) return
                val headerLen = ((raw[0].toInt() and 0xFF) shl 8) or (raw[1].toInt() and 0xFF)
                val audioOffset = 2 + headerLen
                if (headerLen < 0 || audioOffset >= raw.size) return
                val headerText = String(raw, 2, headerLen, Charsets.UTF_8)
                if (headerText.contains("Path:audio")) {
                    audioBuffer.write(raw, audioOffset, raw.size - audioOffset)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!resultDeferred.isCompleted) {
                    if (response?.code == 403) {
                        val serverDate = response.header("Date")
                        if (!serverDate.isNullOrBlank() && adjustClockSkewFromServerDate(serverDate)) {
                            resultDeferred.completeExceptionally(ClockSkewRetryException("Đồng bộ lại giờ máy chủ Edge TTS (403)."))
                            return
                        }
                    }
                    resultDeferred.completeExceptionally(
                        IOException("Edge WebSocket thất bại (HTTP ${response?.code ?: -1}): ${t.message}", t)
                    )
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!resultDeferred.isCompleted) {
                    val bytes = audioBuffer.toByteArray()
                    if (bytes.size >= 128) {
                        resultDeferred.complete(bytes)
                    } else {
                        resultDeferred.completeExceptionally(IOException("Edge WebSocket đóng sớm ($code: $reason)."))
                    }
                }
            }
        }

        val ws = httpClient.newWebSocket(request, listener)
        if (isPreview) {
            activePreviewSocket.set(ws)
        }

        return try {
            val audio = withTimeoutOrNull(14_000L) { resultDeferred.await() }
                ?: run {
                    ws.cancel()
                    throw IOException("Hết thời gian chờ giọng Edge Neural.")
                }
            audio
        } catch (e: Exception) {
            ws.cancel()
            throw e
        } finally {
            if (isPreview) {
                activePreviewSocket.compareAndSet(ws, null)
            }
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
        const val VOICE_HOAIMY_CHUAN = "edge:vi_hoaimy_chuan"
        const val VOICE_NAMMINH_CHUAN = "edge:vi_namminh_chuan"
        const val VOICE_HOAIMY_TRE = "edge:vi_hoaimy_tre"
        const val VOICE_NAMMINH_TRAM = "edge:vi_namminh_tram"
        const val VOICE_HOAIMY_DIU = "edge:vi_hoaimy_diu"
        const val VOICE_NAMMINH_TRE = "edge:vi_namminh_tre"
        const val VOICE_HOAIMY_REVIEW = "edge:vi_hoaimy_review"
        const val VOICE_NAMMINH_TINTUC = "edge:vi_namminh_tintuc"
        const val VOICE_TRE_EM = "edge:vi_tre_em"

        const val DEFAULT_EDGE_VOICE_ID = VOICE_HOAIMY_CHUAN

        private const val TAG = "EdgeNeuralTts"
        private const val MAX_CHUNK_CHARS = 380
        private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
        private const val CHROMIUM_FULL_VERSION = "143.0.3650.75"
        private const val SEC_MS_GEC_VERSION = "2-$CHROMIUM_FULL_VERSION"
        private const val WSS_ENDPOINT = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
        private const val EDGE_ORIGIN = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold"
        private const val EDGE_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0"

        private const val WIN_EPOCH_SECONDS = 11_644_473_600L
        private val COPYRIGHT_PREFIX =
            "Copyright (C) Microsoft Corporation. All rights reserved.".toByteArray(Charsets.US_ASCII)

        private val clockSkewSeconds = AtomicLong(0L)
        private val secureRandom = SecureRandom()

        // Các hằng số CS64 chuẩn từ chuẩn Sec-MS-GEC v2 (edge-tts >= 7.3.0)
        private val CS64_COEFFICIENTS: Array<Pair<Int, Int>> = arrayOf(
            0xE82E91B1.toInt() to 0xB32700D0.toInt(),
            0x44DE24C6.toInt() to 0x88DFF51D.toInt(),
            0x3BEB65BC.toInt() to 0x29514038.toInt(),
            0xC89C5933.toInt() to 0xB328CBDF.toInt(),
            0x8D1EC211.toInt() to 0xD405B4D5.toInt(),
            0x314EF5D5.toInt() to 0x26E55F3C.toInt(),
            0xE92491B1.toInt() to 0x607801C6.toInt(),
            0xF0A5B9D5.toInt() to 0x82B2C1FB.toInt(),
            0x06064CF3.toInt() to 0xFA51A3DA.toInt(),
            0xDA79FA60.toInt() to 0x207CC464.toInt(),
            0xBED20560.toInt() to 0x3C3C74F3.toInt(),
            0x89F9C9F8.toInt() to 0xD2D14B61.toInt(),
            0x35FA38C6.toInt() to 0xBB04A2C1.toInt(),
            0xCB49E3C6.toInt() to 0xC5626167.toInt(),
        )
        private const val CS64_FACTOR: Int = 0x82893933.toInt()
        private const val CS64_ADJUSTMENT0: Int = 0xF2F90B1A.toInt()
        private const val CS64_ADJUSTMENT1: Int = 0x0B1A0000

        internal fun generateSecMsGecV2(
            unixTimestampSeconds: Long = (System.currentTimeMillis() / 1000L) + clockSkewSeconds.get(),
        ): String {
            var ticks = unixTimestampSeconds + WIN_EPOCH_SECONDS
            ticks -= (ticks % 300L)
            ticks *= 10_000_000L

            val suffix = "${ticks}${TRUSTED_CLIENT_TOKEN}".toByteArray(Charsets.US_ASCII)
            val fullPayload = ByteArray(COPYRIGHT_PREFIX.size + suffix.size)
            System.arraycopy(COPYRIGHT_PREFIX, 0, fullPayload, 0, COPYRIGHT_PREFIX.size)
            System.arraycopy(suffix, 0, fullPayload, COPYRIGHT_PREFIX.size, suffix.size)

            val sha256Digest = MessageDigest.getInstance("SHA-256").digest(fullPayload)
            val (w0, w1) = computeCs64Digest(suffix, sha256Digest)
            val cs64Hex = packTwoIntsLeHexUpper(w0, w1)
            val shaHex = bytesToHexUpper(sha256Digest)
            return "$cs64Hex-$shaHex"
        }

        internal fun computeCs64Digest(data: ByteArray, sha256Digest: ByteArray): Pair<Int, Int> {
            val keyA = unpackIntLe(sha256Digest, 0) or 1
            val keyB = unpackIntLe(sha256Digest, 4) or 1
            val factor0 = keyA * CS64_FACTOR
            val factor1 = keyB * CS64_FACTOR

            val words = toWordsLe4EvenWithLeadingZero(data)
            val totalLen = CS64_COEFFICIENTS.size + words.size
            val terms = IntArray(totalLen)
            val offsets = IntArray(totalLen)

            for (i in CS64_COEFFICIENTS.indices) {
                val (coeff, offset) = CS64_COEFFICIENTS[i]
                terms[i] = coeff * if (i % 2 == 0) factor0 else factor1
                offsets[i] = offset
            }

            var cursor = CS64_COEFFICIENTS.size
            for (index in words.indices) {
                val word = words[index]
                var term = word * if (index % 2 == 0) keyA else keyB
                var offset = rol16(word) * if (index % 2 == 0) 0xEF0569FB.toInt() else 0xC31713DB.toInt()
                if (index == 0) {
                    term += CS64_ADJUSTMENT0 * factor0
                    offset += CS64_ADJUSTMENT1
                }
                terms[cursor] = term
                offsets[cursor] = offset
                cursor++
            }

            var swapAcc = 0
            var swapLast = 0
            var state = 0
            var acc = 0
            var index = 0
            while (index < terms.size) {
                val x = terms[index]
                val y = terms[index + 1]
                var t = rol16(offsets[index] + x)
                var q = t * 0x76F50F34
                swapAcc += (rol16(q) * 0xC3EFEA97.toInt() + q)
                t = rol16(offsets[index + 1] + y)
                q = t * 0x1881CE3C
                swapLast = (rol16(q) * 0x35BD1EC9 + q)
                swapAcc += swapLast
                state = state * keyA + x
                state = rol16(state) * 0xCF98B111.toInt()
                state = rol16(state) * 0x87085B9F.toInt()
                state += y
                acc += state
                index += 2
            }

            return (swapLast xor state) to (swapAcc xor acc)
        }

        private fun rol16(value: Int): Int = (value shl 16) or (value ushr 16)

        private fun unpackIntLe(bytes: ByteArray, offset: Int): Int {
            return (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)
        }

        private fun toWordsLe4EvenWithLeadingZero(data: ByteArray): IntArray {
            val rawLen = data.size + 1
            val paddedLen = (rawLen + 3) and 3.inv()
            var wordCount = paddedLen / 4
            if (wordCount % 2 != 0) wordCount++
            val padded = ByteArray(wordCount * 4)
            // Byte 0 là 0x00, tiếp theo là data
            System.arraycopy(data, 0, padded, 1, data.size)
            val words = IntArray(wordCount)
            for (i in 0 until wordCount) {
                words[i] = unpackIntLe(padded, i * 4)
            }
            return words
        }

        private fun packTwoIntsLeHexUpper(w0: Int, w1: Int): String {
            val out = ByteArray(8)
            out[0] = (w0 and 0xFF).toByte()
            out[1] = ((w0 ushr 8) and 0xFF).toByte()
            out[2] = ((w0 ushr 16) and 0xFF).toByte()
            out[3] = ((w0 ushr 24) and 0xFF).toByte()
            out[4] = (w1 and 0xFF).toByte()
            out[5] = ((w1 ushr 8) and 0xFF).toByte()
            out[6] = ((w1 ushr 16) and 0xFF).toByte()
            out[7] = ((w1 ushr 24) and 0xFF).toByte()
            return bytesToHexUpper(out)
        }

        private fun bytesToHexUpper(bytes: ByteArray): String {
            val hexChars = "0123456789ABCDEF"
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                sb.append(hexChars[v ushr 4])
                sb.append(hexChars[v and 0x0F])
            }
            return sb.toString()
        }

        internal fun buildSsml(
            voiceFullName: String,
            text: String,
            rate: Float,
            pitchHz: Int,
        ): String {
            val ratePct = ((rate.coerceIn(0.5f, 2.0f) - 1.0f) * 100f).roundToInt()
            val rateStr = if (ratePct >= 0) "+$ratePct%" else "$ratePct%"
            val pitchStr = if (pitchHz >= 0) "+${pitchHz}Hz" else "${pitchHz}Hz"
            val escapedText = escapeXml(text)
            return "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='vi-VN'>" +
                "<voice name='$voiceFullName'>" +
                "<prosody pitch='$pitchStr' rate='$rateStr' volume='+0%'>$escapedText</prosody>" +
                "</voice></speak>"
        }

        internal fun escapeXml(raw: String): String {
            val sb = StringBuilder(raw.length + 16)
            for (ch in raw) {
                when (ch) {
                    '&' -> sb.append("&amp;")
                    '<' -> sb.append("&lt;")
                    '>' -> sb.append("&gt;")
                    '"' -> sb.append("&quot;")
                    '\'' -> sb.append("&apos;")
                    else -> if (ch >= ' ' || ch == '\n' || ch == '\t') sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun generateRandomMuid(): String {
            val bytes = ByteArray(16)
            secureRandom.nextBytes(bytes)
            return bytesToHexUpper(bytes)
        }

        private fun formatJsUtcDate(): String {
            val sdf = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
            sdf.timeZone = TimeZone.getTimeZone("UTC")
            return sdf.format(Date())
        }

        private fun adjustClockSkewFromServerDate(dateHeader: String): Boolean {
            return runCatching {
                val sdf = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
                sdf.timeZone = TimeZone.getTimeZone("GMT")
                val parsed = sdf.parse(dateHeader) ?: return false
                val serverSec = parsed.time / 1000L
                val localSec = System.currentTimeMillis() / 1000L
                val skew = serverSec - localSec
                clockSkewSeconds.set(skew)
                true
            }.getOrDefault(false)
        }
    }
}
