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

    private val previewGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    override suspend fun listVoices(): List<VoiceOption> {
        val edgeVoices = edgeNeuralTtsProvider.listVoices()
        val googleOnlineVoices = googleTranslateTtsProvider.listVoices()
        val androidVoices = runCatching { androidTtsProvider.listVoices() }.getOrDefault(emptyList())

        cachedEdgeFemaleFallback = edgeVoices.firstOrNull {
            it.id == EdgeNeuralTtsProvider.VOICE_HOAIMY_CHUAN
        } ?: edgeVoices.firstOrNull()
        cachedGoogleFemaleFallback = googleOnlineVoices.firstOrNull {
            it.id == GoogleTranslateTtsProvider.VOICE_VI_FEMALE_ONLINE
        } ?: googleOnlineVoices.firstOrNull()
        cachedAndroidFallbackFemale = androidVoices.firstOrNull {
            it.id == AndroidSystemTtsProvider.PRESET_NU_CHUAN
        } ?: androidVoices.firstOrNull()
        cachedAndroidFallbackMale = androidVoices.firstOrNull {
            it.id == AndroidSystemTtsProvider.PRESET_NAM_CHUAN
        } ?: androidVoices.firstOrNull()

        return edgeVoices + googleOnlineVoices + androidVoices
    }

    override fun previewVoice(
        voice: VoiceOption,
        sampleText: String,
        onSpeakingStateChanged: (Boolean) -> Unit,
        onError: ((String) -> Unit)?,
    ) {
        val gen = previewGeneration.incrementAndGet()
        stopAllProviders()

        when (voice.providerType) {
            VoiceProviderType.FREE_ONLINE_EDGE_STAGE2 -> {
                edgeNeuralTtsProvider.previewVoice(
                    voice = voice,
                    sampleText = sampleText,
                    onSpeakingStateChanged = { speaking ->
                        if (previewGeneration.get() == gen) onSpeakingStateChanged(speaking)
                    },
                    onError = { errMsg ->
                        if (previewGeneration.get() != gen) return@previewVoice
                        // Tự chuyển sang giọng dự phòng nghe được ngay và báo rõ nguyên nhân thật
                        val isFemale = isFemaleVoice(voice)
                        if (isFemale) {
                            val googleFallback = cachedGoogleFemaleFallback ?: defaultGoogleFemaleVoice()
                            onError?.invoke("Edge Neural lỗi ($errMsg). Đang phát tạm giọng dự phòng Google Dịch.")
                            googleTranslateTtsProvider.previewVoice(
                                voice = googleFallback,
                                sampleText = sampleText,
                                onSpeakingStateChanged = { speaking ->
                                    if (previewGeneration.get() == gen) onSpeakingStateChanged(speaking)
                                },
                                onError = { googleErr ->
                                    if (previewGeneration.get() != gen) return@previewVoice
                                    val offlineFallback = cachedAndroidFallbackFemale ?: defaultAndroidFallback(isFemale = true)
                                    onError?.invoke("Edge & Google đều lỗi ($googleErr). Đang phát tạm giọng hệ thống.")
                                    androidTtsProvider.previewVoice(
                                        voice = offlineFallback,
                                        sampleText = sampleText,
                                        onSpeakingStateChanged = { speaking ->
                                            if (previewGeneration.get() == gen) onSpeakingStateChanged(speaking)
                                        },
                                        onError = { sysErr ->
                                            if (previewGeneration.get() == gen) onError?.invoke(sysErr)
                                        },
                                    )
                                },
                            )
                        } else {
                            val offlineFallback = cachedAndroidFallbackMale ?: defaultAndroidFallback(isFemale = false)
                            onError?.invoke("Edge Neural lỗi ($errMsg). Đang phát tạm giọng Nam của máy.")
                            androidTtsProvider.previewVoice(
                                voice = offlineFallback,
                                sampleText = sampleText,
                                onSpeakingStateChanged = { speaking ->
                                    if (previewGeneration.get() == gen) onSpeakingStateChanged(speaking)
                                },
                                onError = { sysErr ->
                                    if (previewGeneration.get() == gen) onError?.invoke(sysErr)
                                },
                            )
                        }
                    },
                )
            }
            VoiceProviderType.GOOGLE_TRANSLATE_FREE_ONLINE -> {
                googleTranslateTtsProvider.previewVoice(
                    voice = voice,
                    sampleText = sampleText,
                    onSpeakingStateChanged = { speaking ->
                        if (previewGeneration.get() == gen) onSpeakingStateChanged(speaking)
                    },
                    onError = { errMsg ->
                        if (previewGeneration.get() != gen) return@previewVoice
                        val offlineFallback = cachedAndroidFallbackFemale ?: defaultAndroidFallback(isFemale = true)
                        onError?.invoke("Google Dịch TTS lỗi ($errMsg). Đang phát tạm giọng hệ thống.")
                        androidTtsProvider.previewVoice(
                            voice = offlineFallback,
                            sampleText = sampleText,
                            onSpeakingStateChanged = { speaking ->
                                if (previewGeneration.get() == gen) onSpeakingStateChanged(speaking)
                            },
                            onError = { sysErr ->
                                if (previewGeneration.get() == gen) onError?.invoke(sysErr)
                            },
                        )
                    },
                )
            }
            VoiceProviderType.ANDROID_SYSTEM_TTS -> {
                androidTtsProvider.previewVoice(
                    voice = voice,
                    sampleText = sampleText,
                    onSpeakingStateChanged = { speaking ->
                        if (previewGeneration.get() == gen) onSpeakingStateChanged(speaking)
                    },
                    onError = { sysErr ->
                        if (previewGeneration.get() == gen) onError?.invoke(sysErr)
                    },
                )
            }
            else -> {
                val mappedEdge = mapLegacyVoiceToEdge(voice)
                edgeNeuralTtsProvider.previewVoice(
                    voice = mappedEdge,
                    sampleText = sampleText,
                    onSpeakingStateChanged = { speaking ->
                        if (previewGeneration.get() == gen) onSpeakingStateChanged(speaking)
                    },
                    onError = { errMsg ->
                        if (previewGeneration.get() == gen) onError?.invoke(errMsg)
                    },
                )
            }
        }
    }

    private fun stopAllProviders() {
        edgeNeuralTtsProvider.stopPreview()
        googleTranslateTtsProvider.stopPreview()
        androidTtsProvider.stopPreview()
    }

    override fun stopPreview() {
        previewGeneration.incrementAndGet()
        stopAllProviders()
    }

    private fun defaultAndroidFallback(isFemale: Boolean): VoiceOption {
        return if (isFemale) {
            VoiceOption(
                id = AndroidSystemTtsProvider.PRESET_NU_CHUAN,
                name = "Nữ chuẩn (Offline)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                isAvailableNow = true,
                badge = "Miễn phí · Offline",
                pitch = 1.12f,
            )
        } else {
            VoiceOption(
                id = AndroidSystemTtsProvider.PRESET_NAM_CHUAN,
                name = "Nam chuẩn (Offline)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.ANDROID_SYSTEM_TTS,
                isAvailableNow = true,
                badge = "Miễn phí · Offline",
                pitch = 0.88f,
            )
        }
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
                    // Dự phòng chéo sang Google Dịch (giữ đúng giọng nữ + chỉnh tốc độ SOLA)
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

            VoiceProviderType.ANDROID_SYSTEM_TTS -> {
                return androidTtsProvider.synthesizeToFile(text, voice, speechRate, outputFilePath)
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
