package com.example.domain.provider

import com.example.domain.model.DubbedAudioSegment
import com.example.domain.model.ExtractedSubtitles
import com.example.domain.model.SubtitleCue
import com.example.domain.model.VietDubException
import com.example.domain.model.VoiceOption

/**
 * Khối 1: Trích xuất thông tin video và phụ đề có sẵn (InnerTube, youtubedl-android, v.v.).
 */
interface SubtitleExtractor {
    val id: String
    val displayName: String

    fun canHandle(url: String): Boolean

    suspend fun extract(
        url: String,
        preferredSourceLang: String?,
        onStatus: (String) -> Unit,
    ): ExtractedSubtitles

    fun cancelActive() {}
}

/**
 * Khối 2: Nhận dạng giọng nói sang phụ đề khi video không có sẵn phụ đề (Giai đoạn 4: Whisper offline).
 */
interface SpeechToTextProvider {
    val id: String
    val displayName: String
    val isReady: Boolean

    suspend fun transcribe(
        audioFilePath: String,
        languageHint: String?,
        onProgress: (progress: Float, statusMessage: String) -> Unit,
    ): List<SubtitleCue>
}

/**
 * Khối 3: Dịch danh sách phụ đề giữ nguyên mốc thời gian (GĐ1: Google Dịch miễn phí; GĐ5: tuỳ chọn trả phí).
 */
interface TranslationProvider {
    val id: String
    val displayName: String
    val requiresApiKey: Boolean

    suspend fun translateCues(
        cues: List<SubtitleCue>,
        sourceLang: String,
        targetLang: String,
        onProgress: (translatedCount: Int, totalCount: Int, statusMessage: String) -> Unit,
    ): List<SubtitleCue>
}

/**
 * Khối 4: Giọng đọc TTS (GĐ1: Android TTS nghe thử; GĐ2: tổng hợp âm thanh & giọng trực tuyến miễn phí).
 */
interface TtsProvider {
    val id: String
    val displayName: String
    val requiresApiKey: Boolean

    suspend fun listVoices(): List<VoiceOption>

    fun previewVoice(
        voice: VoiceOption,
        sampleText: String,
        onSpeakingStateChanged: (Boolean) -> Unit,
        onError: ((String) -> Unit)? = null,
    )

    fun stopPreview()

    suspend fun synthesizeToFile(
        text: String,
        voice: VoiceOption,
        speechRate: Float,
        outputFilePath: String,
    ): String

    fun release()
}

/**
 * Khối 5: Ghép tiếng lồng tiếng với video gốc và tự giảm âm gốc (GĐ2–GĐ3: FFmpegKit / Media3).
 */
interface MediaMuxer {
    val id: String
    val displayName: String
    val isReady: Boolean

    suspend fun muxDubbedVideo(
        videoPath: String,
        originalAudioVolume: Float,
        dubbedAudioVolume: Float,
        duckingReleaseMs: Long,
        segments: List<DubbedAudioSegment>,
        outputPath: String,
        onProgress: (Float) -> Unit,
    ): String
}

/**
 * Bản giữ chỗ trung thực cho Giai đoạn 4 (Whisper offline).
 */
class PendingOfflineSttProvider : SpeechToTextProvider {
    override val id: String = "whisper_offline_pending"
    override val displayName: String = "Nhận dạng giọng nói offline (Giai đoạn 4)"
    override val isReady: Boolean = false

    override suspend fun transcribe(
        audioFilePath: String,
        languageHint: String?,
        onProgress: (Float, String) -> Unit,
    ): List<SubtitleCue> {
        throw VietDubException.FeaturePendingStage(
            "Tự nhận dạng giọng nói offline (Whisper trên máy) sẽ được mở ở Giai đoạn 4. " +
                "Hiện tại bạn có thể dán bản chép lời hoặc chọn tệp .srt/.vtt có sẵn."
        )
    }
}

/**
 * Bản giữ chỗ trung thực cho Giai đoạn 2–3 (Ghép video & tự giảm âm gốc).
 */
class PendingMediaMuxer : MediaMuxer {
    override val id: String = "media_muxer_pending"
    override val displayName: String = "Ghép lồng tiếng MP4 (Giai đoạn 2–3)"
    override val isReady: Boolean = false

    override suspend fun muxDubbedVideo(
        videoPath: String,
        originalAudioVolume: Float,
        dubbedAudioVolume: Float,
        duckingReleaseMs: Long,
        segments: List<DubbedAudioSegment>,
        outputPath: String,
        onProgress: (Float) -> Unit,
    ): String {
        throw VietDubException.FeaturePendingStage(
            "Tính năng ghép giọng lồng tiếng vào video MP4 sẽ được bổ sung ở Giai đoạn 2."
        )
    }
}
