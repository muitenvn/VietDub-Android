package com.example.data.tts

import com.example.domain.model.VoiceOption
import com.example.domain.model.VoiceProviderType
import com.example.domain.provider.TtsProvider
import kotlinx.coroutines.CancellationException

/**
 * Kho giọng đọc tiếng Việt miễn phí chất lượng cao, tốc độ tạo âm thanh nhanh:
 * - Ưu tiên các giọng Neural trực tuyến thật (Microsoft Edge Neural: Hoài My & Nam Minh đa sắc thái + Google Dịch chỉnh tốc độ).
 * - KHÔNG hiển thị danh sách giọng hệ thống Android gây rối và gây lỗi chọn giọng nữ nhưng máy phát nhầm giọng nam mặc định.
 * - Khi một nguồn trực tuyến gặp lỗi mạng tạm thời, tự động dự phòng chéo sang nguồn trực tuyến cùng giới tính (Edge <-> Google)
 *   trước khi dùng giọng offline của máy làm phương án cuối cùng khi mất mạng hoàn toàn.
 */
class CompositeTtsProvider(
    private val edgeNeuralTtsProvider: EdgeNeuralTtsProvider,
    private val googleTranslateTtsProvider: GoogleTranslateTtsProvider,
    private val androidTtsProvider: AndroidSystemTtsProvider,
) : TtsProvider {

    override val id: String = "composite_free_tts"
    override val displayName: String = "Kho giọng Neural miễn phí (Hoài My · Nam Minh · Google Dịch)"
    override val requiresApiKey: Boolean = false

    @Volatile
    private var cachedGoogleFemaleFallback: VoiceOption? = null

    @Volatile
    private var cachedEdgeFemaleFallback: VoiceOption? = null

    @Volatile
    private var cachedAndroidFallbackMale: VoiceOption? = null

    @Volatile
    private var cachedAndroidFallbackFemale: VoiceOption? = null

    override suspend fun listVoices(): List<VoiceOption> {
        val edgeVoices = edgeNeuralTtsProvider.listVoices()
        val googleOnlineVoices = googleTranslateTtsProvider.listVoices()

        cachedEdgeFemaleFallback = edgeVoices.firstOrNull {
            it.id == EdgeNeuralTtsProvider.VOICE_HOAIMY_CHUAN
        } ?: edgeVoices.firstOrNull()
        cachedGoogleFemaleFallback = googleOnlineVoices.firstOrNull {
            it.id == GoogleTranslateTtsProvider.VOICE_VI_FEMALE_ONLINE
        } ?: googleOnlineVoices.firstOrNull()

        // Chỉ chuẩn bị sẵn giọng Android ở chế độ nền cho tình huống mất mạng hoàn toàn, KHÔNG thêm vào danh sách chọn
        val androidBackupVoices = runCatching { androidTtsProvider.listVoices() }.getOrDefault(emptyList())
        cachedAndroidFallbackFemale = androidBackupVoices.firstOrNull {
            it.id == AndroidSystemTtsProvider.PRESET_NU_CHUAN
        } ?: androidBackupVoices.firstOrNull()
        cachedAndroidFallbackMale = androidBackupVoices.firstOrNull {
            it.id == AndroidSystemTtsProvider.PRESET_NAM_CHUAN
        } ?: androidBackupVoices.firstOrNull()

        return edgeVoices + googleOnlineVoices
    }

    override fun previewVoice(
        voice: VoiceOption,
        sampleText: String,
        onSpeakingStateChanged: (Boolean) -> Unit,
    ) {
        stopPreview()
        when (voice.providerType) {
            VoiceProviderType.FREE_ONLINE_EDGE_STAGE2 -> {
                edgeNeuralTtsProvider.previewVoice(voice, sampleText, onSpeakingStateChanged)
            }
            VoiceProviderType.GOOGLE_TRANSLATE_FREE_ONLINE -> {
                googleTranslateTtsProvider.previewVoice(voice, sampleText, onSpeakingStateChanged)
            }
            else -> {
                // Nếu vì dữ liệu cũ còn lưu ID giọng hệ thống -> chuyển mượt sang Hoài My / Nam Minh tương ứng
                val mappedEdge = mapLegacyVoiceToEdge(voice)
                edgeNeuralTtsProvider.previewVoice(mappedEdge, sampleText, onSpeakingStateChanged)
            }
        }
    }

    override fun stopPreview() {
        edgeNeuralTtsProvider.stopPreview()
        googleTranslateTtsProvider.stopPreview()
        androidTtsProvider.stopPreview()
    }

    override suspend fun synthesizeToFile(
        text: String,
        voice: VoiceOption,
        speechRate: Float,
        outputFilePath: String,
    ): String {
        val isFemaleVoice = isFemaleVoice(voice)

        when (voice.providerType) {
            VoiceProviderType.FREE_ONLINE_EDGE_STAGE2 -> {
                try {
                    return edgeNeuralTtsProvider.synthesizeToFile(text, voice, speechRate, outputFilePath)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    // Dự phòng chéo sang Google Dịch (nếu là giọng nữ, vẫn giữ đúng giọng nữ + chỉnh tốc độ SOLA)
                    if (isFemaleVoice) {
                        val googleFemale = cachedGoogleFemaleFallback ?: defaultGoogleFemaleVoice()
                        try {
                            return googleTranslateTtsProvider.synthesizeToFile(text, googleFemale, speechRate, outputFilePath)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            // Tiếp tục xuống phương án cuối cùng khi mất mạng hoàn toàn
                        }
                    }
                }
                return synthesizeOfflineEmergencyFallback(text, isFemaleVoice, speechRate, outputFilePath)
            }

            VoiceProviderType.GOOGLE_TRANSLATE_FREE_ONLINE -> {
                try {
                    return googleTranslateTtsProvider.synthesizeToFile(text, voice, speechRate, outputFilePath)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    // Dự phòng chéo sang Edge Neural Hoài My (giữ đúng giọng nữ, tốc độ rất cao)
                    val edgeFemale = cachedEdgeFemaleFallback ?: defaultEdgeFemaleVoice()
                    try {
                        return edgeNeuralTtsProvider.synthesizeToFile(text, edgeFemale, speechRate, outputFilePath)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        // Tiếp tục xuống phương án cuối cùng khi mất mạng hoàn toàn
                    }
                }
                return synthesizeOfflineEmergencyFallback(text, isFemale = true, speechRate = speechRate, outputFilePath = outputFilePath)
            }

            else -> {
                val mappedEdge = mapLegacyVoiceToEdge(voice)
                return synthesizeToFile(text, mappedEdge, speechRate, outputFilePath)
            }
        }
    }

    private suspend fun synthesizeOfflineEmergencyFallback(
        text: String,
        isFemale: Boolean,
        speechRate: Float,
        outputFilePath: String,
    ): String {
        val backup = if (isFemale) {
            cachedAndroidFallbackFemale ?: VoiceOption(
                id = AndroidSystemTtsProvider.PRESET_NU_CHUAN,
                name = "Nữ dự phòng offline",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                isAvailableNow = true,
                badge = "Dự phòng offline",
                pitch = 1.18f,
            )
        } else {
            cachedAndroidFallbackMale ?: VoiceOption(
                id = AndroidSystemTtsProvider.PRESET_NAM_CHUAN,
                name = "Nam dự phòng offline",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                isAvailableNow = true,
                badge = "Dự phòng offline",
                pitch = 0.92f,
            )
        }
        return androidTtsProvider.synthesizeToFile(text, backup, speechRate, outputFilePath)
    }

    private fun mapLegacyVoiceToEdge(legacy: VoiceOption): VoiceOption {
        val female = isFemaleVoice(legacy)
        return if (female) {
            cachedEdgeFemaleFallback ?: defaultEdgeFemaleVoice()
        } else {
            VoiceOption(
                id = EdgeNeuralTtsProvider.VOICE_NAMMINH_CHUAN,
                name = "Nam Minh · Nam chuẩn (Dẫn chuyện)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.FREE_ONLINE_EDGE_STAGE2,
                isAvailableNow = true,
                badge = "Edge Neural · Nhanh · Chỉnh tốc độ",
                pitch = 1.0f,
                nativeVoiceKey = "vi-VN-NamMinhNeural",
            )
        }
    }

    private fun isFemaleVoice(voice: VoiceOption): Boolean {
        val combined = "${voice.id} ${voice.name} ${voice.nativeVoiceKey.orEmpty()}".lowercase()
        return combined.contains("hoaimy") ||
            combined.contains("female") ||
            combined.contains("nữ") ||
            combined.contains("_nu") ||
            combined.contains("nu_") ||
            combined.contains("tre_em") ||
            combined.contains("trẻ em") ||
            combined.contains("bé nhỏ")
    }

    private fun defaultGoogleFemaleVoice() = VoiceOption(
        id = GoogleTranslateTtsProvider.VOICE_VI_FEMALE_ONLINE,
        name = "Google Dịch · Nữ chuẩn (Online)",
        languageTag = "vi-VN",
        providerType = VoiceProviderType.GOOGLE_TRANSLATE_FREE_ONLINE,
        isAvailableNow = true,
        badge = "Google Online · Chỉnh tốc độ",
        pitch = 1.0f,
    )

    private fun defaultEdgeFemaleVoice() = VoiceOption(
        id = EdgeNeuralTtsProvider.VOICE_HOAIMY_CHUAN,
        name = "Hoài My · Nữ chuẩn (Tự nhiên)",
        languageTag = "vi-VN",
        providerType = VoiceProviderType.FREE_ONLINE_EDGE_STAGE2,
        isAvailableNow = true,
        badge = "Edge Neural · Nhanh · Chỉnh tốc độ",
        pitch = 1.0f,
        nativeVoiceKey = "vi-VN-HoaiMyNeural",
    )

    override fun release() {
        edgeNeuralTtsProvider.release()
        googleTranslateTtsProvider.release()
        androidTtsProvider.release()
    }
}
