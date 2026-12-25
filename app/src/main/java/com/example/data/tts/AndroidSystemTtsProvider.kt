package com.example.data.tts

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.example.domain.model.VietDubException
import com.example.domain.model.VoiceOption
import com.example.domain.model.VoiceProviderType
import com.example.domain.provider.TtsProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class AndroidSystemTtsProvider(
    private val appContext: Context,
) : TtsProvider {

    override val id: String = "android_system_tts"
    override val displayName: String = "Giọng đọc hệ thống Android (TTS)"
    override val requiresApiKey: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val initDeferred = CompletableDeferred<Boolean>()
    private val synthMutex = Mutex()
    private val pendingSyntheses = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    private var tts: TextToSpeech? = null
    private var isReady = false
    private var cachedNativeVoices: Map<String, Voice> = emptyMap()
    private var activeCallback: ((Boolean) -> Unit)? = null
    private var lastAppliedVoiceKey: String? = null
    private var lastAppliedSpeechRate: Float = -1f
    private var lastAppliedPitch: Float = -1f

    init {
        mainHandler.post {
            try {
                tts = TextToSpeech(appContext) { status ->
                    val success = status == TextToSpeech.SUCCESS
                    isReady = success
                    if (success) {
                        runCatching { tts?.language = Locale("vi", "VN") }
                        attachListener()
                    }
                    if (!initDeferred.isCompleted) {
                        initDeferred.complete(success)
                    }
                }
            } catch (_: Exception) {
                if (!initDeferred.isCompleted) {
                    initDeferred.complete(false)
                }
            }
        }
    }

    private fun attachListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (utteranceId?.startsWith("preview_") == true) {
                    mainHandler.post { activeCallback?.invoke(true) }
                }
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId != null) {
                    pendingSyntheses.remove(utteranceId)?.complete(true)
                }
                if (utteranceId?.startsWith("preview_") == true) {
                    mainHandler.post { activeCallback?.invoke(false) }
                }
            }

            @Deprecated("Deprecated in Android API")
            override fun onError(utteranceId: String?) {
                if (utteranceId != null) {
                    pendingSyntheses.remove(utteranceId)?.complete(false)
                }
                if (utteranceId?.startsWith("preview_") == true) {
                    mainHandler.post { activeCallback?.invoke(false) }
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId != null) {
                    pendingSyntheses.remove(utteranceId)?.complete(false)
                }
                if (utteranceId?.startsWith("preview_") == true) {
                    mainHandler.post { activeCallback?.invoke(false) }
                }
            }
        })
    }

    override suspend fun listVoices(): List<VoiceOption> {
        withTimeoutOrNull(2500L) { initDeferred.await() }

        val rawSystemOptions = mutableListOf<VoiceOption>()
        var bestMaleVoice: Voice? = null
        var bestFemaleVoice: Voice? = null
        var secondMaleVoice: Voice? = null
        var secondFemaleVoice: Voice? = null

        if (isReady) {
            val nativeVoices = runCatching { tts?.voices.orEmpty() }.getOrDefault(emptySet())
            val viVoices = nativeVoices
                .filter { it.locale?.language.equals("vi", ignoreCase = true) }
                .sortedWith(
                    compareBy<Voice> { it.isNetworkConnectionRequired }
                        .thenByDescending { it.quality }
                        .thenBy { it.name }
                )

            val voiceMap = mutableMapOf<String, Voice>()
            val males = mutableListOf<Voice>()
            val females = mutableListOf<Voice>()

            viVoices.forEachIndexed { idx, voice ->
                val optionId = "android_tts:${voice.name}"
                voiceMap[optionId] = voice
                voiceMap[voice.name] = voice

                when (classifyGender(voice.name)) {
                    VoiceGender.MALE -> males.add(voice)
                    VoiceGender.FEMALE -> females.add(voice)
                    VoiceGender.UNKNOWN -> {}
                }

                val friendlyLabel = buildFriendlyVoiceName(idx, voice)
                rawSystemOptions.add(
                    VoiceOption(
                        id = optionId,
                        name = friendlyLabel,
                        languageTag = voice.locale?.toLanguageTag() ?: "vi-VN",
                        providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                        isAvailableNow = true,
                        badge = if (voice.isNetworkConnectionRequired) "Android · Mạng" else "Android · Offline",
                        pitch = 1.0f,
                        nativeVoiceKey = voice.name,
                    )
                )
            }

            bestMaleVoice = males.firstOrNull() ?: viVoices.firstOrNull()
            secondMaleVoice = males.getOrNull(1) ?: bestMaleVoice
            bestFemaleVoice = females.firstOrNull() ?: viVoices.lastOrNull() ?: bestMaleVoice
            secondFemaleVoice = females.getOrNull(1) ?: bestFemaleVoice

            cachedNativeVoices = voiceMap
        }

        // 7 giọng nhân vật đa sắc thái miễn phí (ưu tiên giọng gốc nam/nữ thật trên máy kết hợp tinh chỉnh cao độ tự nhiên)
        val hasDistinctMaleAndFemale = bestMaleVoice != null &&
            bestFemaleVoice != null &&
            bestMaleVoice.name != bestFemaleVoice.name

        val characterPresets = listOf(
            VoiceOption(
                id = PRESET_NAM_CHUAN,
                name = "Nam chuẩn (Dẫn chuyện)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                isAvailableNow = true,
                badge = "Miễn phí · Offline",
                pitch = if (hasDistinctMaleAndFemale) 0.98f else 0.86f,
                nativeVoiceKey = bestMaleVoice?.name,
            ),
            VoiceOption(
                id = PRESET_NU_CHUAN,
                name = "Nữ chuẩn (Tự nhiên)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                isAvailableNow = true,
                badge = "Miễn phí · Offline",
                pitch = if (hasDistinctMaleAndFemale) 1.02f else 1.12f,
                nativeVoiceKey = bestFemaleVoice?.name,
            ),
            VoiceOption(
                id = PRESET_NAM_TRAM,
                name = "Nam trầm (Ấm áp)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                isAvailableNow = true,
                badge = "Miễn phí · Offline",
                pitch = if (hasDistinctMaleAndFemale) 0.80f else 0.72f,
                nativeVoiceKey = secondMaleVoice?.name,
            ),
            VoiceOption(
                id = PRESET_NU_TRE,
                name = "Nữ trẻ (Sáng, hoạt bát)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                isAvailableNow = true,
                badge = "Miễn phí · Offline",
                pitch = if (hasDistinctMaleAndFemale) 1.18f else 1.24f,
                nativeVoiceKey = secondFemaleVoice?.name,
            ),
            VoiceOption(
                id = PRESET_NAM_TRE,
                name = "Nam trẻ (Nhanh nhẹn)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                isAvailableNow = true,
                badge = "Miễn phí · Offline",
                pitch = if (hasDistinctMaleAndFemale) 1.10f else 0.96f,
                nativeVoiceKey = secondMaleVoice?.name,
            ),
            VoiceOption(
                id = PRESET_NU_TRAM,
                name = "Nữ trầm (Điềm đạm)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                isAvailableNow = true,
                badge = "Miễn phí · Offline",
                pitch = if (hasDistinctMaleAndFemale) 0.88f else 1.00f,
                nativeVoiceKey = bestFemaleVoice?.name,
            ),
            VoiceOption(
                id = PRESET_TRE_EM,
                name = "Trẻ em / Hoạt hình",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                isAvailableNow = true,
                badge = "Miễn phí · Offline",
                pitch = 1.38f,
                nativeVoiceKey = bestFemaleVoice?.name,
            ),
        )

        return characterPresets + rawSystemOptions
    }

    override fun previewVoice(
        voice: VoiceOption,
        sampleText: String,
        onSpeakingStateChanged: (Boolean) -> Unit,
        onError: ((String) -> Unit)?,
    ) {
        val engine = tts
        if (!isReady || engine == null) {
            onSpeakingStateChanged(false)
            onError?.invoke("Bộ đọc hệ thống Android TTS chưa sẵn sàng hoặc chưa cài giọng tiếng Việt.")
            return
        }
        activeCallback = onSpeakingStateChanged

        val cleanSample = TtsTextSanitizer.sanitizeForSpeech(sampleText).ifBlank { sampleText.trim() }
        mainHandler.post {
            runCatching {
                engine.stop()
                applyVoice(engine, voice, 1.0f)
                val utteranceId = "preview_${UUID.randomUUID()}"
                val speakResult = engine.speak(cleanSample, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                if (speakResult != TextToSpeech.SUCCESS) {
                    onSpeakingStateChanged(false)
                    onError?.invoke("Android TTS không phát được giọng ${voice.name} (mã lỗi $speakResult).")
                }
            }.onFailure { err ->
                onSpeakingStateChanged(false)
                onError?.invoke("Lỗi Android TTS: ${err.message ?: "không rõ"}.")
            }
        }
    }

    override fun stopPreview() {
        mainHandler.post {
            runCatching { tts?.stop() }
            activeCallback?.invoke(false)
        }
    }

    override suspend fun synthesizeToFile(
        text: String,
        voice: VoiceOption,
        speechRate: Float,
        outputFilePath: String,
    ): String = synthMutex.withLock {
        val ready = withTimeoutOrNull(5000L) { initDeferred.await() } == true
        val engine = tts
        if (!ready || !isReady || engine == null) {
            throw VietDubException.ExtractorFailed(
                "Bộ đọc giọng nói Android TTS chưa sẵn sàng trên thiết bị. Hãy kiểm tra cài đặt Text-to-Speech tiếng Việt."
            )
        }

        val cleanText = TtsTextSanitizer.sanitizeForSpeech(text)
        if (cleanText.isEmpty()) {
            return@withLock ""
        }

        val outFile = File(outputFilePath)
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()

        val utteranceId = "synth_${UUID.randomUUID()}"
        val doneDeferred = CompletableDeferred<Boolean>()
        pendingSyntheses[utteranceId] = doneDeferred

        val startResult = withContext(Dispatchers.Main) {
            runCatching {
                applyVoice(engine, voice, speechRate.coerceIn(0.5f, 6.0f))
                val params = Bundle().apply {
                    putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
                }
                engine.synthesizeToFile(cleanText, params, outFile, utteranceId)
            }.getOrDefault(TextToSpeech.ERROR)
        }

        if (startResult != TextToSpeech.SUCCESS) {
            pendingSyntheses.remove(utteranceId)
            throw VietDubException.ExtractorFailed(
                "Không thể tạo âm thanh TTS cho câu: \"${cleanText.take(40)}\"."
            )
        }

        val succeeded = withTimeoutOrNull(25_000L) { doneDeferred.await() } == true
        pendingSyntheses.remove(utteranceId)

        if (!succeeded || !outFile.exists() || outFile.length() <= 44L) {
            runCatching { outFile.delete() }
            return@withLock ""
        }

        outFile.absolutePath
    }

    private fun applyVoice(engine: TextToSpeech, voice: VoiceOption, speechRate: Float) {
        val targetKey = voice.nativeVoiceKey ?: voice.id
        if (lastAppliedVoiceKey != targetKey) {
            val native = voice.nativeVoiceKey?.let { cachedNativeVoices[it] }
                ?: cachedNativeVoices[voice.id]
            if (native != null) {
                engine.voice = native
            } else {
                engine.language = Locale("vi", "VN")
            }
            lastAppliedVoiceKey = targetKey
        }
        val clampedPitch = voice.pitch.coerceIn(0.65f, 1.50f)
        if (kotlin.math.abs(lastAppliedPitch - clampedPitch) > 0.005f) {
            engine.setPitch(clampedPitch)
            lastAppliedPitch = clampedPitch
        }
        if (kotlin.math.abs(lastAppliedSpeechRate - speechRate) > 0.005f) {
            engine.setSpeechRate(speechRate)
            lastAppliedSpeechRate = speechRate
        }
    }

    override fun release() {
        pendingSyntheses.values.forEach { it.complete(false) }
        pendingSyntheses.clear()
        mainHandler.post {
            runCatching {
                tts?.stop()
                tts?.shutdown()
            }
            tts = null
            isReady = false
            activeCallback = null
            lastAppliedVoiceKey = null
            lastAppliedSpeechRate = -1f
            lastAppliedPitch = -1f
        }
    }

    private enum class VoiceGender { MALE, FEMALE, UNKNOWN }

    private fun classifyGender(rawVoiceName: String): VoiceGender {
        val raw = rawVoiceName.lowercase(Locale.US)
        return when {
            // Google TTS tiếng Việt: vid/vif = Nam, gft/vic/vie = Nữ; Samsung: vnb = Nam, vna = Nữ
            raw.contains("-vid-") || raw.contains("-vif-") ||
                raw.contains("vnb") || raw.contains("male") || raw.contains("_nam") -> VoiceGender.MALE

            raw.contains("-gft-") || raw.contains("-vic-") || raw.contains("-vie-") ||
                raw.contains("vna") || raw.contains("female") || raw.contains("_nu") -> VoiceGender.FEMALE

            else -> VoiceGender.UNKNOWN
        }
    }

    private fun buildFriendlyVoiceName(index: Int, voice: Voice): String {
        val hint = when (classifyGender(voice.name)) {
            VoiceGender.MALE -> "Nam #${index + 1}"
            VoiceGender.FEMALE -> "Nữ #${index + 1}"
            VoiceGender.UNKNOWN -> "Gốc #${index + 1}"
        }
        val mode = if (voice.isNetworkConnectionRequired) "chất lượng cao" else "offline"
        return "Android · $hint ($mode)"
    }

    companion object {
        const val DEFAULT_ANDROID_VOICE_ID = "char_preset:nam_chuan"
        const val PRESET_NAM_CHUAN = "char_preset:nam_chuan"
        const val PRESET_NU_CHUAN = "char_preset:nu_chuan"
        const val PRESET_NAM_TRAM = "char_preset:nam_tram"
        const val PRESET_NU_TRE = "char_preset:nu_tre"
        const val PRESET_NAM_TRE = "char_preset:nam_tre"
        const val PRESET_NU_TRAM = "char_preset:nu_tram"
        const val PRESET_TRE_EM = "char_preset:tre_em"
    }
}
