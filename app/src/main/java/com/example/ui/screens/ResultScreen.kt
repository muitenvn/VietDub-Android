package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.subtitle.SrtVttParser
import com.example.domain.model.CharacterRole
import com.example.domain.model.DubbingOutputMode
import com.example.domain.model.ResultDisplayMode
import com.example.domain.model.SrtExportMode
import com.example.domain.model.SubtitleCue
import com.example.domain.model.VideoMetadata
import com.example.domain.model.VoiceOption
import com.example.ui.components.CharacterCastCard
import com.example.ui.components.LiveDubPlayerPanel
import com.example.ui.components.SpeakerAssignChip
import com.example.ui.components.StatusPill
import com.example.ui.components.TonalFlatCard
import com.example.ui.components.TonalSegmentedRow
import com.example.ui.state.ResultUiState
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.VietDubAccent
import com.example.ui.theme.VietDubBg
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
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
fun ResultScreen(
    result: ResultUiState,
    availableVoices: List<VoiceOption>,
    isPreviewingVoice: Boolean,
    previewingVoiceId: String?,
    previewErrorMessage: String? = null,
    onSearchQueryChange: (String) -> Unit,
    onDisplayModeChange: (ResultDisplayMode) -> Unit,
    onExportModeChange: (SrtExportMode) -> Unit,
    onQuickSaveSrt: () -> Unit,
    onSaveSrtWithSaf: () -> Unit,
    onAddCharacter: () -> Unit,
    onRemoveCharacter: (String) -> Unit,
    onSelectCharacterVoice: (roleId: String, voiceId: String) -> Unit,
    onCycleCueSpeaker: (cueIndex: Int) -> Unit,
    onAutoSplitRoles: () -> Unit,
    onUnifySingleRole: () -> Unit,
    onPreviewVoice: (VoiceOption) -> Unit,
    onOriginalVolumeChange: (Float) -> Unit,
    onDubbedVolumeChange: (Float) -> Unit,
    onDuckingReleaseMsChange: (Long) -> Unit,
    onDubbedSpeechSpeedChange: (Float) -> Unit,
    onAutoFitSpeechSpeedChange: (Boolean) -> Unit,
    onPickLocalVideo: () -> Unit,
    onClearLocalVideo: () -> Unit,
    onDubbingOutputModeChange: (DubbingOutputMode) -> Unit,
    onStartLiveDub: (forceRegenerateAudio: Boolean) -> Unit,
    onLiveAutoPauseChange: (Boolean) -> Unit,
    onLiveSkipAmbientChange: (Boolean) -> Unit,
    onCancelLiveDubPrep: () -> Unit,
    onCloseLiveDub: () -> Unit,
    onSwitchLiveToExportMp4: () -> Unit,
    onLivePlaybackError: (String?) -> Unit,
    onStartDubbingMp4: () -> Unit,
    onCancelDubbingMp4: () -> Unit,
    onGoToHome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(VietDubBg),
        contentAlignment = Alignment.TopCenter,
    ) {
        if (!result.hasResult) {
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = "Kết quả",
                    style = MaterialTheme.typography.headlineMedium,
                    color = VietDubTextPrimary,
                )
                TonalFlatCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Subtitles,
                            contentDescription = null,
                            tint = VietDubTextMuted,
                            modifier = Modifier.size(40.dp),
                        )
                        Text(
                            text = "Chưa có phụ đề nào được dịch",
                            style = MaterialTheme.typography.titleMedium,
                            color = VietDubTextPrimary,
                        )
                        Text(
                            text = "Sau khi dịch xong, bảng song ngữ và nút xuất tệp .srt sẽ xuất hiện tại đây.",
                            style = MaterialTheme.typography.bodySmall,
                            color = VietDubTextSecondary,
                        )
                        OutlinedButton(
                            onClick = onGoToHome,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("result_go_home_button"),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, VietDubBorderActive),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = VietDubSurface2,
                                contentColor = VietDubAccent,
                            ),
                        ) {
                            Text("Bắt đầu ở Trang chủ")
                        }
                    }
                }
            }
        } else {
            val filtered = result.filteredCues

            LazyColumn(
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Thông tin video & nguồn phụ đề
                item(key = "header_meta") {
                    VideoSummaryCard(
                        metadata = result.metadata,
                        cueCount = result.cues.size,
                        extractorUsed = result.extractorUsed,
                    )
                }

                // Khối xuất tệp .srt (Tiếng Việt / Song ngữ)
                item(key = "export_card") {
                    ExportSrtCard(
                        exportMode = result.exportMode,
                        isExporting = result.isExporting,
                        lastSavedLocation = result.lastSavedLocation,
                        onExportModeChange = onExportModeChange,
                        onQuickSaveSrt = onQuickSaveSrt,
                        onSaveSrtWithSaf = onSaveSrtWithSaf,
                    )
                }

                // Khối phân vai giọng đọc riêng cho từng nhân vật
                item(key = "character_cast_card") {
                    val cueCountBySpeaker = result.cues.groupingBy { it.speakerId }.eachCount()
                    CharacterCastCard(
                        characters = result.characters,
                        cueCountBySpeaker = cueCountBySpeaker,
                        availableVoices = availableVoices,
                        isPreviewingVoice = isPreviewingVoice,
                        previewingVoiceId = previewingVoiceId,
                        previewErrorMessage = previewErrorMessage,
                        isBusy = result.isDubbingMp4,
                        canAutoSplit = result.cues.size >= 2,
                        onAddCharacter = onAddCharacter,
                        onRemoveCharacter = onRemoveCharacter,
                        onSelectCharacterVoice = onSelectCharacterVoice,
                        onPreviewVoice = onPreviewVoice,
                        onAutoSplitRoles = onAutoSplitRoles,
                        onUnifySingleRole = onUnifySingleRole,
                    )
                }

                // Khối phát lồng tiếng trực tiếp (Xem ngay) hoặc xuất video lồng tiếng (.mp4)
                item(key = "dubbing_mp4_card") {
                    DubbingMp4Card(
                        result = result,
                        onOriginalVolumeChange = onOriginalVolumeChange,
                        onDubbedVolumeChange = onDubbedVolumeChange,
                        onDuckingReleaseMsChange = onDuckingReleaseMsChange,
                        onDubbedSpeechSpeedChange = onDubbedSpeechSpeedChange,
                        onAutoFitSpeechSpeedChange = onAutoFitSpeechSpeedChange,
                        onPickLocalVideo = onPickLocalVideo,
                        onClearLocalVideo = onClearLocalVideo,
                        onDubbingOutputModeChange = onDubbingOutputModeChange,
                        onStartLiveDub = onStartLiveDub,
                        onLiveAutoPauseChange = onLiveAutoPauseChange,
                        onLiveSkipAmbientChange = onLiveSkipAmbientChange,
                        onCancelLiveDubPrep = onCancelLiveDubPrep,
                        onCloseLiveDub = onCloseLiveDub,
                        onSwitchLiveToExportMp4 = onSwitchLiveToExportMp4,
                        onLivePlaybackError = onLivePlaybackError,
                        onStartDubbingMp4 = onStartDubbingMp4,
                        onCancelDubbingMp4 = onCancelDubbingMp4,
                    )
                }

                // Thanh tìm kiếm + chuyển chế độ xem Song ngữ / Chỉ tiếng Việt
                item(key = "controls") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = result.searchQuery,
                            onValueChange = onSearchQueryChange,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("result_search_input"),
                            placeholder = {
                                Text(
                                    text = "Tìm kiếm câu gốc hoặc bản dịch tiếng Việt...",
                                    color = VietDubTextMuted,
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = stringResource(R.string.cd_search_subtitles),
                                    tint = VietDubTextSecondary,
                                )
                            },
                            trailingIcon = {
                                if (result.searchQuery.isNotEmpty()) {
                                    IconButton(
                                        onClick = { onSearchQueryChange("") },
                                        modifier = Modifier.testTag("clear_search_button"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = stringResource(R.string.cd_clear_search),
                                            tint = VietDubTextSecondary,
                                        )
                                    }
                                }
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = VietDubSurface,
                                unfocusedContainerColor = VietDubSurface,
                                focusedBorderColor = VietDubAccent,
                                unfocusedBorderColor = VietDubBorder,
                                focusedTextColor = VietDubTextPrimary,
                                unfocusedTextColor = VietDubTextPrimary,
                                cursorColor = VietDubAccent,
                            ),
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (result.searchQuery.isBlank()) {
                                    "Tổng ${result.cues.size} câu phụ đề"
                                } else {
                                    "Tìm thấy ${filtered.size} / ${result.cues.size} câu"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = VietDubTextSecondary,
                            )
                        }

                        TonalSegmentedRow(
                            options = listOf(
                                ResultDisplayMode.BILINGUAL.name to "Song ngữ",
                                ResultDisplayMode.VIETNAMESE_ONLY.name to "Chỉ tiếng Việt",
                            ),
                            selectedKey = result.displayMode.name,
                            onSelect = { key -> onDisplayModeChange(ResultDisplayMode.valueOf(key)) },
                            testTagPrefix = "result_display_mode",
                        )
                    }
                }

                if (filtered.isEmpty()) {
                    item(key = "no_match") {
                        TonalFlatCard {
                            Text(
                                text = "Không có câu phụ đề nào khớp với từ khóa \"${result.searchQuery}\".",
                                style = MaterialTheme.typography.bodyMedium,
                                color = VietDubTextSecondary,
                            )
                        }
                    }
                } else {
                    val roleById = result.characters.associateBy { it.id }
                    val defaultRole = result.characters.firstOrNull()
                    items(
                        items = filtered,
                        key = { "${it.index}_${it.startMs}" },
                    ) { cue ->
                        SubtitleCueItemCard(
                            cue = cue,
                            role = roleById[cue.speakerId] ?: defaultRole,
                            canChangeSpeaker = !result.isDubbingMp4,
                            onCycleSpeaker = { onCycleCueSpeaker(cue.index) },
                            showBilingual = result.displayMode == ResultDisplayMode.BILINGUAL,
                        )
                    }
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }
        }
    }
}

