package com.example.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.data.media.AndroidNativeMediaMuxer
import com.example.data.media.AudioSpeechAlignmentHelper
import com.example.data.media.CueTimingWindow
import com.example.data.media.VideoDubbingExporter
import com.example.data.storage.ExternalDictionaryRepository
import com.example.data.storage.SettingsRepository
import com.example.data.storage.SrtFileExporter
import com.example.data.update.AppUpdateChecker
import com.example.data.update.UpdateCheckResult
import com.example.data.subtitle.CompositeSubtitleExtractor
import com.example.data.subtitle.SrtVttParser
import com.example.data.subtitle.YouTubeInnerTubeExtractor
import com.example.data.subtitle.YoutubeDlSubtitleExtractor
import com.example.data.translation.FreeGoogleTranslationProvider
import com.example.data.translation.GoogleMlKitOfflineTranslator
import com.example.data.translation.MultiEngineTranslationProvider
import com.example.data.translation.TranslationRuntimeConfig
import com.example.data.tts.AndroidSystemTtsProvider
import com.example.data.tts.CompositeTtsProvider
import com.example.data.tts.EdgeNeuralTtsProvider
import com.example.data.tts.GoogleTranslateTtsProvider
import com.example.data.tts.Mp3ToWavDecoder
import com.example.data.tts.SpeakerDetector
import com.example.data.tts.TtsTextSanitizer
import com.example.domain.model.CharacterRole
import com.example.domain.model.DubbedAudioSegment
import com.example.domain.model.DubbingOutputMode
import com.example.domain.model.InputSourceTab
import com.example.domain.model.OnlineDictionaryPack
import com.example.domain.model.ResultDisplayMode
import com.example.domain.model.SrtExportMode
import com.example.domain.model.SubtitleCue
import com.example.domain.model.TranslationMode
import com.example.domain.model.VideoMetadata
import com.example.domain.model.VietDubException
import com.example.domain.model.VoiceOption
import com.example.domain.model.VoiceProviderType
import com.example.domain.provider.MediaMuxer
import com.example.domain.provider.PendingOfflineSttProvider
import com.example.domain.provider.SpeechToTextProvider
import com.example.domain.provider.SubtitleExtractor
import com.example.domain.provider.TranslationProvider
import com.example.domain.provider.TtsProvider
import com.example.ui.state.AppTab
import com.example.ui.state.AppUpdateUiState
import com.example.ui.state.JobErrorKind
import com.example.ui.state.LiveDubUiState
import com.example.ui.state.ProcessingStep
import com.example.ui.state.ProcessingUiState
import com.example.ui.state.ResultUiState
import com.example.ui.state.VietDubUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

