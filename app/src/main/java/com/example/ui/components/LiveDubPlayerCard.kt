package com.example.ui.components

import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.data.media.LiveDubAudioPlayer
import com.example.data.media.LiveDubTimelineHelper
import com.example.data.subtitle.SrtVttParser
import com.example.domain.model.ResultDisplayMode
import com.example.domain.model.SubtitleCue
import com.example.ui.state.LiveDubUiState
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.VietDubAccent
import com.example.ui.theme.VietDubBorder
import com.example.ui.theme.VietDubBorderActive
import com.example.ui.theme.VietDubCyan
import com.example.ui.theme.VietDubDanger
import com.example.ui.theme.VietDubOnAccent
import com.example.ui.theme.VietDubSelected
import com.example.ui.theme.VietDubSurface
import com.example.ui.theme.VietDubSurface2
import com.example.ui.theme.VietDubTextMuted
import com.example.ui.theme.VietDubTextPrimary
import com.example.ui.theme.VietDubTextSecondary
import com.example.ui.theme.VietDubWarning
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.roundToInt

/**
 * Khối phát lồng tiếng trực tiếp ("Xem ngay") không cần xuất tệp MP4:
 * - Dùng TextureView + MediaPlayer gốc của Android để phát mượt trong danh sách cuộn.
 * - Đồng bộ luồng giọng Việt song song theo mốc thời gian, tự hạ âm gốc (auto-ducking) và nhả mượt khi ngưng nói.
 * - Hỗ trợ tua/tạm dừng tức thì, nhảy câu trước/sau, tự dừng cuối câu, và chuyển nhanh sang "Xuất MP4" bất kỳ lúc nào.
 */