@Composable
private fun VideoSummaryCard(
    metadata: VideoMetadata?,
    cueCount: Int,
    extractorUsed: String,
) {
    TonalFlatCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            if (!metadata?.thumbnailUrl.isNullOrBlank()) {
                AsyncImage(
                    model = metadata?.thumbnailUrl,
                    contentDescription = stringResource(R.string.cd_video_thumbnail),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(width = 96.dp, height = 64.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(VietDubSurface2),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = metadata?.title ?: "Phụ đề đã dịch",
                    style = MaterialTheme.typography.titleMedium,
                    color = VietDubTextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitleLine = buildList {
                    metadata?.author?.takeIf { it.isNotBlank() }?.let { add(it) }
                    metadata?.durationSeconds?.takeIf { it > 0L }?.let {
                        add(SrtVttParser.formatTimestampShort(it * 1000L))
                    }
                    add("$cueCount câu")
                }.joinToString(" · ")
                Text(
                    text = subtitleLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextSecondary,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusPill(
                text = metadata?.platform ?: "Video",
                containerColor = VietDubSelected,
                contentColor = VietDubAccent,
            )
            if (extractorUsed.isNotBlank()) {
                StatusPill(
                    text = extractorUsed,
                    containerColor = VietDubSurface2,
                    contentColor = VietDubCyan,
                )
            }
            if (metadata?.isAutoGenerated == true) {
                StatusPill(
                    text = "Phụ đề tự động",
                    containerColor = VietDubSurface2,
                    contentColor = VietDubWarning,
                )
            }
        }
    }
}

@Composable
private fun ExportSrtCard(
    exportMode: SrtExportMode,
    isExporting: Boolean,
    lastSavedLocation: String?,
    onExportModeChange: (SrtExportMode) -> Unit,
    onQuickSaveSrt: () -> Unit,
    onSaveSrtWithSaf: () -> Unit,
) {
    TonalFlatCard(
        containerColor = VietDubSurface,
        borderColor = VietDubBorderActive,
    ) {
        Text(
            text = "Xuất tệp phụ đề (.srt)",
            style = MaterialTheme.typography.titleMedium,
            color = VietDubTextPrimary,
        )

        TonalSegmentedRow(
            options = listOf(
                SrtExportMode.VIETNAMESE_ONLY.name to ".srt Tiếng Việt",
                SrtExportMode.BILINGUAL.name to ".srt Song ngữ",
            ),
            selectedKey = exportMode.name,
            onSelect = { key -> onExportModeChange(SrtExportMode.valueOf(key)) },
            testTagPrefix = "export_srt_mode",
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onQuickSaveSrt,
                enabled = !isExporting,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("quick_save_srt_button"),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VietDubAccent,
                    contentColor = VietDubOnAccent,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.Download,
                    contentDescription = stringResource(R.string.cd_export_srt),
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (isExporting) "Đang lưu..." else "Lưu Downloads")
            }

            OutlinedButton(
                onClick = onSaveSrtWithSaf,
                enabled = !isExporting,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("saf_save_srt_button"),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, VietDubBorderActive),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = VietDubSurface2,
                    contentColor = VietDubCyan,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.FolderOpen,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Chọn thư mục...")
            }
        }

        if (!lastSavedLocation.isNullOrBlank()) {
            Text(
                text = "Đã lưu gần nhất: $lastSavedLocation",
                style = MaterialTheme.typography.bodySmall,
                color = VietDubAccent,
            )
        }
    }
}

