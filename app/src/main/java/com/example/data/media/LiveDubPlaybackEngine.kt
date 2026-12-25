package com.example.data.media

import android.media.AudioAttributes
import android.media.MediaPlayer
import com.example.domain.model.SubtitleCue
import java.io.File

/**
 * Bộ hàm thuần túy hỗ trợ đồng bộ phát lồng tiếng trực tiếp ("Xem ngay"):
 * - Xác định câu phụ đề đang hoạt động tại mốc thời gian phát hiện tại (ưu tiên câu mới nhất khi có chồng chéo).
 * - Tính mức âm lượng gốc theo cơ chế tự hạ (auto-ducking) và nhả mượt về 100% sau releaseMs.
 * - Hỗ trợ chế độ "Tự dừng cuối câu" (giống Language Reactor) và nhảy câu trước/sau.
 */
object LiveDubTimelineHelper {

    fun findActiveCue(positionMs: Long, cues: List<SubtitleCue>): SubtitleCue? {
        return findActiveCueWithWindows(positionMs, cues, emptyMap())
    }

    fun findActiveCueWithWindows(
        positionMs: Long,
        cues: List<SubtitleCue>,
        alignedWindows: Map<Int, CueTimingWindow>,
    ): SubtitleCue? {
        if (cues.isEmpty() || positionMs < 0L) return null
        var best: SubtitleCue? = null
        for (cue in cues) {
            val win = alignedWindows[cue.index]
            val start = win?.startMs ?: cue.startMs
            val end = win?.endMs ?: cue.endMs
            if (positionMs in start..end) {
                best = cue
            } else if (start > positionMs + 300L) {
                break
            }
        }
        return best
    }

    fun computeOriginalVolume(
        baseDuckVolume: Float,
        isDubSpeaking: Boolean,
        lastDubEndMs: Long?,
        currentPosMs: Long,
        releaseMs: Long,
    ): Float {
        val safeDuck = baseDuckVolume.coerceIn(0f, 1f)
        if (isDubSpeaking) return safeDuck
        if (lastDubEndMs == null) return 1.0f
        val elapsed = currentPosMs - lastDubEndMs
        if (elapsed < 0L) return 1.0f
        val safeRelease = releaseMs.coerceAtLeast(100L)
        if (elapsed >= safeRelease) return 1.0f
        val fraction = elapsed.toFloat() / safeRelease.toFloat()
        return (safeDuck + (1.0f - safeDuck) * fraction).coerceIn(0f, 1f)
    }

    fun shouldAutoPauseAtCueEnd(
        prevPosMs: Long,
        currentPosMs: Long,
        cue: SubtitleCue,
        autoPauseEnabled: Boolean,
    ): Boolean {
        if (!autoPauseEnabled) return false
        if (currentPosMs <= prevPosMs) return false
        // Tránh kích hoạt giả khi người dùng tua xa vượt qua nhiều giây
        if (currentPosMs - prevPosMs > 1200L) return false
        return prevPosMs < cue.endMs && currentPosMs >= cue.endMs
    }

    fun findNextCueStartMs(positionMs: Long, cues: List<SubtitleCue>): Long? {
        return cues.firstOrNull { it.startMs > positionMs + 150L }?.startMs
    }

    fun findPreviousCueStartMs(positionMs: Long, cues: List<SubtitleCue>): Long? {
        val active = findActiveCue(positionMs, cues)
        if (active != null && positionMs - active.startMs > 1200L) {
            return active.startMs
        }
        return cues.lastOrNull { it.startMs < positionMs - 250L }?.startMs ?: cues.firstOrNull()?.startMs
    }
}

/**
 * Bộ phát âm thanh giọng Việt riêng lẻ cho chế độ "Xem ngay" (không xuất MP4).
 * An toàn khi dừng/tua/giải phóng liên tục trong giao diện Compose.
 */
class LiveDubAudioPlayer {
    private var mediaPlayer: MediaPlayer? = null
    private var currentCueIndex: Int? = null
    private var currentPath: String? = null
    private var onCompleteCallback: ((Int) -> Unit)? = null
    private var currentSpeed: Float = 1.0f

    val isPlaying: Boolean
        get() = runCatching { mediaPlayer?.isPlaying == true }.getOrDefault(false)

    val activeCueIndex: Int?
        get() = if (isPlaying) currentCueIndex else null

    fun playCueWav(
        cueIndex: Int,
        wavFilePath: String,
        volume: Float,
        playbackSpeed: Float = 1.0f,
        onComplete: (Int) -> Unit,
    ): Boolean {
        val file = File(wavFilePath)
        if (!file.exists() || file.length() <= 44L) return false

        stop()
        val safeGain = volume.coerceIn(0f, 1.0f)
        val safeSpeed = playbackSpeed.coerceIn(0.5f, 6.0f)
        currentSpeed = safeSpeed
        onCompleteCallback = onComplete
        return runCatching {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(wavFilePath)
                setVolume(safeGain, safeGain)
                setOnCompletionListener {
                    val finishedIdx = currentCueIndex
                    currentCueIndex = null
                    currentPath = null
                    if (finishedIdx != null) {
                        onCompleteCallback?.invoke(finishedIdx)
                    }
                }
                setOnErrorListener { _, _, _ ->
                    val failedIdx = currentCueIndex
                    stop()
                    if (failedIdx != null) {
                        onCompleteCallback?.invoke(failedIdx)
                    }
                    true
                }
                prepare()
                if (kotlin.math.abs(safeSpeed - 1.0f) > 0.03f) {
                    runCatching {
                        playbackParams = playbackParams.setSpeed(safeSpeed)
                    }
                }
                start()
            }
            mediaPlayer = mp
            currentCueIndex = cueIndex
            currentPath = wavFilePath
            true
        }.getOrElse {
            stop()
            false
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val safeSpeed = speed.coerceIn(0.5f, 6.0f)
        if (kotlin.math.abs(currentSpeed - safeSpeed) <= 0.03f) return
        currentSpeed = safeSpeed
        val mp = mediaPlayer ?: return
        runCatching {
            if (mp.isPlaying) {
                mp.playbackParams = mp.playbackParams.setSpeed(safeSpeed)
            }
        }
    }

    fun setVolume(volume: Float) {
        val safeGain = volume.coerceIn(0f, 1.0f)
        runCatching {
            mediaPlayer?.setVolume(safeGain, safeGain)
        }
    }

    fun pause() {
        runCatching {
            if (mediaPlayer?.isPlaying == true) {
                mediaPlayer?.pause()
            }
        }
    }

    fun resume() {
        runCatching {
            val mp = mediaPlayer
            if (mp != null && currentCueIndex != null && !mp.isPlaying) {
                mp.start()
            }
        }
    }

    fun stop() {
        val mp = mediaPlayer
        mediaPlayer = null
        currentCueIndex = null
        currentPath = null
        if (mp != null) {
            runCatching {
                mp.setOnCompletionListener(null)
                mp.setOnErrorListener(null)
                if (mp.isPlaying) mp.stop()
                mp.release()
            }
        }
    }

    fun release() {
        onCompleteCallback = null
        stop()
    }
}