class VietDubViewModel(
    private val subtitleExtractor: SubtitleExtractor,
    private val speechToTextProvider: SpeechToTextProvider,
    private val translationProvider: TranslationProvider,
    private val ttsProvider: TtsProvider,
    private val mediaMuxer: MediaMuxer,
    private val settingsRepository: SettingsRepository,
    private val externalDictionaryRepository: ExternalDictionaryRepository,
    private val mlKitOfflineTranslator: GoogleMlKitOfflineTranslator,
    private val srtFileExporter: SrtFileExporter,
    private val videoDubbingExporter: VideoDubbingExporter,
    private val appUpdateChecker: AppUpdateChecker,
    private val cacheRootDir: File,
    private val appContext: Context? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        VietDubUiState(
            appUpdate = AppUpdateUiState(
                currentVersionLabel = AppUpdateChecker.formatCurrentVersionLabel(
                    versionName = BuildConfig.VERSION_NAME,
                    buildNumber = BuildConfig.APP_BUILD_NUMBER,
                ),
            )
        )
    )
    val uiState: StateFlow<VietDubUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null
    private var mp4DubbingJob: Job? = null
    private var liveDubJob: Job? = null
    private var updateCheckJob: Job? = null
    private var hasTriggeredStartupUpdateCheck: Boolean = false
    private var hasInitializedDubbingMode: Boolean = false
    private var pendingDubbedMp4File: File? = null
    private var activeDubbingWorkDir: File? = null
    private var cachedSourceVideoUrl: String? = null
    private var cachedSourceVideoFile: File? = null
    private var activeLiveDubCacheDir: File? = null

    init {
        observeSettings()
        observeExternalDictionary()
        refreshOfflineGoogleModels()
        loadAvailableVoices()
    }

    private fun observeSettings() {
        viewModelScope.launch {
            settingsRepository.settingsFlow.collect { saved ->
                val applyInitialDubMode = !hasInitializedDubbingMode
                hasInitializedDubbingMode = true
                _uiState.update { state ->
                    state.copy(
                        settings = saved,
                        result = state.result.copy(
                            exportMode = saved.defaultExportMode,
                            dubbingOutputMode = if (applyInitialDubMode) {
                                saved.defaultDubbingOutputMode
                            } else {
                                state.result.dubbingOutputMode
                            },
                        ),
                    )
                }
                if (!hasTriggeredStartupUpdateCheck) {
                    hasTriggeredStartupUpdateCheck = true
                    if (saved.autoCheckUpdates) {
                        checkForUpdates(userInitiated = false)
                    }
                }
            }
        }
    }

    private fun observeExternalDictionary() {
        viewModelScope.launch {
            externalDictionaryRepository.loadSavedDictionary()
            externalDictionaryRepository.stats.collect { stats ->
                _uiState.update { it.copy(dictionaryStats = stats) }
            }
        }
    }

    private fun loadAvailableVoices() {
        viewModelScope.launch {
            val voices = ttsProvider.listVoices()
            var migratedVoiceId: String? = null
            _uiState.update { state ->
                val currentSelected = state.settings.selectedVoiceId
                val validSelected = voices.firstOrNull { it.id == currentSelected && it.isAvailableNow }
                    ?: voices.firstOrNull { it.id == EdgeNeuralTtsProvider.DEFAULT_EDGE_VOICE_ID && it.isAvailableNow }
                    ?: voices.firstOrNull { it.isAvailableNow }
                    ?: voices.firstOrNull()
                if (validSelected != null && validSelected.id != currentSelected) {
                    migratedVoiceId = validSelected.id
                }
                state.copy(
                    availableVoices = voices,
                    settings = if (validSelected != null && validSelected.id != currentSelected) {
                        state.settings.copy(selectedVoiceId = validSelected.id)
                    } else {
                        state.settings
                    }
                )
            }
            migratedVoiceId?.let { settingsRepository.setSelectedVoiceId(it) }
        }
    }

    fun selectTab(tab: AppTab) {
        _uiState.update { it.copy(currentTab = tab) }
    }

    fun selectInputTab(inputTab: InputSourceTab) {
        _uiState.update { it.copy(inputTab = inputTab) }
    }

    fun onUrlChanged(value: String) {
        val platform = YouTubeInnerTubeExtractor.detectPlatformLabel(value)
        _uiState.update {
            it.copy(
                urlInput = value,
                detectedPlatform = platform,
                sharedLinkBanner = if (value.isBlank()) null else it.sharedLinkBanner,
            )
        }
    }

    fun onIncomingSharedText(sharedText: String) {
        val extractedUrl = YouTubeInnerTubeExtractor.extractFirstUrl(sharedText) ?: sharedText.trim()
        if (extractedUrl.isBlank()) return
        val platform = YouTubeInnerTubeExtractor.detectPlatformLabel(extractedUrl)
        _uiState.update {
            it.copy(
                currentTab = AppTab.HOME,
                inputTab = InputSourceTab.VIDEO_LINK,
                urlInput = extractedUrl,
                detectedPlatform = platform,
                sharedLinkBanner = if (platform.isNotBlank()) {
                    "Đã nhận liên kết $platform từ menu Chia sẻ Android."
                } else {
                    "Đã nhận liên kết từ ứng dụng khác. Kiểm tra rồi bấm Dịch ngay."
                },
            )
        }
    }

    fun dismissSharedLinkBanner() {
        _uiState.update { it.copy(sharedLinkBanner = null) }
    }

    fun onManualTranscriptChanged(text: String) {
        _uiState.update {
            it.copy(
                manualTranscriptInput = text,
                importedFileName = if (text.isBlank()) null else it.importedFileName,
            )
        }
    }

    fun importSubtitleFile(uri: Uri) {
        viewModelScope.launch {
            try {
                val imported = srtFileExporter.readSubtitleFile(uri)
                _uiState.update {
                    it.copy(
                        inputTab = InputSourceTab.MANUAL_OR_FILE,
                        manualTranscriptInput = imported.content,
                        importedFileName = imported.displayName,
                        snackbarMessage = "Đã nạp tệp ${imported.displayName}. Bấm Dịch để tiếp tục.",
                    )
                }
            } catch (e: VietDubException) {
                _uiState.update { it.copy(snackbarMessage = e.userMessage) }
            }
        }
    }

    fun setSourceLang(langCode: String) {
        viewModelScope.launch { settingsRepository.setSourceLang(langCode) }
    }

    fun setTargetLang(langCode: String) {
        viewModelScope.launch { settingsRepository.setTargetLang(langCode) }
    }

    fun selectVoice(voice: VoiceOption) {
        if (!voice.isAvailableNow) {
            _uiState.update {
                it.copy(
                    snackbarMessage = "${voice.name} thuộc Giai đoạn 2. Hiện bạn có thể dùng giọng hệ thống Android miễn phí."
                )
            }
            return
        }
        viewModelScope.launch { settingsRepository.setSelectedVoiceId(voice.id) }
    }

    fun setDefaultExportMode(mode: SrtExportMode) {
        viewModelScope.launch { settingsRepository.setDefaultExportMode(mode) }
    }

    fun setDefaultDubbingOutputMode(mode: DubbingOutputMode) {
        viewModelScope.launch {
            settingsRepository.setDefaultDubbingOutputMode(mode)
            _uiState.update { state ->
                state.copy(
                    result = if (state.result.isDubbingMp4 || state.result.liveDub.isActive) {
                        state.result
                    } else {
                        state.result.copy(dubbingOutputMode = mode)
                    },
                    snackbarMessage = "Đã đặt chế độ mặc định: ${mode.label}",
                )
            }
        }
    }

    fun setPreferYoutubeDlForYouTube(prefer: Boolean) {
        viewModelScope.launch { settingsRepository.setPreferYoutubeDlForYouTube(prefer) }
    }

    fun setTranslationMode(mode: TranslationMode) {
        viewModelScope.launch { settingsRepository.setTranslationMode(mode) }
    }

    fun setTranslationEngineEnabled(engineId: String, enabled: Boolean) {
        val current = _uiState.value.settings.enabledTranslationEngines
        if (!enabled && current.size <= 1 && engineId in current) {
            _uiState.update {
                it.copy(snackbarMessage = "Cần giữ ít nhất 1 API hoạt động. Muốn dịch không cần API hãy chọn chế độ Từ điển ngoài.")
            }
            return
        }
        viewModelScope.launch { settingsRepository.setTranslationEngineEnabled(engineId, enabled) }
    }

    fun setUseDictionaryBeforeApi(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setUseDictionaryBeforeApi(enabled) }
    }

    fun setCustomLibreTranslateUrl(url: String) {
        viewModelScope.launch {
            settingsRepository.setCustomLibreTranslateUrl(url)
            val trimmed = url.trim()
            _uiState.update {
                it.copy(
                    snackbarMessage = if (trimmed.isEmpty()) {
                        "Đã xóa URL máy chủ LibreTranslate tùy chọn."
                    } else {
                        "Đã lưu máy chủ LibreTranslate tùy chọn."
                    }
                )
            }
        }
    }

    fun importExternalDictionaryFile(uri: Uri, append: Boolean = false) {
        viewModelScope.launch {
            try {
                val stats = externalDictionaryRepository.importFromUri(uri, append = append)
                _uiState.update {
                    it.copy(
                        snackbarMessage = if (append) {
                            "Đã gộp thêm từ điển! Tổng hiện có ${stats.entryCount} mục."
                        } else {
                            "Đã nạp từ điển ${stats.sourceName ?: ""} (${stats.entryCount} mục)."
                        }
                    )
                }
            } catch (e: VietDubException) {
                _uiState.update { it.copy(snackbarMessage = e.userMessage) }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(snackbarMessage = "Lỗi nạp từ điển: ${e.message ?: "Không đọc được tệp."}")
                }
            }
        }
    }

    fun importExternalDictionaryText(rawText: String, append: Boolean = true) {
        viewModelScope.launch {
            try {
                val stats = externalDictionaryRepository.importFromRawText(
                    rawText = rawText,
                    sourceLabel = "Danh sách dán tay",
                    append = append,
                )
                _uiState.update {
                    it.copy(
                        snackbarMessage = "Đã lưu từ điển ngoài (tổng ${stats.entryCount} mục)."
                    )
                }
            } catch (e: VietDubException) {
                _uiState.update { it.copy(snackbarMessage = e.userMessage) }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(snackbarMessage = "Lỗi nạp từ điển: ${e.message ?: "Định dạng không hợp lệ."}")
                }
            }
        }
    }

    fun clearExternalDictionary() {
        viewModelScope.launch {
            externalDictionaryRepository.clearDictionary()
            _uiState.update { it.copy(snackbarMessage = "Đã xóa toàn bộ từ điển đã lưu trên máy.") }
        }
    }

    fun restoreBuiltinDictionary() {
        viewModelScope.launch {
            try {
                val stats = externalDictionaryRepository.restoreBuiltinDictionary()
                _uiState.update {
                    it.copy(snackbarMessage = "Đã khôi phục từ điển mặc định của VietDub (${stats.entryCount} mục).")
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(snackbarMessage = "Không khôi phục được từ điển mặc định: ${e.message ?: ""}")
                }
            }
        }
    }

    fun downloadOnlineDictionaryPack(pack: OnlineDictionaryPack, append: Boolean = true) {
        if (_uiState.value.dictionaryStats.isDownloading) return
        viewModelScope.launch {
            try {
                val stats = externalDictionaryRepository.downloadOnlinePack(pack = pack, append = append)
                _uiState.update {
                    it.copy(
                        snackbarMessage = "Đã tải xong ${pack.title}! Từ điển của app hiện có ${stats.entryCount} mục."
                    )
                }
            } catch (e: VietDubException) {
                _uiState.update { it.copy(snackbarMessage = e.userMessage) }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(snackbarMessage = "Lỗi tải từ điển online: ${e.message ?: "Kiểm tra lại kết nối mạng."}")
                }
            }
        }
    }

    fun refreshOfflineGoogleModels() {
        viewModelScope.launch {
            val codes = mlKitOfflineTranslator.listDownloadedLanguageCodes()
            _uiState.update { s ->
                s.copy(offlineGoogleModel = s.offlineGoogleModel.copy(downloadedLangCodes = codes))
            }
        }
    }

    fun downloadOfflineGoogleModelsForCurrentPair() {
        if (_uiState.value.offlineGoogleModel.isDownloading) return
        val settings = _uiState.value.settings
        // Nếu đang để nguồn "auto", tải sẵn Anh → Đích (cặp phổ biến nhất) để dùng ngay không giới hạn
        val effectiveSrc = if (settings.sourceLang == "auto") "en" else settings.sourceLang
        val target = settings.targetLang

        viewModelScope.launch {
            _uiState.update { s ->
                s.copy(
                    offlineGoogleModel = s.offlineGoogleModel.copy(
                        isDownloading = true,
                        statusMessage = "Đang chuẩn bị tải gói Google Dịch Offline...",
                    )
                )
            }
            try {
                mlKitOfflineTranslator.downloadLanguagePair(
                    sourceLangCode = effectiveSrc,
                    targetLangCode = target,
                    onStatus = { msg ->
                        _uiState.update { s ->
                            s.copy(offlineGoogleModel = s.offlineGoogleModel.copy(statusMessage = msg))
                        }
                    }
                )
                val updatedCodes = mlKitOfflineTranslator.listDownloadedLanguageCodes()
                _uiState.update { s ->
                    s.copy(
                        offlineGoogleModel = s.offlineGoogleModel.copy(
                            downloadedLangCodes = updatedCodes,
                            isDownloading = false,
                            statusMessage = null,
                        ),
                        snackbarMessage = "Đã tải xong gói Google Dịch Offline (${effectiveSrc.uppercase()} → ${target.uppercase()}). Từ giờ dịch không giới hạn 429!",
                    )
                }
            } catch (e: VietDubException) {
                _uiState.update { s ->
                    s.copy(
                        offlineGoogleModel = s.offlineGoogleModel.copy(isDownloading = false, statusMessage = null),
                        snackbarMessage = e.userMessage,
                    )
                }
            } catch (e: Exception) {
                _uiState.update { s ->
                    s.copy(
                        offlineGoogleModel = s.offlineGoogleModel.copy(isDownloading = false, statusMessage = null),
                        snackbarMessage = "Không tải được gói Google Offline: ${e.message ?: "Kiểm tra lại mạng."}",
                    )
                }
            }
        }
    }

    fun deleteOfflineGoogleModel(langCode: String) {
        viewModelScope.launch {
            mlKitOfflineTranslator.deleteLanguageModel(langCode)
            val updatedCodes = mlKitOfflineTranslator.listDownloadedLanguageCodes()
            _uiState.update { s ->
                s.copy(
                    offlineGoogleModel = s.offlineGoogleModel.copy(downloadedLangCodes = updatedCodes),
                    snackbarMessage = "Đã xóa gói Google Offline (${langCode.uppercase()}) khỏi máy.",
                )
            }
        }
    }

    fun toggleVoicePreview() {
        val state = _uiState.value
        if (state.isPreviewingVoice) {
            ttsProvider.stopPreview()
            _uiState.update { it.copy(isPreviewingVoice = false, previewingVoiceId = null) }
            return
        }
        val selectedVoice = state.availableVoices.firstOrNull {
            it.id == state.settings.selectedVoiceId && it.isAvailableNow
        } ?: state.availableVoices.firstOrNull { it.isAvailableNow }

        if (selectedVoice == null) {
            _uiState.update {
                it.copy(snackbarMessage = "Máy chưa có giọng đọc tiếng Việt. Hãy kiểm tra cài đặt Text-to-Speech trên máy.")
            }
            return
        }

        previewSpecificVoice(selectedVoice)
    }

    fun previewSpecificVoice(voice: VoiceOption) {
        val state = _uiState.value
        if (state.isPreviewingVoice && state.previewingVoiceId == voice.id) {
            ttsProvider.stopPreview()
            _uiState.update { it.copy(isPreviewingVoice = false, previewingVoiceId = null) }
            return
        }
        if (!voice.isAvailableNow) {
            val msg = "Giọng ${voice.name} chưa sẵn sàng trên thiết bị này."
            _uiState.update { it.copy(previewErrorMessage = msg, snackbarMessage = msg) }
            return
        }
        val sample = "Xin chào! Đây là giọng ${voice.name.substringBefore(" (")} trên VietDub."
        _uiState.update {
            it.copy(
                isPreviewingVoice = true,
                previewingVoiceId = voice.id,
                previewErrorMessage = null,
            )
        }
        ttsProvider.previewVoice(
            voice = voice,
            sampleText = sample,
            onSpeakingStateChanged = { speaking ->
                _uiState.update { cur ->
                    if (!speaking && cur.previewingVoiceId == voice.id) {
                        cur.copy(isPreviewingVoice = false, previewingVoiceId = null)
                    } else if (speaking) {
                        cur.copy(isPreviewingVoice = true, previewingVoiceId = voice.id)
                    } else {
                        cur
                    }
                }
            },
            onError = { errMsg ->
                _uiState.update { cur ->
                    cur.copy(
                        previewErrorMessage = errMsg,
                        snackbarMessage = errMsg,
                    )
                }
            },
        )
    }

    fun addCharacterRole() {
        _uiState.update { state ->
            val currentRoles = state.result.characters
            if (currentRoles.size >= SpeakerDetector.MAX_CHARACTERS) {
                return@update state.copy(
                    snackbarMessage = "Tối đa ${SpeakerDetector.MAX_CHARACTERS} nhân vật cho mỗi video."
                )
            }
            val nextIdx = currentRoles.size
            val usedVoices = currentRoles.map { it.voiceId }.toSet()
            val fallbackVoiceId = state.settings.selectedVoiceId
            val nextVoiceId = SpeakerDetector.pickDistinctVoiceId(
                roleIndex = nextIdx,
                availableVoices = state.availableVoices,
                usedVoiceIds = usedVoices,
                fallbackVoiceId = fallbackVoiceId,
            )
            var candidateNum = nextIdx + 1
            val existingIds = currentRoles.map { it.id }.toSet()
            while ("char_$candidateNum" in existingIds) {
                candidateNum++
            }
            val newRole = CharacterRole(
                id = "char_$candidateNum",
                name = "Nhân vật $candidateNum",
                voiceId = nextVoiceId,
                colorIndex = nextIdx % SpeakerDetector.MAX_CHARACTERS,
            )
            state.copy(
                result = state.result.copy(characters = currentRoles + newRole),
                snackbarMessage = "Đã thêm ${newRole.name} với giọng riêng. Bấm vào thẻ tên trên từng câu để đổi vai.",
            )
        }
    }

    fun removeCharacterRole(roleId: String) {
        _uiState.update { state ->
            val currentRoles = state.result.characters
            if (currentRoles.size <= 1) return@update state
            val remaining = currentRoles.filterNot { it.id == roleId }
            val fallbackRoleId = remaining.first().id
            val updatedCues = state.result.cues.map { cue ->
                if (cue.speakerId == roleId) cue.copy(speakerId = fallbackRoleId) else cue
            }
            state.copy(
                result = state.result.copy(
                    characters = remaining,
                    cues = updatedCues,
                )
            )
        }
    }

    fun setCharacterVoice(roleId: String, voiceId: String) {
        _uiState.update { state ->
            val updatedRoles = state.result.characters.map { role ->
                if (role.id == roleId) role.copy(voiceId = voiceId) else role
            }
            state.copy(result = state.result.copy(characters = updatedRoles))
        }
    }

    fun cycleCueSpeaker(cueIndex: Int) {
        _uiState.update { state ->
            var roles = state.result.characters
            if (roles.isEmpty()) {
                roles = listOf(
                    CharacterRole(
                        id = SubtitleCue.DEFAULT_SPEAKER_ID,
                        name = "Nhân vật 1",
                        voiceId = state.settings.selectedVoiceId,
                        colorIndex = 0,
                    )
                )
            }
            // Nếu mới có 1 nhân vật và người dùng bấm đổi vai trên câu thoại -> tự tạo nhanh Nhân vật 2 với giọng khác
            if (roles.size == 1) {
                val role1 = roles.first()
                val voice2 = SpeakerDetector.pickDistinctVoiceId(
                    roleIndex = 1,
                    availableVoices = state.availableVoices,
                    usedVoiceIds = setOf(role1.voiceId),
                    fallbackVoiceId = role1.voiceId,
                )
                roles = roles + CharacterRole(
                    id = "char_2",
                    name = "Nhân vật 2",
                    voiceId = voice2,
                    colorIndex = 1,
                )
            }
            val updatedCues = state.result.cues.map { cue ->
                if (cue.index == cueIndex) {
                    val curPos = roles.indexOfFirst { it.id == cue.speakerId }
                    val nextRole = roles[(curPos + 1) % roles.size]
                    cue.copy(speakerId = nextRole.id)
                } else {
                    cue
                }
            }
            state.copy(
                result = state.result.copy(
                    characters = roles,
                    cues = updatedCues,
                )
            )
        }
    }

    fun autoSplitDialogueAlternating() {
        _uiState.update { state ->
            if (state.result.cues.isEmpty()) return@update state
            var roles = state.result.characters
            if (roles.size < 2) {
                val firstVoice = roles.firstOrNull()?.voiceId ?: state.settings.selectedVoiceId
                val secondVoice = SpeakerDetector.pickDistinctVoiceId(
                    roleIndex = 1,
                    availableVoices = state.availableVoices,
                    usedVoiceIds = setOf(firstVoice),
                    fallbackVoiceId = firstVoice,
                )
                roles = listOf(
                    roles.firstOrNull() ?: CharacterRole("char_1", "Nhân vật 1", firstVoice, 0),
                    CharacterRole("char_2", "Nhân vật 2", secondVoice, 1),
                )
            }
            val updatedCues = SpeakerDetector.distributeCuesAcrossRoles(state.result.cues, roles)
            state.copy(
                result = state.result.copy(
                    characters = roles,
                    cues = updatedCues,
                ),
                snackbarMessage = "Đã chia đều ${updatedCues.size} câu cho ${roles.size} nhân vật.",
            )
        }
    }

    fun unifyToSingleCharacter() {
        _uiState.update { state ->
            if (state.result.cues.isEmpty()) return@update state
            val primary = state.result.characters.firstOrNull()?.copy(
                id = SubtitleCue.DEFAULT_SPEAKER_ID,
                colorIndex = 0,
            ) ?: CharacterRole(
                id = SubtitleCue.DEFAULT_SPEAKER_ID,
                name = "Nhân vật 1",
                voiceId = state.settings.selectedVoiceId,
                colorIndex = 0,
            )
            val updatedCues = state.result.cues.map { it.copy(speakerId = primary.id) }
            state.copy(
                result = state.result.copy(
                    characters = listOf(primary),
                    cues = updatedCues,
                ),
                snackbarMessage = "Đã gộp toàn bộ ${updatedCues.size} câu về 1 giọng thống nhất (${primary.name}).",
            )
        }
    }

    fun startTranslationJob() {
        val state = _uiState.value
        when (state.inputTab) {
            InputSourceTab.VIDEO_LINK -> startLinkPipeline(state.urlInput)
            InputSourceTab.MANUAL_OR_FILE -> startManualPipeline(state.manualTranscriptInput, state.importedFileName)
        }
    }

    fun retryLastJob() {
        startTranslationJob()
    }

    fun switchToManualFallback() {
        _uiState.update {
            it.copy(
                currentTab = AppTab.HOME,
                inputTab = InputSourceTab.MANUAL_OR_FILE,
            )
        }
    }

    fun cancelActiveJob() {
        if (!_uiState.value.processing.isRunning) return
        subtitleExtractor.cancelActive()
        cancelTranslationActive()
        activeJob?.cancel()
        activeJob = null
        _uiState.update { state ->
            state.copy(
                processing = state.processing.copy(
                    isRunning = false,
                    errorKind = JobErrorKind.CANCELLED,
                    errorTitle = "Đã hủy tiến trình",
                    errorMessage = "Bạn đã dừng xử lý ngang chừng. Không có dữ liệu nào bị lưu dở dang.",
                )
            )
        }
    }

    private fun startLinkPipeline(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(snackbarMessage = "Vui lòng dán liên kết video trước khi bắt đầu.") }
            return
        }

        cancelPreviousQuietly()
        val settings = _uiState.value.settings
        val cleanUrl = YouTubeInnerTubeExtractor.extractFirstUrl(trimmed)
        if (cachedSourceVideoUrl != null && cachedSourceVideoUrl != (cleanUrl ?: trimmed)) {
            clearCachedSourceVideo()
        }

        _uiState.update { state ->
            state.copy(
                currentTab = AppTab.PROCESSING,
                processing = ProcessingUiState(
                    isRunning = true,
                    currentStep = ProcessingStep.EXTRACT_SUBTITLES,
                    completedSteps = emptySet(),
                    statusMessage = "Đang kiểm tra liên kết và kết nối mạng điện thoại...",
                    activeExtractorLabel = subtitleExtractor.displayName,
                    sourceSummary = cleanUrl ?: trimmed,
                    translatedCount = 0,
                    totalCount = 0,
                )
            )
        }

        activeJob = viewModelScope.launch {
            try {
                val extracted = subtitleExtractor.extract(
                    url = trimmed,
                    preferredSourceLang = settings.sourceLang,
                    onStatus = { msg ->
                        _uiState.update { s ->
                            s.copy(processing = s.processing.copy(statusMessage = msg))
                        }
                    }
                )

                val filteredSpeechCues = extracted.cues
                    .filterNot { TtsTextSanitizer.isPureAmbientOrNonSpeech(it.originalText) }
                    .mapIndexed { idx, cue -> cue.copy(index = idx + 1) }
                val cuesForTranslation = filteredSpeechCues.ifEmpty { extracted.cues }
                val droppedAmbientCount = (extracted.cues.size - cuesForTranslation.size).coerceAtLeast(0)
                val ambientFilterNote = if (droppedAmbientCount > 0) {
                    " (đã lọc bỏ $droppedAmbientCount đoạn âm thanh môi trường/tiếng thở)"
                } else {
                    ""
                }

                _uiState.update { s ->
                    s.copy(
                        processing = s.processing.copy(
                            currentStep = ProcessingStep.NORMALIZE_TIMESTAMPS,
                            completedSteps = setOf(ProcessingStep.EXTRACT_SUBTITLES),
                            activeExtractorLabel = extracted.extractorUsed,
                            sourceSummary = extracted.metadata.title,
                            statusMessage = "Đã lấy ${cuesForTranslation.size} câu thoại$ambientFilterNote. Đang chuẩn hóa mốc thời gian...",
                            totalCount = cuesForTranslation.size,
                        )
                    )
                }

                val effectiveSourceLang = if (settings.sourceLang == "auto") {
                    extracted.metadata.selectedTrackLanguage?.substringBefore("-") ?: "auto"
                } else {
                    settings.sourceLang
                }

                val startTranslateMsg = when (settings.translationMode) {
                    TranslationMode.GOOGLE_OFFLINE_MLKIT ->
                        "Bắt đầu dịch ${cuesForTranslation.size} câu bằng Google Dịch Offline (ML Kit · không giới hạn 429)..."
                    TranslationMode.DICTIONARY_ONLY_OFFLINE ->
                        "Bắt đầu dịch nhanh ${cuesForTranslation.size} câu bằng từ điển của app (0 API)..."
                    TranslationMode.MULTI_API_FAST ->
                        "Bắt đầu dịch song song ${cuesForTranslation.size} câu qua ${settings.enabledTranslationEngines.size} API miễn phí..."
                    TranslationMode.SINGLE_GOOGLE_FREE ->
                        "Bắt đầu dịch ${cuesForTranslation.size} câu bằng Google Dịch online (xoay 3 cổng)..."
                }

                _uiState.update { s ->
                    s.copy(
                        processing = s.processing.copy(
                            currentStep = ProcessingStep.TRANSLATE_CUES,
                            completedSteps = setOf(
                                ProcessingStep.EXTRACT_SUBTITLES,
                                ProcessingStep.NORMALIZE_TIMESTAMPS,
                            ),
                            statusMessage = startTranslateMsg,
                            translatedCount = 0,
                            totalCount = cuesForTranslation.size,
                        )
                    )
                }

                val translatedCues = translationProvider.translateCues(
                    cues = cuesForTranslation,
                    sourceLang = effectiveSourceLang,
                    targetLang = settings.targetLang,
                    onProgress = { done, total, statusMsg ->
                        _uiState.update { s ->
                            s.copy(
                                processing = s.processing.copy(
                                    translatedCount = done,
                                    totalCount = total,
                                    statusMessage = statusMsg,
                                )
                            )
                        }
                    }
                )

                refreshOfflineGoogleModels()

                _uiState.update { s ->
                    val (assignedCues, detectedRoles) = SpeakerDetector.assignCharacters(
                        cues = translatedCues,
                        availableVoices = s.availableVoices,
                        defaultVoiceId = s.settings.selectedVoiceId,
                        isAutoGenerated = extracted.metadata.isAutoGenerated,
                    )
                    s.copy(
                        currentTab = AppTab.RESULT,
                        processing = ProcessingUiState(
                            isRunning = false,
                            currentStep = null,
                            completedSteps = ProcessingStep.entries.toSet(),
                            statusMessage = "Hoàn tất dịch ${assignedCues.size} câu phụ đề.",
                            activeExtractorLabel = extracted.extractorUsed,
                            sourceSummary = extracted.metadata.title,
                            translatedCount = assignedCues.size,
                            totalCount = assignedCues.size,
                        ),
                        result = ResultUiState(
                            metadata = extracted.metadata,
                            cues = assignedCues,
                            characters = detectedRoles,
                            extractorUsed = extracted.extractorUsed,
                            displayMode = ResultDisplayMode.BILINGUAL,
                            exportMode = s.settings.defaultExportMode,
                            dubbingOutputMode = s.settings.defaultDubbingOutputMode,
                        ),
                    )
                }
            } catch (_: CancellationException) {
                // Trạng thái hủy đã được cập nhật trong cancelActiveJob()
            } catch (e: Exception) {
                handlePipelineError(e)
            }
        }
    }

    private fun startManualPipeline(rawContent: String, fileName: String?) {
        if (rawContent.isBlank()) {
            _uiState.update {
                it.copy(snackbarMessage = "Hãy dán bản chép lời hoặc chọn tệp .srt / .vtt trước.")
            }
            return
        }

        cancelPreviousQuietly()
        clearCachedSourceVideo()
        val settings = _uiState.value.settings
        val title = fileName?.substringBeforeLast('.')?.ifBlank { "Phụ đề cục bộ" } ?: "Bản chép lời dán tay"

        _uiState.update { state ->
            state.copy(
                currentTab = AppTab.PROCESSING,
                processing = ProcessingUiState(
                    isRunning = true,
                    currentStep = ProcessingStep.NORMALIZE_TIMESTAMPS,
                    completedSteps = setOf(ProcessingStep.EXTRACT_SUBTITLES),
                    statusMessage = "Đang phân tích và chuẩn hóa mốc thời gian từ nội dung cục bộ...",
                    activeExtractorLabel = if (fileName != null) "Tệp $fileName" else "Dán bản chép lời",
                    sourceSummary = title,
                )
            )
        }

        activeJob = viewModelScope.launch {
            try {
                val parsedCues = SrtVttParser.parseSubtitleContent(rawContent)
                if (parsedCues.isEmpty()) {
                    throw VietDubException.FileImportError(
                        "Không tách được câu phụ đề nào từ nội dung bạn nhập. Hãy kiểm tra lại định dạng .srt/.vtt hoặc văn bản."
                    )
                }

                val filteredManualCues = parsedCues
                    .filterNot { TtsTextSanitizer.isPureAmbientOrNonSpeech(it.originalText) }
                    .mapIndexed { idx, cue -> cue.copy(index = idx + 1) }
                val cuesForManualTranslation = filteredManualCues.ifEmpty { parsedCues }

                val startManualMsg = when (settings.translationMode) {
                    TranslationMode.GOOGLE_OFFLINE_MLKIT ->
                        "Đang dịch ${cuesForManualTranslation.size} câu bằng Google Dịch Offline (ML Kit · không giới hạn 429)..."
                    TranslationMode.DICTIONARY_ONLY_OFFLINE ->
                        "Đang dịch offline ${cuesForManualTranslation.size} câu bằng từ điển của app (0 API)..."
                    TranslationMode.MULTI_API_FAST ->
                        "Đang dịch song song ${cuesForManualTranslation.size} câu qua ${settings.enabledTranslationEngines.size} API miễn phí..."
                    TranslationMode.SINGLE_GOOGLE_FREE ->
                        "Đang dịch ${cuesForManualTranslation.size} câu bằng Google Dịch online (xoay 3 cổng)..."
                }

                _uiState.update { s ->
                    s.copy(
                        processing = s.processing.copy(
                            currentStep = ProcessingStep.TRANSLATE_CUES,
                            completedSteps = setOf(
                                ProcessingStep.EXTRACT_SUBTITLES,
                                ProcessingStep.NORMALIZE_TIMESTAMPS,
                            ),
                            statusMessage = startManualMsg,
                            translatedCount = 0,
                            totalCount = cuesForManualTranslation.size,
                        )
                    )
                }

                val translatedCues = translationProvider.translateCues(
                    cues = cuesForManualTranslation,
                    sourceLang = settings.sourceLang,
                    targetLang = settings.targetLang,
                    onProgress = { done, total, statusMsg ->
                        _uiState.update { s ->
                            s.copy(
                                processing = s.processing.copy(
                                    translatedCount = done,
                                    totalCount = total,
                                    statusMessage = statusMsg,
                                )
                            )
                        }
                    }
                )

                val durationSec = translatedCues.lastOrNull()?.endMs?.div(1000L)
                val metadata = VideoMetadata(
                    sourceUrl = "",
                    videoId = null,
                    title = title,
                    author = if (fileName != null) "Tệp phụ đề cục bộ" else "Nhập thủ công",
                    durationSeconds = durationSec,
                    thumbnailUrl = null,
                    platform = "Tệp / Bản chép lời",
                    selectedTrackLanguage = settings.sourceLang,
                    isAutoGenerated = false,
                )

                refreshOfflineGoogleModels()

                _uiState.update { s ->
                    val (assignedCues, detectedRoles) = SpeakerDetector.assignCharacters(
                        cues = translatedCues,
                        availableVoices = s.availableVoices,
                        defaultVoiceId = s.settings.selectedVoiceId,
                        isAutoGenerated = false,
                    )
                    s.copy(
                        currentTab = AppTab.RESULT,
                        processing = ProcessingUiState(
                            isRunning = false,
                            currentStep = null,
                            completedSteps = ProcessingStep.entries.toSet(),
                            statusMessage = "Hoàn tất dịch ${assignedCues.size} câu.",
                            activeExtractorLabel = if (fileName != null) "Tệp $fileName" else "Dán bản chép lời",
                            sourceSummary = title,
                            translatedCount = assignedCues.size,
                            totalCount = assignedCues.size,
                        ),
                        result = ResultUiState(
                            metadata = metadata,
                            cues = assignedCues,
                            characters = detectedRoles,
                            extractorUsed = if (fileName != null) "Tệp cục bộ ($fileName)" else "Bản chép lời dán tay",
                            displayMode = ResultDisplayMode.BILINGUAL,
                            exportMode = s.settings.defaultExportMode,
                            dubbingOutputMode = s.settings.defaultDubbingOutputMode,
                        ),
                    )
                }
            } catch (_: CancellationException) {
                // Đã xử lý hủy
            } catch (e: Exception) {
                handlePipelineError(e)
            }
        }
    }

    private fun handlePipelineError(error: Throwable) {
        val (kind, title, message, failedVideoTitle) = when (error) {
            is VietDubException.InvalidUrl -> Quad(
                JobErrorKind.INVALID_URL,
                "Liên kết chưa hợp lệ",
                error.userMessage,
                null,
            )
            is VietDubException.NoSubtitlesAvailable -> Quad(
                JobErrorKind.NO_SUBTITLES,
                "Video không có phụ đề sẵn",
                error.userMessage,
                error.videoTitle,
            )
            is VietDubException.NoNetwork -> Quad(
                JobErrorKind.NO_NETWORK,
                "Lỗi kết nối mạng",
                error.userMessage,
                null,
            )
            is VietDubException.RateLimited -> Quad(
                JobErrorKind.RATE_LIMITED,
                "Bị giới hạn tần suất tạm thời",
                error.userMessage,
                null,
            )
            is VietDubException -> Quad(
                JobErrorKind.GENERAL,
                "Không thể hoàn tất",
                error.userMessage,
                null,
            )
            else -> Quad(
                JobErrorKind.GENERAL,
                "Đã xảy ra lỗi không mong muốn",
                error.message ?: "Không thể hoàn tất quá trình xử lý. Vui lòng thử lại.",
                null,
            )
        }

        _uiState.update { state ->
            state.copy(
                processing = state.processing.copy(
                    isRunning = false,
                    errorKind = kind,
                    errorTitle = title,
                    errorMessage = message,
                    lastFailedVideoTitle = failedVideoTitle,
                )
            )
        }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { it.copy(result = it.result.copy(searchQuery = query)) }
    }

    fun setResultDisplayMode(mode: ResultDisplayMode) {
        _uiState.update { it.copy(result = it.result.copy(displayMode = mode)) }
    }

    fun setResultExportMode(mode: SrtExportMode) {
        _uiState.update { it.copy(result = it.result.copy(exportMode = mode)) }
    }

    fun getSuggestedExportFileName(): String {
        val result = _uiState.value.result
        val title = result.metadata?.title ?: "vietdub"
        return srtFileExporter.buildSuggestedFileName(title, result.exportMode)
    }

    fun exportSrtToSafUri(uri: Uri) {
        val result = _uiState.value.result
        if (result.cues.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(result = it.result.copy(isExporting = true)) }
            val outcome = srtFileExporter.writeToSafUri(uri, result.cues, result.exportMode)
            outcome.onSuccess { savedName ->
                _uiState.update {
                    it.copy(
                        result = it.result.copy(isExporting = false, lastSavedLocation = savedName),
                        snackbarMessage = "Đã lưu tệp phụ đề: $savedName",
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        result = it.result.copy(isExporting = false),
                        snackbarMessage = "Lỗi khi lưu tệp .srt: ${err.message ?: "Không ghi được tệp."}",
                    )
                }
            }
        }
    }

    /**
     * Lưu nhanh vào Downloads/VietDub trên Android 10+.
     * Gọi onNeedSafFallback nếu máy chạy Android 9 trở xuống.
     */
    fun quickSaveSrtToDownloads(onNeedSafFallback: (suggestedFileName: String) -> Unit) {
        val result = _uiState.value.result
        if (result.cues.isEmpty()) return
        val title = result.metadata?.title ?: "vietdub"
        viewModelScope.launch {
            _uiState.update { it.copy(result = it.result.copy(isExporting = true)) }
            val mediaStoreResult = srtFileExporter.saveDirectlyToDownloads(title, result.cues, result.exportMode)
            if (mediaStoreResult == null) {
                _uiState.update { it.copy(result = it.result.copy(isExporting = false)) }
                onNeedSafFallback(srtFileExporter.buildSuggestedFileName(title, result.exportMode))
                return@launch
            }
            mediaStoreResult.onSuccess { savedPath ->
                _uiState.update {
                    it.copy(
                        result = it.result.copy(isExporting = false, lastSavedLocation = savedPath),
                        snackbarMessage = "Đã lưu vào $savedPath",
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        result = it.result.copy(isExporting = false),
                        snackbarMessage = "Không lưu nhanh được (${err.message}). Hãy thử nút Chọn nơi lưu.",
                    )
                }
            }
        }
    }

    fun setOriginalAudioVolume(volume: Float) {
        _uiState.update {
            it.copy(result = it.result.copy(originalAudioVolume = volume.coerceIn(0f, 1f)))
        }
    }

    fun setDubbedAudioVolume(volume: Float) {
        _uiState.update {
            it.copy(result = it.result.copy(dubbedAudioVolume = volume.coerceIn(0f, 2f)))
        }
    }

    fun setDuckingReleaseMs(releaseMs: Long) {
        _uiState.update {
            it.copy(result = it.result.copy(duckingReleaseMs = releaseMs.coerceIn(100L, 1500L)))
        }
    }

    fun setDubbedSpeechSpeed(speed: Float) {
        _uiState.update {
            it.copy(result = it.result.copy(dubbedSpeechSpeed = speed.coerceIn(0.8f, 4.0f)))
        }
    }

    fun setAutoFitSpeechSpeed(enabled: Boolean) {
        _uiState.update {
            it.copy(result = it.result.copy(autoFitSpeechSpeed = enabled))
        }
    }

    fun selectLocalVideoUri(uri: Uri) {
        val displayName = videoDubbingExporter.queryDisplayName(uri) ?: "video_cuc_bo.mp4"
        _uiState.update {
            it.copy(
                result = it.result.copy(
                    selectedLocalVideoUri = uri.toString(),
                    selectedLocalVideoName = displayName,
                ),
                snackbarMessage = "Đã chọn video nguồn: $displayName",
            )
        }
    }

    fun clearLocalVideoUri() {
        _uiState.update {
            it.copy(
                result = it.result.copy(
                    selectedLocalVideoUri = null,
                    selectedLocalVideoName = null,
                )
            )
        }
    }

    fun setDubbingOutputMode(mode: DubbingOutputMode) {
        val current = _uiState.value.result.dubbingOutputMode
        if (current == mode) return
        _uiState.update { state ->
            val updatedLive = if (mode == DubbingOutputMode.EXPORT_MP4 && state.result.liveDub.isActive) {
                state.result.liveDub.copy(isActive = false, statusMessage = "")
            } else {
                state.result.liveDub
            }
            state.copy(
                result = state.result.copy(
                    dubbingOutputMode = mode,
                    liveDub = updatedLive,
                )
            )
        }
    }

    fun setLiveAutoPauseAfterCue(enabled: Boolean) {
        _uiState.update { state ->
            state.copy(
                result = state.result.copy(
                    liveDub = state.result.liveDub.copy(autoPauseAfterCue = enabled)
                )
            )
        }
    }

    fun setLiveSkipAmbientCues(enabled: Boolean) {
        _uiState.update { state ->
            state.copy(
                result = state.result.copy(
                    liveDub = state.result.liveDub.copy(skipAmbientCues = enabled)
                )
            )
        }
    }

    fun closeLiveDubPlayer() {
        _uiState.update { state ->
            state.copy(
                result = state.result.copy(
                    liveDub = state.result.liveDub.copy(isActive = false)
                )
            )
        }
    }

    fun cancelLiveDubPreparation() {
        liveDubJob?.cancel()
        liveDubJob = null
        videoDubbingExporter.cancelActive()
        _uiState.update { state ->
            state.copy(
                result = state.result.copy(
                    liveDub = state.result.liveDub.copy(
                        isPreparingVideo = false,
                        isSynthesizing = false,
                        statusMessage = "Đã tạm dừng tạo giọng đọc nền.",
                    )
                )
            )
        }
    }

    fun switchLiveToExportMp4() {
        liveDubJob?.cancel()
        liveDubJob = null
        _uiState.update { state ->
            state.copy(
                result = state.result.copy(
                    dubbingOutputMode = DubbingOutputMode.EXPORT_MP4,
                    liveDub = state.result.liveDub.copy(
                        isActive = false,
                        isPreparingVideo = false,
                        isSynthesizing = false,
                        errorMessage = null,
                    ),
                ),
                snackbarMessage = "Đã chuyển sang chế độ Xuất MP4 để ghép và lưu video về máy.",
            )
        }
    }

    fun onLiveVideoPlaybackError(detail: String? = null) {
        val cachedFile = cachedSourceVideoFile
        val currentUri = _uiState.value.result.liveDub.videoSourceUri
        if (cachedFile != null && cachedFile.exists() && cachedFile.length() > 10_000L && currentUri != cachedFile.absolutePath) {
            _uiState.update { state ->
                state.copy(
                    result = state.result.copy(
                        liveDub = state.result.liveDub.copy(
                            videoSourceUri = cachedFile.absolutePath,
                            isLocalFileSource = true,
                            errorMessage = null,
                            statusMessage = "Đang chuyển sang bản video tạm đã lưu trên máy...",
                        )
                    )
                )
            }
            return
        }
        val msg = detail?.takeIf { it.isNotBlank() }
            ?: "Trình phát trực tiếp không mở được luồng video này. Bạn có thể chọn video .mp4 trên máy hoặc bấm \"Chuyển sang Xuất MP4\"."
        _uiState.update { state ->
            state.copy(
                result = state.result.copy(
                    liveDub = state.result.liveDub.copy(
                        isPreparingVideo = false,
                        errorMessage = msg,
                    )
                )
            )
        }
    }

    fun startLiveDubSession(forceRegenerateAudio: Boolean = false) {
        val state = _uiState.value
        val result = state.result
        if (result.cues.isEmpty()) return

        val localUriStr = result.selectedLocalVideoUri
        val sourceUrl = result.metadata?.sourceUrl.orEmpty()
        if (localUriStr.isNullOrBlank() && sourceUrl.isBlank()) {
            _uiState.update {
                it.copy(
                    snackbarMessage = "Hãy chọn tệp video .mp4 từ máy hoặc dịch từ liên kết video để dùng chế độ Xem ngay."
                )
            }
            return
        }

        val voicesById = state.availableVoices.filter { it.isAvailableNow }.associateBy { it.id }
        val defaultVoice = voicesById[state.settings.selectedVoiceId]
            ?: state.availableVoices.firstOrNull { it.isAvailableNow }
            ?: VoiceOption(
                id = EdgeNeuralTtsProvider.VOICE_HOAIMY_CHUAN,
                name = "Hoài My · Nữ chuẩn (Tự nhiên)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.FREE_ONLINE_EDGE_STAGE2,
                isAvailableNow = true,
                badge = "Edge Neural · Nhanh · Chỉnh tốc độ",
                nativeVoiceKey = "vi-VN-HoaiMyNeural",
            )
        val voiceByRoleId: Map<String, VoiceOption> = result.characters.associate { role ->
            role.id to (voicesById[role.voiceId] ?: defaultVoice)
        }

        val baseSpeed = result.dubbedSpeechSpeed.coerceIn(0.8f, 4.0f)
        val autoFitSpeed = result.autoFitSpeechSpeed
        val skipAmbient = result.liveDub.skipAmbientCues

        val cuesToDub = result.cues.filter { cue ->
            val raw = cue.translatedText.ifBlank { cue.originalText }.trim()
            if (raw.isBlank()) return@filter false
            if (skipAmbient && cue.originalText.isNotBlank() && TtsTextSanitizer.isPureAmbientOrNonSpeech(cue.originalText)) {
                return@filter false
            }
            true
        }

        val reuseExistingAudio = !forceRegenerateAudio &&
            result.liveDub.readyCueAudioPaths.isNotEmpty() &&
            !result.liveDub.isSynthesizing
        val reuseExistingVideo = !localUriStr.isNullOrBlank() ||
            (!result.liveDub.videoSourceUri.isNullOrBlank() && result.liveDub.errorMessage == null)

        val resolvedImmediateUri: String? = when {
            !localUriStr.isNullOrBlank() -> localUriStr
            cachedSourceVideoUrl == sourceUrl && cachedSourceVideoFile?.exists() == true && (cachedSourceVideoFile?.length() ?: 0L) > 10_000L ->
                cachedSourceVideoFile?.absolutePath
            reuseExistingVideo -> result.liveDub.videoSourceUri
            else -> null
        }

        val isImmediateLocal = !localUriStr.isNullOrBlank() || resolvedImmediateUri?.startsWith("/") == true
        _uiState.update { s ->
            val prevLive = s.result.liveDub
            s.copy(
                result = s.result.copy(
                    dubbingOutputMode = DubbingOutputMode.LIVE_PREVIEW,
                    liveDub = prevLive.copy(
                        isActive = true,
                        isPreparingVideo = resolvedImmediateUri == null,
                        videoSourceUri = resolvedImmediateUri,
                        isLocalFileSource = isImmediateLocal,
                        isSynthesizing = !reuseExistingAudio && cuesToDub.isNotEmpty(),
                        synthesizedCount = if (reuseExistingAudio) prevLive.synthesizedCount else 0,
                        totalDubbableCount = if (reuseExistingAudio) prevLive.totalDubbableCount else cuesToDub.size,
                        readyCueAudioPaths = if (reuseExistingAudio) prevLive.readyCueAudioPaths else emptyMap(),
                        cueSpeedMultipliers = if (reuseExistingAudio) prevLive.cueSpeedMultipliers else emptyMap(),
                        alignedCueWindows = if (reuseExistingAudio) prevLive.alignedCueWindows else emptyMap(),
                        isAudioAligned = if (reuseExistingAudio) prevLive.isAudioAligned else false,
                        alignmentLabel = if (reuseExistingAudio) {
                            prevLive.alignmentLabel
                        } else if (isImmediateLocal) {
                            "Đang nghe dò tiếng nói từ tệp video gốc..."
                        } else {
                            "Khớp phụ đề + tự nén tốc độ giọng Việt"
                        },
                        errorMessage = null,
                        statusMessage = if (resolvedImmediateUri == null) {
                            "Đang chuẩn bị luồng phát và tạo trước giọng đọc..."
                        } else {
                            "Đang căn tiếng nói & tạo giọng đọc tiếng Việt..."
                        },
                    ),
                )
            )
        }

        if (resolvedImmediateUri != null && reuseExistingAudio) {
            return
        }

        liveDubJob?.cancel()
        liveDubJob = viewModelScope.launch {
            coroutineScope {
                val videoJob = if (resolvedImmediateUri == null) {
                    launch(Dispatchers.IO) {
                        runCatching {
                            videoDubbingExporter.resolveDirectStreamUrl(
                                url = sourceUrl,
                                onStatus = { msg ->
                                    _uiState.update { s ->
                                        s.copy(result = s.result.copy(liveDub = s.result.liveDub.copy(statusMessage = msg)))
                                    }
                                },
                            )
                        }.onSuccess { streamUrl ->
                            _uiState.update { s ->
                                s.copy(
                                    result = s.result.copy(
                                        liveDub = s.result.liveDub.copy(
                                            isPreparingVideo = false,
                                            videoSourceUri = streamUrl,
                                            isLocalFileSource = false,
                                            errorMessage = null,
                                            statusMessage = "Video đã sẵn sàng phát ngay!",
                                        )
                                    )
                                )
                            }
                        }.onFailure { err ->
                            if (err is CancellationException) throw err
                            val msg = (err as? VietDubException)?.userMessage
                                ?: "Không lấy được luồng phát trực tiếp từ liên kết này. Bạn có thể chuyển sang \"Xuất MP4\" hoặc chọn tệp video trên máy."
                            _uiState.update { s ->
                                s.copy(
                                    result = s.result.copy(
                                        liveDub = s.result.liveDub.copy(
                                            isPreparingVideo = false,
                                            errorMessage = msg,
                                            statusMessage = "",
                                        )
                                    )
                                )
                            }
                        }
                    }
                } else null

                val ttsJob = if (!reuseExistingAudio && cuesToDub.isNotEmpty()) {
                    launch(Dispatchers.IO) {
                        clearLiveDubAudioCache()
                        val cacheDir = File(cacheRootDir, "live_dub_${System.currentTimeMillis()}").apply { mkdirs() }
                        activeLiveDubCacheDir = cacheDir

                        val total = cuesToDub.size
                        val completed = AtomicInteger(0)
                        val readyMap = ConcurrentHashMap<Int, String>()
                        val speedMap = ConcurrentHashMap<Int, Float>()
                        val estimatedMsPerCharByVoice = ConcurrentHashMap<String, Float>()
                        val workerLimit = Semaphore(permits = 6)

                        // Nếu là video cục bộ hoặc đã tải sẵn -> phân tích đường bao RMS âm thanh gốc để bám tiếng nói thật
                        val alignedWindows: Map<Int, CueTimingWindow> = if (isImmediateLocal && appContext != null && !resolvedImmediateUri.isNullOrBlank()) {
                            runCatching {
                                AudioSpeechAlignmentHelper.refineCueWindowsFromVideoAudio(
                                    context = appContext,
                                    videoSourceUri = resolvedImmediateUri,
                                    cues = cuesToDub,
                                )
                            }.getOrDefault(emptyMap())
                        } else {
                            emptyMap()
                        }
                        val refinedCount = alignedWindows.values.count { it.refinedByAudio }
                        val alignmentLabel = if (refinedCount > 0) {
                            "Khớp âm thanh gốc ($refinedCount/$total câu) + phụ đề"
                        } else {
                            "Khớp phụ đề + tự nén tốc độ giọng Việt"
                        }
                        _uiState.update { s ->
                            s.copy(
                                result = s.result.copy(
                                    liveDub = s.result.liveDub.copy(
                                        alignedCueWindows = alignedWindows,
                                        isAudioAligned = refinedCount > 0,
                                        alignmentLabel = alignmentLabel,
                                    )
                                )
                            )
                        }

                        try {
                            cuesToDub.mapIndexed { idx, cue ->
                                async(Dispatchers.IO) {
                                    workerLimit.withPermit {
                                        coroutineContext.ensureActive()
                                        val rawText = cue.translatedText.ifBlank { cue.originalText }.trim()
                                        val cleanText = TtsTextSanitizer.sanitizeForSpeech(
                                            SpeakerDetector.stripSpeakerLabelForSpeech(rawText)
                                        )
                                        if (cleanText.isBlank()) {
                                            val done = completed.incrementAndGet()
                                            _uiState.update { s ->
                                                s.copy(
                                                    result = s.result.copy(
                                                        liveDub = s.result.liveDub.copy(synthesizedCount = done)
                                                    )
                                                )
                                            }
                                            return@withPermit
                                        }

                                        val cueVoice = voiceByRoleId[cue.speakerId] ?: defaultVoice
                                        var estimatedMsPerChar = estimatedMsPerCharByVoice[cueVoice.id] ?: 62f
                                        val alignedWin = alignedWindows[cue.index]
                                        val cueStartMs = alignedWin?.startMs ?: cue.startMs
                                        val cueEndMs = alignedWin?.endMs ?: cue.endMs
                                        val cueDurationMs = (cueEndMs - cueStartMs).coerceAtLeast(280L)
                                        val nextCue = cuesToDub.getOrNull(idx + 1)
                                        val nextStartMs = nextCue?.let { alignedWindows[it.index]?.startMs ?: it.startMs }
                                        val availableWindowMs = if (nextStartMs != null && nextStartMs > cueStartMs + 80L) {
                                            min((nextStartMs - cueStartMs - 20L).coerceAtLeast(220L), cueDurationMs + 300L)
                                        } else {
                                            cueDurationMs
                                        }

                                        // Không giới hạn trần tốc độ tối đa khi bật tự động khớp mốc thời gian
                                        var targetRate = baseSpeed
                                        if (autoFitSpeed) {
                                            val est1xMs = (cleanText.length * estimatedMsPerChar).toLong() + 100L
                                            val neededRate = est1xMs.toFloat() / availableWindowMs.toFloat()
                                            targetRate = max(baseSpeed, neededRate).coerceAtLeast(0.5f)
                                        }

                                        val wavOut = File(cacheDir, "live_cue_${cue.index}_${idx}.wav")
                                        val wavPath = runCatching {
                                            ttsProvider.synthesizeToFile(
                                                text = cleanText,
                                                voice = cueVoice,
                                                speechRate = targetRate,
                                                outputFilePath = wavOut.absolutePath,
                                            )
                                        }.getOrDefault("")

                                        var appliedTotalSpeed = targetRate
                                        if (wavPath.isNotBlank() && File(wavPath).length() > 44L) {
                                            val wavFile = File(wavPath)
                                            val actualMs = readWavDurationMs(wavFile)
                                            if (autoFitSpeed && cleanText.length >= 6 && actualMs > 180L) {
                                                val obs = ((actualMs - 90L).coerceAtLeast(70L) * targetRate) / cleanText.length.toFloat()
                                                estimatedMsPerChar = (estimatedMsPerChar * 0.70f) + (obs.coerceIn(32f, 125f) * 0.30f)
                                                estimatedMsPerCharByVoice[cueVoice.id] = estimatedMsPerChar
                                            }
                                            // Đo lại thời lượng thật của WAV và nén SOLA (không giới hạn trần 1x, 2x, 3x, 4x+...) nếu vẫn vượt khung nói
                                            if (autoFitSpeed && actualMs > availableWindowMs + 35L) {
                                                val extraFactor = AudioSpeechAlignmentHelper.computeExactCompressionFactor(
                                                    actualWavMs = actualMs,
                                                    targetWindowMs = availableWindowMs,
                                                )
                                                if (extraFactor > 1.03f) {
                                                    runCatching {
                                                        val rawWav = wavFile.readBytes()
                                                        if (rawWav.size > 44) {
                                                            val sr = readWavSampleRate(rawWav)
                                                            val pcmBody = rawWav.copyOfRange(44, rawWav.size)
                                                            val compressed = Mp3ToWavDecoder.applySpeedToMonoPcmBytes(
                                                                pcmBytes = pcmBody,
                                                                sampleRate = sr,
                                                                speedFactor = extraFactor,
                                                            )
                                                            Mp3ToWavDecoder.writeWavFile(wavFile, compressed, sr, channels = 1)
                                                            appliedTotalSpeed = targetRate * extraFactor
                                                        }
                                                    }
                                                }
                                            }
                                            readyMap[cue.index] = wavPath
                                            speedMap[cue.index] = appliedTotalSpeed
                                        }

                                        val done = completed.incrementAndGet()
                                        if (done <= 6 || done == total || done % 2 == 0) {
                                            val snapshot = HashMap(readyMap)
                                            val speedSnapshot = HashMap(speedMap)
                                            _uiState.update { s ->
                                                s.copy(
                                                    result = s.result.copy(
                                                        liveDub = s.result.liveDub.copy(
                                                            synthesizedCount = done,
                                                            readyCueAudioPaths = snapshot,
                                                            cueSpeedMultipliers = speedSnapshot,
                                                            statusMessage = if (done < total) {
                                                                "Đã sẵn sàng $done/$total câu giọng Việt (có thể xem ngay)."
                                                            } else {
                                                                "Đã tạo xong toàn bộ $total câu giọng Việt."
                                                            },
                                                        )
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }
                            }.awaitAll()

                            val finalSnapshot = HashMap(readyMap)
                            val finalSpeedSnapshot = HashMap(speedMap)
                            _uiState.update { s ->
                                s.copy(
                                    result = s.result.copy(
                                        liveDub = s.result.liveDub.copy(
                                            isSynthesizing = false,
                                            synthesizedCount = total,
                                            readyCueAudioPaths = finalSnapshot,
                                            cueSpeedMultipliers = finalSpeedSnapshot,
                                            statusMessage = if (finalSnapshot.isEmpty()) {
                                                "Không tạo được giọng đọc Việt (kiểm tra mạng hoặc chọn giọng hệ thống máy)."
                                            } else {
                                                "Đã tạo xong toàn bộ ${finalSnapshot.size}/$total câu giọng Việt."
                                            },
                                        )
                                    )
                                )
                            }
                        } catch (_: CancellationException) {
                            // Giữ nguyên các câu đã tạo để người dùng vẫn nghe được phần đó
                        }
                    }
                } else null

                videoJob?.join()
                ttsJob?.join()
            }
        }
    }

    private fun readWavSampleRate(wavBytes: ByteArray): Int {
        if (wavBytes.size < 28) return 24000
        return ((wavBytes[24].toInt() and 0xFF) or
            ((wavBytes[25].toInt() and 0xFF) shl 8) or
            ((wavBytes[26].toInt() and 0xFF) shl 16) or
            ((wavBytes[27].toInt() and 0xFF) shl 24)).coerceIn(8000, 96000)
    }

    private fun clearLiveDubAudioCache() {
        runCatching { activeLiveDubCacheDir?.deleteRecursively() }
        activeLiveDubCacheDir = null
    }

    fun startDubbingMp4Export(onNeedSafFallback: (suggestedFileName: String) -> Unit) {
        val state = _uiState.value
        val result = state.result
        if (result.isDubbingMp4 || result.cues.isEmpty()) return

        val localUriStr = result.selectedLocalVideoUri
        val sourceUrl = result.metadata?.sourceUrl.orEmpty()
        if (localUriStr.isNullOrBlank() && sourceUrl.isBlank()) {
            _uiState.update {
                it.copy(snackbarMessage = "Hãy chọn tệp video .mp4 từ máy hoặc dịch từ liên kết video để xuất MP4.")
            }
            return
        }

        val voicesById = state.availableVoices.filter { it.isAvailableNow }.associateBy { it.id }
        val defaultVoice = voicesById[state.settings.selectedVoiceId]
            ?: state.availableVoices.firstOrNull { it.isAvailableNow }
            ?: VoiceOption(
                id = EdgeNeuralTtsProvider.VOICE_HOAIMY_CHUAN,
                name = "Hoài My · Nữ chuẩn (Tự nhiên)",
                languageTag = "vi-VN",
                providerType = VoiceProviderType.FREE_ONLINE_EDGE_STAGE2,
                isAvailableNow = true,
                badge = "Edge Neural · Nhanh · Chỉnh tốc độ",
                nativeVoiceKey = "vi-VN-HoaiMyNeural",
            )
        val roleById = result.characters.associateBy { it.id }
        val voiceByRoleId: Map<String, VoiceOption> = result.characters.associate { role ->
            role.id to (voicesById[role.voiceId] ?: defaultVoice)
        }

        cancelDubbingInternal()

        _uiState.update {
            it.copy(
                result = it.result.copy(
                    isDubbingMp4 = true,
                    mp4Progress = 0.01f,
                    mp4StatusMessage = "Đang chuẩn bị xuất video lồng tiếng MP4...",
                )
            )
        }

        val baseSpeed = result.dubbedSpeechSpeed.coerceIn(0.8f, 4.0f)
        val autoFitSpeed = result.autoFitSpeechSpeed
        val releaseMs = result.duckingReleaseMs.coerceIn(100L, 1500L)

        mp4DubbingJob = viewModelScope.launch {
            val workDir = File(cacheRootDir, "dub_export_${System.currentTimeMillis()}").apply { mkdirs() }
            activeDubbingWorkDir = workDir
            var keepWorkDirForSaf = false

            try {
                val cuesToDub = result.cues.filter {
                    it.translatedText.ifBlank { it.originalText }.isNotBlank()
                }
                if (cuesToDub.isEmpty()) {
                    throw VietDubException.ExtractorFailed("Không có câu phụ đề hợp lệ để tạo giọng đọc.")
                }

                // Chạy song song: tải/đọc video nguồn & tạo giọng đọc WAV từng câu bằng Android TTS
                var videoFrac = 0f
                var ttsFrac = 0f
                fun updatePrepProgress(msg: String) {
                    val combined = 0.02f + (videoFrac * 0.25f) + (ttsFrac * 0.38f)
                    _uiState.update { s ->
                        s.copy(
                            result = s.result.copy(
                                mp4Progress = combined.coerceIn(0.02f, 0.65f),
                                mp4StatusMessage = msg,
                            )
                        )
                    }
                }

                val (sourceVideoFile, segments) = coroutineScope {
                    val videoDeferred = async(Dispatchers.IO) {
                        if (!localUriStr.isNullOrBlank()) {
                            updatePrepProgress("Đang đọc video nguồn từ thiết bị...")
                            videoDubbingExporter.copyLocalVideoToCache(
                                uri = Uri.parse(localUriStr),
                                targetDir = File(workDir, "src"),
                            ).also {
                                videoFrac = 1f
                                updatePrepProgress("Đã nạp video nguồn. Đang hoàn tất tạo giọng đọc...")
                            }
                        } else {
                            val existingCache = cachedSourceVideoFile
                            if (
                                cachedSourceVideoUrl == sourceUrl &&
                                existingCache != null &&
                                existingCache.exists() &&
                                existingCache.length() > 10_000L
                            ) {
                                videoFrac = 1f
                                updatePrepProgress("Dùng lại video nguồn đã tải sẵn trên máy...")
                                existingCache
                            } else {
                                clearCachedSourceVideo()
                                val persistentVideoDir = File(cacheRootDir, "source_video_cache").apply { mkdirs() }
                                videoDubbingExporter.downloadSourceMp4(
                                    url = sourceUrl,
                                    targetDir = persistentVideoDir,
                                    onProgress = { frac, msg ->
                                        videoFrac = frac.coerceIn(0f, 1f)
                                        updatePrepProgress(msg)
                                    },
                                ).also { downloaded ->
                                    cachedSourceVideoUrl = sourceUrl
                                    cachedSourceVideoFile = downloaded
                                    videoFrac = 1f
                                }
                            }
                        }
                    }

                    val ttsDeferred = async(Dispatchers.IO) {
                        val ttsDir = File(workDir, "tts").apply { mkdirs() }
                        val totalCues = cuesToDub.size
                        val completedCount = AtomicInteger(0)
                        // Hiệu chuẩn tốc độ đọc thực tế riêng cho từng giọng nhân vật (an toàn đa luồng)
                        val estimatedMsPerCharByVoice = ConcurrentHashMap<String, Float>()
                        // Tạo âm thanh song song 6 luồng đồng thời cho Edge Neural / Google Online -> nhanh gấp 5-6 lần
                        val workerLimit = Semaphore(permits = 6)

                        val generatedSegments = coroutineScope {
                            cuesToDub.mapIndexed { idx, cue ->
                                async(Dispatchers.IO) {
                                    workerLimit.withPermit {
                                        coroutineContext.ensureActive()
                                        if (cue.originalText.isNotBlank() && TtsTextSanitizer.isPureAmbientOrNonSpeech(cue.originalText)) {
                                            val done = completedCount.incrementAndGet()
                                            ttsFrac = done.toFloat() / totalCues.toFloat()
                                            return@withPermit null
                                        }
                                        val rawText = cue.translatedText.ifBlank { cue.originalText }.trim()
                                        val withoutSpeakerPrefix = SpeakerDetector.stripSpeakerLabelForSpeech(rawText)
                                        val textToSpeak = TtsTextSanitizer.sanitizeForSpeech(withoutSpeakerPrefix)
                                        if (textToSpeak.isBlank()) {
                                            val done = completedCount.incrementAndGet()
                                            ttsFrac = done.toFloat() / totalCues.toFloat()
                                            return@withPermit null
                                        }

                                        val cueVoice = voiceByRoleId[cue.speakerId] ?: defaultVoice
                                        val roleName = roleById[cue.speakerId]?.name
                                        var estimatedMsPerChar = estimatedMsPerCharByVoice[cueVoice.id] ?: 62f

                                        val wavOut = File(ttsDir, "cue_${cue.index}_${idx}.wav")

                                        val cueDurationMs = (cue.endMs - cue.startMs).coerceAtLeast(300L)
                                        val nextStartMs = cuesToDub.getOrNull(idx + 1)?.startMs
                                        val availableWindowMs = if (nextStartMs != null && nextStartMs > cue.startMs + 80L) {
                                            val strictGapWindow = (nextStartMs - cue.startMs - 20L).coerceAtLeast(220L)
                                            min(strictGapWindow, cueDurationMs + 350L)
                                        } else {
                                            cueDurationMs
                                        }

                                        // Cả Edge Neural (SSML + SOLA) và Google Dịch Online (SOLA) đều hỗ trợ chỉnh tốc độ trực tiếp không giới hạn trần
                                        var targetRate = baseSpeed
                                        if (autoFitSpeed) {
                                            val est1xMs = (textToSpeak.length * estimatedMsPerChar).toLong() + 100L
                                            val neededRate = est1xMs.toFloat() / availableWindowMs.toFloat()
                                            targetRate = max(baseSpeed, neededRate).coerceIn(0.5f, 6.0f)
                                        }

                                        val wavPath = ttsProvider.synthesizeToFile(
                                            text = textToSpeak,
                                            voice = cueVoice,
                                            speechRate = targetRate,
                                            outputFilePath = wavOut.absolutePath,
                                        )

                                        val done = completedCount.incrementAndGet()
                                        ttsFrac = done.toFloat() / totalCues.toFloat()
                                        val speakerTag = if (roleById.size > 1 && !roleName.isNullOrBlank()) " · $roleName" else ""
                                        if (done == 1 || done == totalCues || done % 2 == 0) {
                                            updatePrepProgress(
                                                "Đang tạo giọng song song $done/$totalCues$speakerTag (${String.format(java.util.Locale.US, "%.2fx", targetRate)})..."
                                            )
                                        }

                                        if (wavPath.isBlank()) {
                                            return@withPermit null
                                        }

                                        // Cập nhật EMA ms/ký tự thực tế cho các câu tiếp theo; phần vượt nhẹ (nếu có) sẽ được bộ SOLA của MediaMuxer ép khớp 100%
                                        if (autoFitSpeed && textToSpeak.length >= 6) {
                                            val actualMs = readWavDurationMs(File(wavPath))
                                            if (actualMs > 180L) {
                                                val observed1xMsPerChar =
                                                    ((actualMs - 90L).coerceAtLeast(70L) * targetRate) / textToSpeak.length.toFloat()
                                                val clampedObserved = observed1xMsPerChar.coerceIn(32f, 125f)
                                                estimatedMsPerChar = (estimatedMsPerChar * 0.70f) + (clampedObserved * 0.30f)
                                                estimatedMsPerCharByVoice[cueVoice.id] = estimatedMsPerChar
                                            }
                                        }

                                        DubbedAudioSegment(
                                            cueIndex = cue.index,
                                            startMs = cue.startMs,
                                            endMs = cue.endMs,
                                            audioFilePath = wavPath,
                                        )
                                    }
                                }
                            }.awaitAll().filterNotNull()
                        }

                        ttsFrac = 1f
                        if (generatedSegments.isEmpty()) {
                            throw VietDubException.ExtractorFailed(
                                "Không còn câu thoại hợp lệ để lồng tiếng sau khi lọc ký tự nền/âm nhạc."
                            )
                        }
                        generatedSegments
                    }

                    videoDeferred.await() to ttsDeferred.await()
                }

                coroutineContext.ensureActive()

                // 3. Trộn âm gốc (auto-ducking) + giọng lồng tiếng và ghép MP4 bằng AndroidNativeMediaMuxer
                val outputMp4 = File(workDir, "dubbed_output.mp4")
                _uiState.update { s ->
                    s.copy(
                        result = s.result.copy(
                            mp4Progress = 0.65f,
                            mp4StatusMessage = "Đang trộn âm thanh và ghép video MP4...",
                        )
                    )
                }
                mediaMuxer.muxDubbedVideo(
                    videoPath = sourceVideoFile.absolutePath,
                    originalAudioVolume = result.originalAudioVolume,
                    dubbedAudioVolume = result.dubbedAudioVolume,
                    duckingReleaseMs = releaseMs,
                    segments = segments,
                    outputPath = outputMp4.absolutePath,
                    onProgress = { p ->
                        _uiState.update { s ->
                            s.copy(
                                result = s.result.copy(
                                    mp4Progress = 0.65f + p * 0.30f,
                                    mp4StatusMessage = "Đang ghép âm thanh & hình ảnh (${(p * 100).toInt()}%)...",
                                )
                            )
                        }
                    },
                )

                coroutineContext.ensureActive()

                // 4. Lưu vào Movies/VietDub (Android 10+) hoặc mở SAF
                _uiState.update { s ->
                    s.copy(
                        result = s.result.copy(
                            mp4Progress = 0.97f,
                            mp4StatusMessage = "Đang lưu tệp video MP4...",
                        )
                    )
                }
                val title = result.metadata?.title ?: "vietdub_video"
                val mediaStoreResult = videoDubbingExporter.saveMp4DirectlyToMovies(outputMp4, title)
                if (mediaStoreResult == null) {
                    keepWorkDirForSaf = true
                    pendingDubbedMp4File = outputMp4
                    _uiState.update { s ->
                        s.copy(
                            result = s.result.copy(
                                isDubbingMp4 = false,
                                mp4Progress = 1.0f,
                                mp4StatusMessage = "",
                            )
                        )
                    }
                    onNeedSafFallback(videoDubbingExporter.buildSuggestedMp4FileName(title))
                } else {
                    mediaStoreResult.onSuccess { savedPath ->
                        _uiState.update { s ->
                            s.copy(
                                result = s.result.copy(
                                    isDubbingMp4 = false,
                                    mp4Progress = 1.0f,
                                    mp4StatusMessage = "",
                                    lastSavedMp4Location = savedPath,
                                ),
                                snackbarMessage = "Đã xuất video lồng tiếng vào $savedPath",
                            )
                        }
                    }.onFailure { err ->
                        keepWorkDirForSaf = true
                        pendingDubbedMp4File = outputMp4
                        _uiState.update { s ->
                            s.copy(
                                result = s.result.copy(
                                    isDubbingMp4 = false,
                                    mp4Progress = 0f,
                                    mp4StatusMessage = "",
                                ),
                                snackbarMessage = "Không lưu trực tiếp được (${err.message}). Vui lòng chọn thư mục lưu.",
                            )
                        }
                        onNeedSafFallback(videoDubbingExporter.buildSuggestedMp4FileName(title))
                    }
                }
            } catch (_: CancellationException) {
                _uiState.update { s ->
                    s.copy(
                        result = s.result.copy(
                            isDubbingMp4 = false,
                            mp4Progress = 0f,
                            mp4StatusMessage = "",
                        ),
                        snackbarMessage = "Đã hủy xuất video lồng tiếng MP4.",
                    )
                }
            } catch (e: Exception) {
                val msg = (e as? VietDubException)?.userMessage
                    ?: e.message
                    ?: "Không thể xuất video lồng tiếng MP4."
                _uiState.update { s ->
                    s.copy(
                        result = s.result.copy(
                            isDubbingMp4 = false,
                            mp4Progress = 0f,
                            mp4StatusMessage = "",
                        ),
                        snackbarMessage = "Lỗi xuất MP4: $msg",
                    )
                }
            } finally {
                if (!keepWorkDirForSaf) {
                    runCatching { workDir.deleteRecursively() }
                    if (activeDubbingWorkDir == workDir) {
                        activeDubbingWorkDir = null
                    }
                }
            }
        }
    }

    private fun readWavDurationMs(file: File): Long {
        if (!file.exists() || file.length() <= 44L) return 0L
        return runCatching {
            val header = ByteArray(min(file.length(), 4096L).toInt())
            file.inputStream().use { it.read(header) }
            val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            if (header[0] != 'R'.code.toByte() || header[1] != 'I'.code.toByte() ||
                header[2] != 'F'.code.toByte() || header[3] != 'F'.code.toByte()
            ) {
                return 0L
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
            val bytesPerSec = sampleRate.toLong() * channels * (bitsPerSample / 8).coerceAtLeast(1)
            if (dataSize <= 0 || bytesPerSec <= 0L) 0L else (dataSize.toLong() * 1000L) / bytesPerSec
        }.getOrDefault(0L)
    }

    fun exportDubbedMp4ToSafUri(uri: Uri) {
        val sourceFile = pendingDubbedMp4File
        if (sourceFile == null || !sourceFile.exists()) {
            _uiState.update { it.copy(snackbarMessage = "Không tìm thấy tệp MP4 tạm để lưu.") }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    result = it.result.copy(
                        isDubbingMp4 = true,
                        mp4StatusMessage = "Đang lưu tệp video MP4...",
                    )
                )
            }
            val outcome = videoDubbingExporter.saveMp4ToSafUri(sourceFile, uri)
            outcome.onSuccess { savedName ->
                pendingDubbedMp4File = null
                runCatching { activeDubbingWorkDir?.deleteRecursively() }
                activeDubbingWorkDir = null
                _uiState.update {
                    it.copy(
                        result = it.result.copy(
                            isDubbingMp4 = false,
                            mp4Progress = 1.0f,
                            mp4StatusMessage = "",
                            lastSavedMp4Location = savedName,
                        ),
                        snackbarMessage = "Đã lưu video lồng tiếng: $savedName",
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        result = it.result.copy(isDubbingMp4 = false, mp4StatusMessage = ""),
                        snackbarMessage = "Lỗi khi lưu tệp MP4: ${err.message ?: "Không ghi được tệp."}",
                    )
                }
            }
        }
    }

    fun cancelDubbingMp4Export() {
        if (!_uiState.value.result.isDubbingMp4) return
        cancelDubbingInternal()
        _uiState.update {
            it.copy(
                result = it.result.copy(
                    isDubbingMp4 = false,
                    mp4Progress = 0f,
                    mp4StatusMessage = "",
                ),
                snackbarMessage = "Đã hủy xuất video lồng tiếng MP4.",
            )
        }
    }

    private fun cancelDubbingInternal() {
        videoDubbingExporter.cancelActive()
        mp4DubbingJob?.cancel()
        mp4DubbingJob = null
        pendingDubbedMp4File = null
        runCatching { activeDubbingWorkDir?.deleteRecursively() }
        activeDubbingWorkDir = null
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun showTransientMessage(message: String) {
        if (message.isBlank()) return
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun setAutoCheckUpdates(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setAutoCheckUpdates(enabled)
            _uiState.update {
                it.copy(
                    snackbarMessage = if (enabled) {
                        "Đã bật tự động kiểm tra cập nhật khi mở ứng dụng."
                    } else {
                        "Đã tắt tự động kiểm tra cập nhật. Bạn vẫn có thể kiểm tra thủ công trong Cài đặt."
                    }
                )
            }
        }
    }

    fun checkForUpdates(userInitiated: Boolean) {
        if (_uiState.value.appUpdate.isChecking) return
        updateCheckJob?.cancel()
        updateCheckJob = viewModelScope.launch {
            _uiState.update { state ->
                state.copy(
                    appUpdate = state.appUpdate.copy(
                        isChecking = true,
                        isError = false,
                        statusMessage = if (userInitiated) "Đang kiểm tra bản mới trên GitHub..." else state.appUpdate.statusMessage,
                    )
                )
            }

            val outcome = appUpdateChecker.checkLatestRelease(
                currentVersionName = BuildConfig.VERSION_NAME,
                currentBuildNumber = BuildConfig.APP_BUILD_NUMBER,
            )

            when (outcome) {
                is UpdateCheckResult.UpdateAvailable -> {
                    val skippedTag = _uiState.value.settings.skippedUpdateTag
                    val shouldShowDialog = userInitiated || skippedTag != outcome.info.tagName
                    _uiState.update { state ->
                        state.copy(
                            appUpdate = state.appUpdate.copy(
                                isChecking = false,
                                hasCheckedOnce = true,
                                availableUpdate = outcome.info,
                                showUpdateDialog = shouldShowDialog,
                                isError = false,
                                statusMessage = "Có bản cập nhật mới: ${outcome.info.tagName}",
                            ),
                        )
                    }
                }

                is UpdateCheckResult.UpToDate -> {
                    _uiState.update { state ->
                        state.copy(
                            appUpdate = state.appUpdate.copy(
                                isChecking = false,
                                hasCheckedOnce = true,
                                availableUpdate = null,
                                showUpdateDialog = false,
                                isError = false,
                                statusMessage = "Bạn đang dùng bản mới nhất (${outcome.latestTag}).",
                            ),
                            snackbarMessage = if (userInitiated) {
                                "Ứng dụng đang ở bản mới nhất (${outcome.latestTag})."
                            } else {
                                state.snackbarMessage
                            },
                        )
                    }
                }

                is UpdateCheckResult.Error -> {
                    _uiState.update { state ->
                        state.copy(
                            appUpdate = state.appUpdate.copy(
                                isChecking = false,
                                hasCheckedOnce = true,
                                isError = userInitiated,
                                statusMessage = if (userInitiated) outcome.message else state.appUpdate.statusMessage,
                            ),
                            snackbarMessage = if (userInitiated) outcome.message else state.snackbarMessage,
                        )
                    }
                }
            }
        }
    }

    fun openUpdateDialog() {
        if (_uiState.value.appUpdate.availableUpdate == null) return
        _uiState.update { state ->
            state.copy(appUpdate = state.appUpdate.copy(showUpdateDialog = true))
        }
    }

    fun dismissUpdateDialog() {
        _uiState.update { state ->
            state.copy(appUpdate = state.appUpdate.copy(showUpdateDialog = false))
        }
    }

    fun skipAvailableUpdate() {
        val tag = _uiState.value.appUpdate.availableUpdate?.tagName ?: return
        viewModelScope.launch {
            settingsRepository.setSkippedUpdateTag(tag)
            _uiState.update { state ->
                state.copy(
                    appUpdate = state.appUpdate.copy(showUpdateDialog = false),
                    snackbarMessage = "Đã bỏ qua thông báo cho bản $tag. Bạn vẫn có thể cập nhật trong Cài đặt.",
                )
            }
        }
    }

    fun getSttStatusName(): String = speechToTextProvider.displayName
    fun getMuxerStatusName(): String = mediaMuxer.displayName
    fun getTranslationProviderName(): String = translationProvider.displayName

    private fun cancelTranslationActive() {
        (translationProvider as? FreeGoogleTranslationProvider)?.cancelActive()
        (translationProvider as? MultiEngineTranslationProvider)?.cancelActive()
    }

    private fun cancelPreviousQuietly() {
        subtitleExtractor.cancelActive()
        cancelTranslationActive()
        activeJob?.cancel()
        activeJob = null
    }

    private fun clearCachedSourceVideo() {
        cachedSourceVideoUrl = null
        runCatching { cachedSourceVideoFile?.delete() }
        cachedSourceVideoFile = null
        runCatching { File(cacheRootDir, "source_video_cache").deleteRecursively() }
        liveDubJob?.cancel()
        liveDubJob = null
        clearLiveDubAudioCache()
    }

    override fun onCleared() {
        super.onCleared()
        updateCheckJob?.cancel()
        liveDubJob?.cancel()
        cancelPreviousQuietly()
        cancelDubbingInternal()
        clearCachedSourceVideo()
        ttsProvider.release()
    }

    private data class Quad(
        val kind: JobErrorKind,
        val title: String,
        val message: String,
        val failedVideoTitle: String?,
    )

    companion object {
        fun provideFactory(appContext: Context): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    val context = appContext.applicationContext
                    val httpClient = OkHttpClient.Builder()
                        .connectTimeout(20, TimeUnit.SECONDS)
                        .readTimeout(30, TimeUnit.SECONDS)
                        .writeTimeout(20, TimeUnit.SECONDS)
                        .followRedirects(true)
                        .build()

                    val settingsRepo = SettingsRepository(context)
                    val dictRepo = ExternalDictionaryRepository(context, httpClient)
                    val mlKitOffline = GoogleMlKitOfflineTranslator()
                    var preferYtDlpCache = false
                    var translationConfigCache = TranslationRuntimeConfig()
                    val innerTube = YouTubeInnerTubeExtractor(httpClient)
                    val ytDlp = YoutubeDlSubtitleExtractor(context, httpClient)
                    val compositeExtractor = CompositeSubtitleExtractor(
                        appContext = context,
                        innerTubeExtractor = innerTube,
                        youtubeDlExtractor = ytDlp,
                        preferYoutubeDlForYouTubeProvider = { preferYtDlpCache },
                    )
                    val multiTranslator = MultiEngineTranslationProvider(
                        httpClient = httpClient,
                        dictionaryRepository = dictRepo,
                        mlKitOfflineTranslator = mlKitOffline,
                        configProvider = { translationConfigCache },
                    )
                    val edgeNeuralTts = EdgeNeuralTtsProvider(context, httpClient)
                    val googleOnlineTts = GoogleTranslateTtsProvider(context, httpClient)
                    val androidTts = AndroidSystemTtsProvider(context)
                    val compositeTts = CompositeTtsProvider(edgeNeuralTts, googleOnlineTts, androidTts)

                    val vm = VietDubViewModel(
                        subtitleExtractor = compositeExtractor,
                        speechToTextProvider = PendingOfflineSttProvider(),
                        translationProvider = multiTranslator,
                        ttsProvider = compositeTts,
                        mediaMuxer = AndroidNativeMediaMuxer(),
                        settingsRepository = settingsRepo,
                        externalDictionaryRepository = dictRepo,
                        mlKitOfflineTranslator = mlKitOffline,
                        srtFileExporter = SrtFileExporter(context),
                        videoDubbingExporter = VideoDubbingExporter(context),
                        appUpdateChecker = AppUpdateChecker(httpClient),
                        cacheRootDir = context.cacheDir,
                        appContext = context,
                    )
                    vm.viewModelScope.launch {
                        settingsRepo.settingsFlow.collect { s ->
                            preferYtDlpCache = s.preferYoutubeDlForYouTube
                            translationConfigCache = TranslationRuntimeConfig(
                                mode = s.translationMode,
                                enabledEngineIds = s.enabledTranslationEngines,
                                useDictionaryBeforeApi = s.useDictionaryBeforeApi,
                                customLibreUrl = s.customLibreTranslateUrl,
                            )
                        }
                    }
                    return vm as T
                }
            }
        }
    }
}