@Composable
private fun DubbingMp4Card(
    result: ResultUiState,
    onOriginalVolumeChange: (Float) -> Unit,
    onDubbedVolumeChange: (Float) -> Unit,
    onDuckingReleaseMsChange: (Long) -> Unit,
    onDubbedSpeechSpeedChange: (Float) -> Unit,
    onAutoFitSpeechSpeedChange: (Boolean) -> Unit,
    onPickLocalVideo: () -> Unit,
    onClearLocalVideo: () -> Unit,
    onDubbingOutputModeChange: (DubbingOutputMode) -> Unit,
    onStartLiveDub: (forceRegenerateAudio: Boolean) -> Unit,
    onLiveAutoPauseChange: (Boolean) -> Unit,
    onLiveSkipAmbientChange: (Boolean) -> Unit,
    onCancelLiveDubPrep: () -> Unit,
    onCloseLiveDub: () -> Unit,
    onSwitchLiveToExportMp4: () -> Unit,
    onLivePlaybackError: (String?) -> Unit,
    onStartDubbingMp4: () -> Unit,
    onCancelDubbingMp4: () -> Unit,
) {
    val isLiveMode = result.dubbingOutputMode == DubbingOutputMode.LIVE_PREVIEW

    TonalFlatCard(
        containerColor = VietDubSurface,
        borderColor = VietDubBorderActive,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Lồng tiếng video",
                style = MaterialTheme.typography.titleMedium,
                color = VietDubTextPrimary,
                modifier = Modifier.weight(1f),
            )
            StatusPill(
                text = if (isLiveMode) "Không chờ ghép" else "Trực tiếp trên máy",
                containerColor = VietDubSelected,
                contentColor = if (isLiveMode) VietDubAccent else VietDubCyan,
            )
        }

        TonalSegmentedRow(
            options = listOf(
                DubbingOutputMode.LIVE_PREVIEW.name to DubbingOutputMode.LIVE_PREVIEW.label,
                DubbingOutputMode.EXPORT_MP4.name to DubbingOutputMode.EXPORT_MP4.label,
            ),
            selectedKey = result.dubbingOutputMode.name,
            onSelect = { key -> onDubbingOutputModeChange(DubbingOutputMode.valueOf(key)) },
            testTagPrefix = "dubbing_output_mode",
        )

        Text(
            text = result.dubbingOutputMode.shortHint,
            style = MaterialTheme.typography.bodySmall,
            color = VietDubTextSecondary,
        )

        // Thanh chỉnh âm lượng gốc khi có giọng lồng tiếng (Auto-ducking)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Âm lượng gốc (khi đọc lồng tiếng)",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextPrimary,
                )
                Text(
                    text = "${(result.originalAudioVolume * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = VietDubCyan,
                )
            }
            Slider(
                value = result.originalAudioVolume,
                onValueChange = onOriginalVolumeChange,
                valueRange = 0f..1f,
                enabled = !result.isDubbingMp4,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("original_volume_slider"),
                colors = SliderDefaults.colors(
                    thumbColor = VietDubCyan,
                    activeTrackColor = VietDubCyan,
                    inactiveTrackColor = VietDubSurface2,
                ),
            )
        }

        // Thanh chỉnh thời gian bật lại 100% âm gốc sau khi ngưng giọng đọc (100ms - 1500ms)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Thời gian bật lại 100% âm gốc (khi ngưng đọc)",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextPrimary,
                )
                Text(
                    text = String.format(Locale.US, "%.2fs", result.duckingReleaseMs / 1000f),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = VietDubCyan,
                )
            }
            Slider(
                value = result.duckingReleaseMs.toFloat(),
                onValueChange = { onDuckingReleaseMsChange((it / 50f).roundToLong() * 50L) },
                valueRange = 100f..1500f,
                enabled = !result.isDubbingMp4,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ducking_release_slider"),
                colors = SliderDefaults.colors(
                    thumbColor = VietDubCyan,
                    activeTrackColor = VietDubCyan,
                    inactiveTrackColor = VietDubSurface2,
                ),
            )
        }

        // Thanh chỉnh âm lượng giọng lồng tiếng
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Âm lượng giọng lồng tiếng",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextPrimary,
                )
                Text(
                    text = "${(result.dubbedAudioVolume * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = VietDubAccent,
                )
            }
            Slider(
                value = result.dubbedAudioVolume,
                onValueChange = onDubbedVolumeChange,
                valueRange = 0.2f..2.0f,
                enabled = !result.isDubbingMp4,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("dubbed_volume_slider"),
                colors = SliderDefaults.colors(
                    thumbColor = VietDubAccent,
                    activeTrackColor = VietDubAccent,
                    inactiveTrackColor = VietDubSurface2,
                ),
            )
        }

        // Thanh chỉnh tốc độ giọng đọc nền (0.8x - 4.0x)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Tốc độ giọng đọc nền",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextPrimary,
                )
                Text(
                    text = String.format(Locale.US, "%.2fx", result.dubbedSpeechSpeed),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = VietDubCyan,
                )
            }
            Slider(
                value = result.dubbedSpeechSpeed,
                onValueChange = onDubbedSpeechSpeedChange,
                valueRange = 0.8f..4.0f,
                enabled = !result.isDubbingMp4,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("dubbed_speed_slider"),
                colors = SliderDefaults.colors(
                    thumbColor = VietDubCyan,
                    activeTrackColor = VietDubCyan,
                    inactiveTrackColor = VietDubSurface2,
                ),
            )
        }

        // Tự động tăng tốc không giới hạn để khớp tuyệt đối mốc thời gian video gốc
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(VietDubSurface2)
                .border(1.dp, VietDubBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Tự tăng tốc khớp mốc video (không giới hạn)",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextPrimary,
                )
                Text(
                    text = "Không giới hạn tốc độ tối đa — tự tăng tốc & nén nhịp giữ tông giọng để mọi câu khớp video, không chồng giọng và không chạy lố cuối video.",
                    style = MaterialTheme.typography.labelSmall,
                    color = VietDubTextSecondary,
                )
            }
            Switch(
                checked = result.autoFitSpeechSpeed,
                onCheckedChange = onAutoFitSpeechSpeedChange,
                enabled = !result.isDubbingMp4,
                modifier = Modifier.testTag("auto_fit_speed_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VietDubOnAccent,
                    checkedTrackColor = VietDubAccent,
                    uncheckedThumbColor = VietDubTextSecondary,
                    uncheckedTrackColor = VietDubSurface,
                ),
            )
        }

        // Chọn video MP4 từ máy (bắt buộc nếu nhập từ .srt/bản chép lời, hoặc tùy chọn thay cho tải từ URL)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = onPickLocalVideo,
                enabled = !result.isDubbingMp4,
                modifier = Modifier
                    .heightIn(min = 46.dp)
                    .testTag("pick_local_video_button"),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, VietDubBorderActive),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = VietDubSurface2,
                    contentColor = VietDubCyan,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.VideoFile,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Chọn video từ máy (.mp4)")
            }

            if (!result.selectedLocalVideoName.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(VietDubSelected)
                        .border(1.dp, VietDubBorderActive, RoundedCornerShape(10.dp))
                        .padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = result.selectedLocalVideoName,
                        style = MaterialTheme.typography.bodySmall,
                        color = VietDubAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onClearLocalVideo,
                        enabled = !result.isDubbingMp4,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Bỏ chọn video cục bộ",
                            tint = VietDubAccent,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        if (result.selectedLocalVideoName.isNullOrBlank() && !result.hasSourceUrl) {
            Text(
                text = "Phụ đề được nhập từ tệp/bản chép lời. Hãy chọn tệp video .mp4 trên máy để ghép lồng tiếng.",
                style = MaterialTheme.typography.bodySmall,
                color = VietDubWarning,
            )
        }

        if (isLiveMode) {
            if (result.liveDub.isActive) {
                LiveDubPlayerPanel(
                    liveDub = result.liveDub,
                    cues = result.cues,
                    displayMode = result.displayMode,
                    originalAudioVolume = result.originalAudioVolume,
                    dubbedAudioVolume = result.dubbedAudioVolume,
                    duckingReleaseMs = result.duckingReleaseMs,
                    dubbedSpeechSpeed = result.dubbedSpeechSpeed,
                    onAutoPauseChange = onLiveAutoPauseChange,
                    onSkipAmbientChange = onLiveSkipAmbientChange,
                    onRegenerateAudio = { onStartLiveDub(true) },
                    onCancelPreparation = onCancelLiveDubPrep,
                    onClosePlayer = onCloseLiveDub,
                    onSwitchToExportMp4 = onSwitchLiveToExportMp4,
                    onPickLocalVideo = onPickLocalVideo,
                    onPlaybackError = onLivePlaybackError,
                )
            } else {
                Button(
                    onClick = { onStartLiveDub(false) },
                    enabled = result.canStartDubbingOrLive && !result.isDubbingMp4,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("start_live_dub_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VietDubAccent,
                        contentColor = VietDubOnAccent,
                        disabledContainerColor = VietDubSurface2,
                        disabledContentColor = VietDubTextMuted,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Phát lồng tiếng ngay")
                }

                Text(
                    text = "Giọng Việt sẽ được tạo dần trong nền khi bạn xem. Nếu mạng chậm hoặc muốn lưu tệp xem ngoại tuyến, chuyển sang mục \"Xuất MP4\" phía trên bất kỳ lúc nào.",
                    style = MaterialTheme.typography.labelSmall,
                    color = VietDubTextSecondary,
                )
            }
        } else {
            // Thanh tiến trình khi đang ghép MP4
            if (result.isDubbingMp4) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(VietDubSurface2)
                        .border(1.dp, VietDubBorder, RoundedCornerShape(10.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = result.mp4StatusMessage.ifBlank { "Đang xử lý video lồng tiếng..." },
                            style = MaterialTheme.typography.bodySmall,
                            color = VietDubTextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                        )
                        Text(
                            text = "${(result.mp4Progress.coerceIn(0f, 1f) * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = VietDubCyan,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { result.mp4Progress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = VietDubAccent,
                        trackColor = VietDubSurface,
                    )
                }
            }

            // Nút Xuất MP4 & Nút Hủy
            val canStartDubbing = !result.isDubbingMp4 &&
                (result.hasSourceUrl || !result.selectedLocalVideoUri.isNullOrBlank())

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onStartDubbingMp4,
                    enabled = canStartDubbing,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("export_mp4_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VietDubAccent,
                        contentColor = VietDubOnAccent,
                        disabledContainerColor = VietDubSurface2,
                        disabledContentColor = VietDubTextMuted,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.Movie,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (result.isDubbingMp4) "Đang xuất MP4..." else "Ghép & Xuất MP4")
                }

                if (result.isDubbingMp4) {
                    OutlinedButton(
                        onClick = onCancelDubbingMp4,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("cancel_mp4_button"),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, VietDubDanger),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = VietDubSurface2,
                            contentColor = VietDubDanger,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Hủy")
                    }
                }
            }
        }

        if (!result.lastSavedMp4Location.isNullOrBlank()) {
            Text(
                text = "Đã lưu video MP4: ${result.lastSavedMp4Location}",
                style = MaterialTheme.typography.bodySmall,
                color = VietDubAccent,
            )
        }
    }
}

@Composable
private fun SubtitleCueItemCard(
    cue: SubtitleCue,
    role: CharacterRole?,
    canChangeSpeaker: Boolean,
    onCycleSpeaker: () -> Unit,
    showBilingual: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(VietDubSurface)
            .border(1.dp, VietDubBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = "#${cue.index}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = VietDubAccent,
                )
                if (role != null) {
                    SpeakerAssignChip(
                        role = role,
                        enabled = canChangeSpeaker,
                        onClick = onCycleSpeaker,
                        modifier = Modifier.testTag("cue_speaker_chip_${cue.index}"),
                    )
                }
            }
            Text(
                text = "${SrtVttParser.formatTimestampShort(cue.startMs)} → ${SrtVttParser.formatTimestampShort(cue.endMs)}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                color = VietDubCyan,
            )
        }

        Text(
            text = cue.translatedText.ifBlank { cue.originalText },
            style = MaterialTheme.typography.bodyLarge,
            color = VietDubTextPrimary,
        )

        if (showBilingual && cue.originalText.isNotBlank()) {
            Text(
                text = cue.originalText,
                style = MaterialTheme.typography.bodySmall,
                color = VietDubTextSecondary,
            )
        }
    }
}
