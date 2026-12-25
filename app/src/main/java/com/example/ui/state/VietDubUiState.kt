package com.example.ui.state

import com.example.data.storage.UserSettings
import com.example.data.update.AppUpdateInfo
import com.example.domain.model.CharacterRole
import com.example.domain.model.DubbingOutputMode
import com.example.domain.model.ExternalDictionaryStats
import com.example.domain.model.InputSourceTab
import com.example.domain.model.OfflineGoogleModelUiState
import com.example.domain.model.ResultDisplayMode
import com.example.domain.model.SrtExportMode
import com.example.domain.model.SubtitleCue
import com.example.domain.model.VideoMetadata
import com.example.domain.model.VoiceOption

enum class AppTab(val label: String) {
    HOME("Trang chủ"),
    PROCESSING("Đang xử lý"),
    RESULT("Kết quả"),
    SETTINGS("Cài đặt"),
}

enum class ProcessingStep(val stepNumber: Int, val title: String) {
    EXTRACT_SUBTITLES(1, "Lấy phụ đề nguồn"),
    NORMALIZE_TIMESTAMPS(2, "Chuẩn hóa mốc thời gian"),
    TRANSLATE_CUES(3, "Dịch sang tiếng Việt"),
}

enum class JobErrorKind {
    NONE,
    INVALID_URL,
    NO_SUBTITLES,
    NO_NETWORK,
    RATE_LIMITED,
    CANCELLED,
    GENERAL,
}

data class ProcessingUiState(
    val isRunning: Boolean = false,
    val currentStep: ProcessingStep? = null,
    val completedSteps: Set<ProcessingStep> = emptySet(),
    val statusMessage: String = "",
    val activeExtractorLabel: String = "",
    val sourceSummary: String = "",
    val translatedCount: Int = 0,
    val totalCount: Int = 0,
    val errorKind: JobErrorKind = JobErrorKind.NONE,
    val errorTitle: String = "",
    val errorMessage: String = "",
    val lastFailedVideoTitle: String? = null,
) {
    val hasError: Boolean get() = errorKind != JobErrorKind.NONE
    val progressFraction: Float?
        get() = if (totalCount > 0) (translatedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f) else null
}

data class LiveDubUiState(
    val isActive: Boolean = false,
    val isPreparingVideo: Boolean = false,
    val videoSourceUri: String? = null,
    val isLocalFileSource: Boolean = false,
    val isSynthesizing: Boolean = false,
    val synthesizedCount: Int = 0,
    val totalDubbableCount: Int = 0,
    val readyCueAudioPaths: Map<Int, String> = emptyMap(),
    val cueSpeedMultipliers: Map<Int, Float> = emptyMap(),
    val alignedCueWindows: Map<Int, com.example.data.media.CueTimingWindow> = emptyMap(),
    val isAudioAligned: Boolean = false,
    val alignmentLabel: String = "",
    val autoPauseAfterCue: Boolean = false,
    val skipAmbientCues: Boolean = true,
    val statusMessage: String = "",
    val errorMessage: String? = null,
) {
    val synthesisFraction: Float
        get() = if (totalDubbableCount > 0) {
            (synthesizedCount.toFloat() / totalDubbableCount.toFloat()).coerceIn(0f, 1f)
        } else 0f
}

data class ResultUiState(
    val metadata: VideoMetadata? = null,
    val cues: List<SubtitleCue> = emptyList(),
    val characters: List<CharacterRole> = emptyList(),
    val extractorUsed: String = "",
    val searchQuery: String = "",
    val displayMode: ResultDisplayMode = ResultDisplayMode.BILINGUAL,
    val exportMode: SrtExportMode = SrtExportMode.VIETNAMESE_ONLY,
    val dubbingOutputMode: DubbingOutputMode = DubbingOutputMode.LIVE_PREVIEW,
    val liveDub: LiveDubUiState = LiveDubUiState(),
    val isExporting: Boolean = false,
    val lastSavedLocation: String? = null,
    val isDubbingMp4: Boolean = false,
    val mp4Progress: Float = 0f,
    val mp4StatusMessage: String = "",
    val originalAudioVolume: Float = 0.25f,
    val dubbedAudioVolume: Float = 1.0f,
    val duckingReleaseMs: Long = 500L,
    val dubbedSpeechSpeed: Float = 1.0f,
    val autoFitSpeechSpeed: Boolean = true,
    val selectedLocalVideoUri: String? = null,
    val selectedLocalVideoName: String? = null,
    val lastSavedMp4Location: String? = null,
) {
    val hasResult: Boolean get() = cues.isNotEmpty()
    val hasSourceUrl: Boolean get() = !metadata?.sourceUrl.isNullOrBlank()
    val canStartDubbingOrLive: Boolean
        get() = hasSourceUrl || !selectedLocalVideoUri.isNullOrBlank()

    val filteredCues: List<SubtitleCue>
        get() {
            val q = searchQuery.trim()
            if (q.isEmpty()) return cues
            return cues.filter {
                it.translatedText.contains(q, ignoreCase = true) ||
                    it.originalText.contains(q, ignoreCase = true)
            }
        }
}

data class AppUpdateUiState(
    val isChecking: Boolean = false,
    val hasCheckedOnce: Boolean = false,
    val availableUpdate: AppUpdateInfo? = null,
    val showUpdateDialog: Boolean = false,
    val statusMessage: String = "",
    val isError: Boolean = false,
    val currentVersionLabel: String = "v1.0",
)

data class VietDubUiState(
    val currentTab: AppTab = AppTab.HOME,
    val inputTab: InputSourceTab = InputSourceTab.VIDEO_LINK,
    val urlInput: String = "",
    val detectedPlatform: String = "",
    val sharedLinkBanner: String? = null,
    val manualTranscriptInput: String = "",
    val importedFileName: String? = null,
    val settings: UserSettings = UserSettings(),
    val dictionaryStats: ExternalDictionaryStats = ExternalDictionaryStats(),
    val offlineGoogleModel: OfflineGoogleModelUiState = OfflineGoogleModelUiState(),
    val availableVoices: List<VoiceOption> = emptyList(),
    val isPreviewingVoice: Boolean = false,
    val previewingVoiceId: String? = null,
    val previewErrorMessage: String? = null,
    val processing: ProcessingUiState = ProcessingUiState(),
    val result: ResultUiState = ResultUiState(),
    val appUpdate: AppUpdateUiState = AppUpdateUiState(),
    val snackbarMessage: String? = null,
)