@Composable
fun LiveDubPlayerPanel(
    liveDub: LiveDubUiState,
    cues: List<SubtitleCue>,
    displayMode: ResultDisplayMode,
    originalAudioVolume: Float,
    dubbedAudioVolume: Float,
    duckingReleaseMs: Long,
    dubbedSpeechSpeed: Float = 1.0f,
    onAutoPauseChange: (Boolean) -> Unit,
    onSkipAmbientChange: (Boolean) -> Unit,
    onRegenerateAudio: () -> Unit,
    onCancelPreparation: () -> Unit,
    onClosePlayer: () -> Unit,
    onSwitchToExportMp4: () -> Unit,
    onPickLocalVideo: () -> Unit,
    onPlaybackError: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val dubAudioPlayer = remember { LiveDubAudioPlayer() }
    var videoPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var pendingSurface by remember { mutableStateOf<Surface?>(null) }
    var isVideoPrepared by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var currentPosMs by remember { mutableLongStateOf(0L) }
    var prevPosMs by remember { mutableLongStateOf(0L) }
    var activeCue by remember { mutableStateOf<SubtitleCue?>(null) }
    var lastTriggeredCueIdx by remember { mutableStateOf<Int?>(null) }
    var lastDubEndMs by remember { mutableStateOf<Long?>(null) }
    var videoAspectRatio by remember { mutableFloatStateOf(16f / 9f) }
    var sliderDragFraction by remember { mutableStateOf<Float?>(null) }
    var playerReloadKey by remember { mutableIntStateOf(0) }

    val latestLiveDub by rememberUpdatedState(liveDub)
    val latestCues by rememberUpdatedState(cues)
    val latestOrigVol by rememberUpdatedState(originalAudioVolume)
    val latestDubVol by rememberUpdatedState(dubbedAudioVolume)
    val latestReleaseMs by rememberUpdatedState(duckingReleaseMs)
    val latestDubSpeed by rememberUpdatedState(dubbedSpeechSpeed)
    val latestOnPlaybackError by rememberUpdatedState(onPlaybackError)

    DisposableEffect(Unit) {
        onDispose {
            dubAudioPlayer.release()
            runCatching {
                videoPlayer?.stop()
                videoPlayer?.release()
            }
            videoPlayer = null
            runCatching { pendingSurface?.release() }
            pendingSurface = null
        }
    }

    // Khởi tạo / nạp lại MediaPlayer mỗi khi nguồn video thay đổi
    LaunchedEffect(liveDub.videoSourceUri, playerReloadKey) {
        val uriStr = liveDub.videoSourceUri
        isVideoPrepared = false
        isPlaying = false
        durationMs = 0L
        currentPosMs = 0L
        prevPosMs = 0L
        activeCue = null
        lastTriggeredCueIdx = null
        lastDubEndMs = null
        dubAudioPlayer.stop()

        runCatching {
            videoPlayer?.setOnPreparedListener(null)
            videoPlayer?.setOnErrorListener(null)
            videoPlayer?.setOnCompletionListener(null)
            videoPlayer?.stop()
            videoPlayer?.release()
        }
        videoPlayer = null

        if (uriStr.isNullOrBlank()) return@LaunchedEffect

        val mp = MediaPlayer()
        runCatching {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            when {
                uriStr.startsWith("content://", ignoreCase = true) -> {
                    mp.setDataSource(context, Uri.parse(uriStr))
                }
                uriStr.startsWith("file://", ignoreCase = true) -> {
                    mp.setDataSource(context, Uri.parse(uriStr))
                }
                uriStr.startsWith("/") && File(uriStr).exists() -> {
                    mp.setDataSource(uriStr)
                }
                else -> {
                    mp.setDataSource(uriStr)
                }
            }
            pendingSurface?.let { surface ->
                if (surface.isValid) mp.setSurface(surface)
            }
            mp.setOnVideoSizeChangedListener { _, w, h ->
                if (w > 0 && h > 0) {
                    videoAspectRatio = (w.toFloat() / h.toFloat()).coerceIn(0.6f, 2.4f)
                }
            }
            mp.setOnPreparedListener { prepared ->
                val dur = prepared.duration.toLong().coerceAtLeast(0L)
                durationMs = dur
                isVideoPrepared = true
                // Bắt đầu phát tự động khi đã sẵn sàng
                runCatching {
                    prepared.start()
                    isPlaying = true
                }
            }
            mp.setOnCompletionListener {
                isPlaying = false
                dubAudioPlayer.stop()
            }
            mp.setOnErrorListener { _, _, _ ->
                isPlaying = false
                isVideoPrepared = false
                dubAudioPlayer.stop()
                latestOnPlaybackError("Không phát trực tiếp được luồng video này. Bạn có thể chuyển sang \"Xuất MP4\" hoặc chọn tệp trên máy.")
                true
            }
            mp.prepareAsync()
            videoPlayer = mp
        }.onFailure { err ->
            runCatching { mp.release() }
            latestOnPlaybackError("Lỗi mở video trực tiếp (${err.message ?: "không rõ"}). Bạn có thể chuyển sang \"Xuất MP4\".")
        }
    }

    // Đồng bộ thời gian thực giữa video gốc và luồng giọng Việt + auto-ducking
    LaunchedEffect(isVideoPrepared, isPlaying) {
        if (!isVideoPrepared) return@LaunchedEffect
        while (true) {
            val mp = videoPlayer
            if (mp != null) {
                val pos = runCatching { mp.currentPosition.toLong().coerceAtLeast(0L) }.getOrDefault(currentPosMs)
                val cue = LiveDubTimelineHelper.findActiveCueWithWindows(
                    positionMs = pos,
                    cues = latestCues,
                    alignedWindows = latestLiveDub.alignedCueWindows,
                )

                // Tự dừng cuối câu (kiểu Language Reactor)
                val currentActive = activeCue
                if (
                    isPlaying &&
                    currentActive != null &&
                    LiveDubTimelineHelper.shouldAutoPauseAtCueEnd(
                        prevPosMs = prevPosMs,
                        currentPosMs = pos,
                        cue = currentActive,
                        autoPauseEnabled = latestLiveDub.autoPauseAfterCue,
                    )
                ) {
                    runCatching { mp.pause() }
                    dubAudioPlayer.pause()
                    isPlaying = false
                    currentPosMs = currentActive.endMs
                    prevPosMs = currentActive.endMs
                    break
                }

                prevPosMs = currentPosMs
                currentPosMs = pos
                activeCue = cue

                if (isPlaying) {
                    val liveRelativeSpeed = latestDubSpeed.coerceIn(0.6f, 4.0f)
                    if (cue != null) {
                        val wavPath = latestLiveDub.readyCueAudioPaths[cue.index]
                        if (wavPath != null && lastTriggeredCueIdx != cue.index) {
                            val started = dubAudioPlayer.playCueWav(
                                cueIndex = cue.index,
                                wavFilePath = wavPath,
                                volume = latestDubVol,
                                playbackSpeed = if (liveRelativeSpeed > 1.03f || liveRelativeSpeed < 0.97f) {
                                    // Chỉ nhân nhẹ nếu user tự kéo thanh tốc độ khác 1.0x lúc đang xem
                                    val synthesizedSpeed = latestLiveDub.cueSpeedMultipliers[cue.index] ?: 1.0f
                                    if (synthesizedSpeed > 1.05f) 1.0f else liveRelativeSpeed
                                } else {
                                    1.0f
                                },
                                onComplete = { _ ->
                                    lastDubEndMs = runCatching { mp.currentPosition.toLong() }.getOrDefault(pos)
                                },
                            )
                            if (started) {
                                lastTriggeredCueIdx = cue.index
                            }
                        }
                    } else if (!dubAudioPlayer.isPlaying && lastTriggeredCueIdx != null) {
                        lastTriggeredCueIdx = null
                    }

                    val speaking = dubAudioPlayer.isPlaying
                    dubAudioPlayer.setVolume(latestDubVol)
                    if (speaking && cue != null) {
                        val synthesizedSpeed = latestLiveDub.cueSpeedMultipliers[cue.index] ?: 1.0f
                        if (synthesizedSpeed <= 1.05f) {
                            dubAudioPlayer.setPlaybackSpeed(liveRelativeSpeed)
                        }
                    }
                    val targetOrigVol = LiveDubTimelineHelper.computeOriginalVolume(
                        baseDuckVolume = latestOrigVol,
                        isDubSpeaking = speaking,
                        lastDubEndMs = lastDubEndMs,
                        currentPosMs = pos,
                        releaseMs = latestReleaseMs,
                    )
                    runCatching { mp.setVolume(targetOrigVol, targetOrigVol) }
                }
            }
            delay(if (isPlaying) 60L else 180L)
        }
    }

    val seekToPosition: (Long) -> Unit = { targetMs ->
        val safeTarget = targetMs.coerceIn(0L, durationMs.coerceAtLeast(targetMs.coerceAtLeast(0L)))
        dubAudioPlayer.stop()
        lastTriggeredCueIdx = null
        lastDubEndMs = null
        prevPosMs = safeTarget
        currentPosMs = safeTarget
        runCatching { videoPlayer?.seekTo(safeTarget.toInt()) }
        activeCue = LiveDubTimelineHelper.findActiveCueWithWindows(
            positionMs = safeTarget,
            cues = cues,
            alignedWindows = latestLiveDub.alignedCueWindows,
        )
    }

    val togglePlayPause: () -> Unit = {
        val mp = videoPlayer
        if (mp != null && isVideoPrepared) {
            if (isPlaying) {
                runCatching { mp.pause() }
                dubAudioPlayer.pause()
                isPlaying = false
            } else {
                runCatching { mp.start() }
                dubAudioPlayer.resume()
                isPlaying = true
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(VietDubSurface2)
            .border(1.dp, VietDubBorderActive, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Thanh trạng thái đầu khung phát
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    text = if (liveDub.totalDubbableCount > 0) {
                        "Giọng Việt: ${liveDub.readyCueAudioPaths.size}/${liveDub.totalDubbableCount} câu"
                    } else {
                        "Đang chuẩn bị"
                    },
                    containerColor = VietDubSelected,
                    contentColor = if (liveDub.isSynthesizing) VietDubCyan else VietDubAccent,
                )
                val curSpeed = activeCue?.let { liveDub.cueSpeedMultipliers[it.index] }
                if (curSpeed != null) {
                    StatusPill(
                        text = String.format(java.util.Locale.US, "%.1fx", curSpeed),
                        containerColor = VietDubSurface,
                        contentColor = if (curSpeed >= 1.5f) VietDubWarning else VietDubCyan,
                    )
                }
            }

            IconButton(
                onClick = {
                    dubAudioPlayer.stop()
                    runCatching { videoPlayer?.pause() }
                    isPlaying = false
                    onClosePlayer()
                },
                modifier = Modifier.testTag("live_dub_close_button"),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Đóng trình phát Xem ngay",
                    tint = VietDubTextSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        // Khung hình video + phụ đề Việt trực tiếp
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(videoAspectRatio.coerceIn(1.2f, 2.1f))
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (!liveDub.videoSourceUri.isNullOrBlank()) {
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).apply {
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                                    val newSurface = Surface(st)
                                    pendingSurface = newSurface
                                    runCatching { videoPlayer?.setSurface(newSurface) }
                                }

                                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = Unit

                                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                    runCatching { videoPlayer?.setSurface(null) }
                                    runCatching { pendingSurface?.release() }
                                    pendingSurface = null
                                    return true
                                }

                                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Lớp phủ chờ / lỗi
            when {
                liveDub.errorMessage != null -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xD9070B09))
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                    ) {
                        Text(
                            text = liveDub.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = VietDubDanger,
                            textAlign = TextAlign.Center,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onSwitchToExportMp4,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("live_error_switch_mp4_button"),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = VietDubAccent,
                                    contentColor = VietDubOnAccent,
                                ),
                            ) {
                                Icon(Icons.Default.Movie, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Chuyển sang Xuất MP4")
                            }
                            OutlinedButton(
                                onClick = onPickLocalVideo,
                                modifier = Modifier.heightIn(min = 48.dp),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, VietDubBorderActive),
                            ) {
                                Icon(Icons.Default.VideoFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Chọn video")
                            }
                        }
                    }
                }

                liveDub.isPreparingVideo || !isVideoPrepared -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xCC070B09))
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                    ) {
                        CircularProgressIndicator(
                            color = VietDubAccent,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(28.dp),
                        )
                        Text(
                            text = liveDub.statusMessage.ifBlank { "Đang mở luồng video..." },
                            style = MaterialTheme.typography.bodySmall,
                            color = VietDubTextPrimary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }

            // Phụ đề trực tiếp đè gọn ở cạnh dưới video
            val currentSubtitle = activeCue
            if (isVideoPrepared && currentSubtitle != null && liveDub.errorMessage == null) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xC9070B09))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = currentSubtitle.translatedText.ifBlank { currentSubtitle.originalText },
                        style = MaterialTheme.typography.bodyMedium,
                        color = VietDubTextPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (displayMode == ResultDisplayMode.BILINGUAL && currentSubtitle.originalText.isNotBlank()) {
                        Text(
                            text = currentSubtitle.originalText,
                            style = MaterialTheme.typography.labelSmall,
                            color = VietDubTextSecondary,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // Thanh tua & thời gian
        Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
            val shownFraction = sliderDragFraction ?: if (durationMs > 0L) {
                (currentPosMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            } else 0f
            Slider(
                value = shownFraction,
                onValueChange = { sliderDragFraction = it },
                onValueChangeFinished = {
                    val targetFrac = sliderDragFraction
                    sliderDragFraction = null
                    if (targetFrac != null && durationMs > 0L) {
                        seekToPosition((targetFrac * durationMs).toLong())
                    }
                },
                enabled = isVideoPrepared && durationMs > 0L,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("live_dub_seek_slider"),
                colors = SliderDefaults.colors(
                    thumbColor = VietDubAccent,
                    activeTrackColor = VietDubAccent,
                    inactiveTrackColor = VietDubSurface,
                ),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = SrtVttParser.formatTimestampShort(currentPosMs),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = VietDubCyan,
                )
                val cueLabel = activeCue?.let {
                    if (liveDub.readyCueAudioPaths.containsKey(it.index)) "Đang đọc #${it.index}"
                    else "Đang tạo giọng #${it.index}..."
                } ?: if (isPlaying) "Âm gốc 100%" else "Tạm dừng"
                Text(
                    text = cueLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (activeCue != null && !liveDub.readyCueAudioPaths.containsKey(activeCue!!.index)) {
                        VietDubWarning
                    } else {
                        VietDubTextSecondary
                    },
                )
                Text(
                    text = SrtVttParser.formatTimestampShort(durationMs),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = VietDubTextSecondary,
                )
            }
            if (liveDub.alignmentLabel.isNotBlank()) {
                Text(
                    text = liveDub.alignmentLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (liveDub.isAudioAligned) VietDubAccent else VietDubTextMuted,
                )
            }
        }

        // Hàng nút điều khiển chính (Câu trước / Phát–Tạm dừng / Câu sau)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    val prev = LiveDubTimelineHelper.findPreviousCueStartMs(currentPosMs, cues)
                    if (prev != null) seekToPosition(prev)
                },
                enabled = isVideoPrepared && cues.isNotEmpty(),
                modifier = Modifier.testTag("live_dub_prev_cue_button"),
            ) {
                Icon(
                    imageVector = Icons.Default.SkipPrevious,
                    contentDescription = "Lùi về câu trước",
                    tint = VietDubTextPrimary,
                    modifier = Modifier.size(26.dp),
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Button(
                onClick = togglePlayPause,
                enabled = isVideoPrepared,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("live_dub_play_pause_button"),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VietDubAccent,
                    contentColor = VietDubOnAccent,
                    disabledContainerColor = VietDubSurface,
                    disabledContentColor = VietDubTextMuted,
                ),
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "Tạm dừng" else "Phát tiếp",
                    modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (isPlaying) "Tạm dừng" else "Phát")
            }

            Spacer(modifier = Modifier.width(12.dp))

            IconButton(
                onClick = {
                    val next = LiveDubTimelineHelper.findNextCueStartMs(currentPosMs, cues)
                    if (next != null) seekToPosition(next)
                },
                enabled = isVideoPrepared && cues.isNotEmpty(),
                modifier = Modifier.testTag("live_dub_next_cue_button"),
            ) {
                Icon(
                    imageVector = Icons.Default.SkipNext,
                    contentDescription = "Sang câu tiếp theo",
                    tint = VietDubTextPrimary,
                    modifier = Modifier.size(26.dp),
                )
            }
        }

        // Tiến trình tạo giọng nền
        if (liveDub.isSynthesizing) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = liveDub.statusMessage.ifBlank { "Đang tạo giọng nền..." },
                        style = MaterialTheme.typography.labelSmall,
                        color = VietDubCyan,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${(liveDub.synthesisFraction * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = VietDubCyan,
                    )
                }
                LinearProgressIndicator(
                    progress = { liveDub.synthesisFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = VietDubAccent,
                    trackColor = VietDubSurface,
                )
            }
        } else if (liveDub.statusMessage.isNotBlank() && liveDub.errorMessage == null) {
            Text(
                text = liveDub.statusMessage,
                style = MaterialTheme.typography.labelSmall,
                color = VietDubAccent,
            )
        }

        // 2 công tắc học từ Language Reactor & lọc tạp âm
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(VietDubSurface)
                .border(1.dp, VietDubBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "Tự dừng cuối câu",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextPrimary,
                )
                Text(
                    text = "Dừng lại sau mỗi câu để bạn đọc phụ đề kịp.",
                    style = MaterialTheme.typography.labelSmall,
                    color = VietDubTextMuted,
                )
            }
            Switch(
                checked = liveDub.autoPauseAfterCue,
                onCheckedChange = onAutoPauseChange,
                modifier = Modifier.testTag("live_dub_auto_pause_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VietDubOnAccent,
                    checkedTrackColor = VietDubAccent,
                    uncheckedThumbColor = VietDubTextSecondary,
                    uncheckedTrackColor = VietDubSurface2,
                ),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(VietDubSurface)
                .border(1.dp, VietDubBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "Bỏ qua tiếng ồn / nhạc nền",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextPrimary,
                )
                Text(
                    text = "Không đọc các chú thích môi trường như nhạc, thở khò khè.",
                    style = MaterialTheme.typography.labelSmall,
                    color = VietDubTextMuted,
                )
            }
            Switch(
                checked = liveDub.skipAmbientCues,
                onCheckedChange = onSkipAmbientChange,
                modifier = Modifier.testTag("live_dub_skip_ambient_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VietDubOnAccent,
                    checkedTrackColor = VietDubAccent,
                    uncheckedThumbColor = VietDubTextSecondary,
                    uncheckedTrackColor = VietDubSurface2,
                ),
            )
        }

        // Hàng nút phụ: Tạo lại giọng / Dừng tạo nền + Lưu thành MP4 (chuyển sang chế độ dự phòng)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (liveDub.isSynthesizing) {
                OutlinedButton(
                    onClick = onCancelPreparation,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("live_dub_stop_synth_button"),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, VietDubDanger),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = VietDubSurface,
                        contentColor = VietDubDanger,
                    ),
                ) {
                    Text("Dừng tạo nền")
                }
            } else {
                OutlinedButton(
                    onClick = {
                        playerReloadKey++
                        onRegenerateAudio()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("live_dub_regenerate_button"),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, VietDubBorderActive),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = VietDubSurface,
                        contentColor = VietDubTextPrimary,
                    ),
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Tạo lại giọng")
                }
            }

            OutlinedButton(
                onClick = {
                    dubAudioPlayer.stop()
                    runCatching { videoPlayer?.pause() }
                    isPlaying = false
                    onSwitchToExportMp4()
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("live_dub_switch_to_mp4_button"),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, VietDubAccent),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = VietDubSelected,
                    contentColor = VietDubAccent,
                ),
            ) {
                Icon(Icons.Default.Movie, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Lưu thành MP4")
            }
        }
    }
}
