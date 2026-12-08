package com.example.data.tts

import com.example.domain.model.VoiceOption
import com.example.domain.model.VoiceProviderType
import com.example.domain.provider.TtsProvider
import kotlinx.coroutines.CancellationException

/**
 * Kết hợp nhiều nguồn giọng đọc tiếng Việt miễn phí (Android TTS đa nhân vật offline + Google Dịch TTS online).
 * Nếu giọng online gặp lỗi mạng/giới hạn khi xuất MP4, tự động chuyển dự phòng sang giọng Android offline tương ứng.
 * Đảm bảo CancellationException luôn được ném tiếp khi người dùng hủy tiến trình.
 */
class CompositeTtsProvider(
    private val androidTtsProvider: AndroidSystemTtsProvider,
    private val googleTranslateTtsProvider: GoogleTranslateTtsProvider,
) : TtsProvider {

    override val id: String = "composite_free_tts"
    override val displayName: String = "Kho giọng miễn phí (Android đa nhân vật + Google trực tuyến)"
    override val requiresApiKey: Boolean = false

    @Volatile
    private var cachedFallbackAndroidVoice: VoiceOption? = null

    override suspend fun listVoices(): List<VoiceOption> {
        val androidVoices = androidTtsProvider.listVoices()
        val googleOnlineVoices = googleTranslateTtsProvider.listVoices()

        cachedFallbackAndroidVoice = androidVoices.firstOrNull {
            it.id == AndroidSystemTtsProvider.PRESET_NU_CHUAN
        } ?: androidVoices.firstOrNull { it.isAvailableNow }

        // Sắp xếp: 7 giọng nhân vật đa tông offline -> Google Dịch trực tuyến -> các giọng gốc riêng trên máy
        val presets = androidVoices.filter { it.id.startsWith("char_preset:") }
        val rawDevice = androidVoices.filterNot { it.id.startsWith("char_preset:") }
        return presets + googleOnlineVoices + rawDevice
    }

    override fun previewVoice(
        voice: VoiceOption,
        sampleText: String,
        onSpeakingStateChanged: (Boolean) -> Unit,
    ) {
        stopPreview()
        when (voice.providerType) {
            VoiceProviderType.GOOGLE_TRANSLATE_FREE_ONLINE -> {
                googleTranslateTtsProvider.previewVoice(voice, sampleText, onSpeakingStateChanged)
            }
            else -> {
                androidTtsProvider.previewVoice(voice, sampleText, onSpeakingStateChanged)
            }
        }
    }

    override fun stopPreview() {
        androidTtsProvider.stopPreview()
        googleTranslateTtsProvider.stopPreview()
    }

    override suspend fun synthesizeToFile(
        text: String,
        voice: VoiceOption,
        speechRate: Float,
        outputFilePath: String,
    ): String {
        if (voice.providerType == VoiceProviderType.GOOGLE_TRANSLATE_FREE_ONLINE) {
            try {
                return googleTranslateTtsProvider.synthesizeToFile(text, voice, speechRate, outputFilePath)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Dự phòng an toàn sang giọng nữ Android offline nếu rớt mạng/Google giới hạn tần suất
            }
            val fallbackVoice = cachedFallbackAndroidVoice ?: VoiceOption(
                id = AndroidSystemTtsProvider.PRESET_NU_CHUAN,
                name = "Nữ chuẩn (Dự phòng offline)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                isAvailableNow = true,
                badge = "Miễn phí · Offline",
                pitch = 1.0f,
            )
            return androidTtsProvider.synthesizeToFile(text, fallbackVoice, speechRate, outputFilePath)
        }

        return androidTtsProvider.synthesizeToFile(text, voice, speechRate, outputFilePath)
    }

    override fun release() {
        androidTtsProvider.release()
        googleTranslateTtsProvider.release()
    }
}
