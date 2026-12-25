package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.InputSourceTab
import com.example.domain.model.LanguageOption
import com.example.domain.model.SupportedLanguages
import com.example.domain.model.TranslationMode
import com.example.domain.model.VoiceOption
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.ui.components.TonalFlatCard
import com.example.ui.components.TonalSegmentedGrid
import com.example.ui.components.TonalSegmentedRow
import com.example.ui.state.VietDubUiState
import com.example.ui.theme.VietDubAccent
import com.example.ui.theme.VietDubBg
import com.example.ui.theme.VietDubBorder
import com.example.ui.theme.VietDubBorderActive
import com.example.ui.theme.VietDubCyan
import com.example.ui.theme.VietDubOnAccent
import com.example.ui.theme.VietDubSelected
import com.example.ui.theme.VietDubSurface
import com.example.ui.theme.VietDubSurface2
import com.example.ui.theme.VietDubTextMuted
import com.example.ui.theme.VietDubTextPrimary
import com.example.ui.theme.VietDubTextSecondary
import com.example.ui.theme.VietDubWarning

@Composable
fun HomeScreen(
    uiState: VietDubUiState,
    onInputTabChange: (InputSourceTab) -> Unit,
    onUrlChange: (String) -> Unit,
    onDismissSharedBanner: () -> Unit,
    onManualTranscriptChange: (String) -> Unit,
    onPickSubtitleFile: () -> Unit,
    onSelectSourceLang: (String) -> Unit,
    onSelectTargetLang: (String) -> Unit,
    onSelectTranslationMode: (TranslationMode) -> Unit,
    onOpenDictionarySettings: () -> Unit,
    onSelectVoice: (VoiceOption) -> Unit,
    onTogglePreviewVoice: () -> Unit,
    onStartTranslate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    val scrollState = rememberScrollState()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(VietDubBg),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Tiêu đề đầu trang
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "VietDub",
                        style = MaterialTheme.typography.headlineMedium,
                        color = VietDubTextPrimary,
                    )
                    Text(
                        text = "Dịch phụ đề trực tiếp trên máy · Không cần API",
                        style = MaterialTheme.typography.bodySmall,
                        color = VietDubTextSecondary,
                    )
                }
                StatusPill(
                    text = "Giai đoạn 1",
                    containerColor = VietDubSelected,
                    contentColor = VietDubAccent,
                )
            }

            // Thông báo nhận liên kết từ nút Chia sẻ của YouTube / TikTok
            if (!uiState.sharedLinkBanner.isNullOrBlank()) {
                TonalFlatCard(
                    containerColor = VietDubSelected,
                    borderColor = VietDubBorderActive,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = uiState.sharedLinkBanner,
                            style = MaterialTheme.typography.bodyMedium,
                            color = VietDubAccent,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = onDismissSharedBanner,
                            modifier = Modifier.testTag("dismiss_shared_banner_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.cd_clear_input),
                                tint = VietDubAccent,
                            )
                        }
                    }
                }
            }

            // Bộ chuyển nguồn đầu vào: Liên kết video / Bản chép lời & tệp .srt
            TonalSegmentedRow(
                options = listOf(
                    InputSourceTab.VIDEO_LINK.name to "Liên kết video",
                    InputSourceTab.MANUAL_OR_FILE.name to "Bản chép lời / .srt",
                ),
                selectedKey = uiState.inputTab.name,
                onSelect = { key -> onInputTabChange(InputSourceTab.valueOf(key)) },
                testTagPrefix = "input_source_tab",
            )

            // Khối nhập liệu chính
            if (uiState.inputTab == InputSourceTab.VIDEO_LINK) {
                VideoLinkInputCard(
                    url = uiState.urlInput,
                    detectedPlatform = uiState.detectedPlatform,
                    onUrlChange = onUrlChange,
                    onPasteClick = {
                        val clip = clipboard.getText()?.text?.trim().orEmpty()
                        if (clip.isNotEmpty()) onUrlChange(clip)
                    },
                )
            } else {
                ManualOrFileInputCard(
                    text = uiState.manualTranscriptInput,
                    importedFileName = uiState.importedFileName,
                    onTextChange = onManualTranscriptChange,
                    onPickFileClick = onPickSubtitleFile,
                )
            }

            // Khối chọn ngôn ngữ nguồn & đích + chế độ dịch nhanh
            LanguageSelectorCard(
                sourceLang = uiState.settings.sourceLang,
                targetLang = uiState.settings.targetLang,
                translationMode = uiState.settings.translationMode,
                enabledApiCount = uiState.settings.enabledTranslationEngines.size,
                dictionaryEntryCount = uiState.dictionaryStats.entryCount,
                downloadedOfflineLangCount = uiState.offlineGoogleModel.downloadedLangCodes.size,
                onSelectSourceLang = onSelectSourceLang,
                onSelectTargetLang = onSelectTargetLang,
                onSelectTranslationMode = onSelectTranslationMode,
                onOpenDictionarySettings = onOpenDictionarySettings,
            )

            // Khối chọn giọng đọc + nút Nghe thử Android TTS
            VoiceSelectorCard(
                voices = uiState.availableVoices,
                selectedVoiceId = uiState.settings.selectedVoiceId,
                isPreviewing = uiState.isPreviewingVoice,
                onSelectVoice = onSelectVoice,
                onTogglePreview = onTogglePreviewVoice,
            )

            // Nút hành động chính: Dịch phụ đề
            val canSubmit = when (uiState.inputTab) {
                InputSourceTab.VIDEO_LINK -> uiState.urlInput.isNotBlank()
                InputSourceTab.MANUAL_OR_FILE -> uiState.manualTranscriptInput.isNotBlank()
            } && !uiState.processing.isRunning

            Button(
                onClick = onStartTranslate,
                enabled = canSubmit,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("start_translate_button"),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VietDubAccent,
                    contentColor = VietDubOnAccent,
                    disabledContainerColor = VietDubSurface2,
                    disabledContentColor = VietDubTextMuted,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.Translate,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (uiState.processing.isRunning) {
                        "Đang có tiến trình chạy..."
                    } else {
                        "Lấy phụ đề & Dịch ngay"
                    },
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            // Nhắc nhẹ bản quyền & điều khoản nền tảng (chỉ nhắc, không chặn)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(VietDubSurface)
                    .border(1.dp, VietDubBorder, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = VietDubWarning,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(18.dp),
                )
                Text(
                    text = "Lưu ý sử dụng cá nhân: Ứng dụng chạy bằng Wi-Fi/4G của máy bạn. Vui lòng tôn trọng bản quyền tác giả và điều khoản của YouTube hoặc nền tảng video nguồn.",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextSecondary,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun VideoLinkInputCard(
    url: String,
    detectedPlatform: String,
    onUrlChange: (String) -> Unit,
    onPasteClick: () -> Unit,
) {
    TonalFlatCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionHeader(
                title = "Dán liên kết video",
                subtitle = "Hỗ trợ YouTube (InnerTube + yt-dlp), TikTok, Facebook...",
                modifier = Modifier.weight(1f),
            )
            if (detectedPlatform.isNotBlank()) {
                Spacer(modifier = Modifier.width(8.dp))
                StatusPill(
                    text = detectedPlatform,
                    containerColor = VietDubSelected,
                    contentColor = VietDubCyan,
                )
            }
        }

        OutlinedTextField(
            value = url,
            onValueChange = onUrlChange,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("video_url_input"),
            placeholder = {
                Text(
                    text = "https://youtu.be/... hoặc chia sẻ từ app YouTube",
                    color = VietDubTextMuted,
                )
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = VietDubSurface2,
                unfocusedContainerColor = VietDubSurface2,
                focusedBorderColor = VietDubAccent,
                unfocusedBorderColor = VietDubBorder,
                focusedTextColor = VietDubTextPrimary,
                unfocusedTextColor = VietDubTextPrimary,
                cursorColor = VietDubAccent,
            ),
            trailingIcon = {
                if (url.isNotEmpty()) {
                    IconButton(
                        onClick = { onUrlChange("") },
                        modifier = Modifier.testTag("clear_url_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.cd_clear_input),
                            tint = VietDubTextSecondary,
                        )
                    }
                }
            },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = onPasteClick,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("paste_url_button"),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, VietDubBorderActive),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = VietDubSurface2,
                    contentColor = VietDubAccent,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.ContentPaste,
                    contentDescription = stringResource(R.string.cd_paste_link),
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Dán từ bộ nhớ tạm")
            }

            Text(
                text = "Hoặc bấm Chia sẻ trong YouTube → VietDub",
                style = MaterialTheme.typography.bodySmall,
                color = VietDubTextMuted,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ManualOrFileInputCard(
    text: String,
    importedFileName: String?,
    onTextChange: (String) -> Unit,
    onPickFileClick: () -> Unit,
) {
    TonalFlatCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionHeader(
                title = "Bản chép lời hoặc tệp .srt / .vtt",
                subtitle = "Dự phòng khi video không có phụ đề sẵn hoặc bạn đã có tệp riêng",
                modifier = Modifier.weight(1f),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = onPickFileClick,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("pick_subtitle_file_button"),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, VietDubBorderActive),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = VietDubSurface2,
                    contentColor = VietDubCyan,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.UploadFile,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Chọn tệp .srt / .vtt")
            }

            if (!importedFileName.isNullOrBlank()) {
                StatusPill(
                    text = importedFileName,
                    containerColor = VietDubSelected,
                    contentColor = VietDubAccent,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        OutlinedTextField(
            value = text,
            onValueChange = onTextChange,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 132.dp, max = 220.dp)
                .testTag("manual_transcript_input"),
            placeholder = {
                Text(
                    text = "Dán nội dung .srt, .vtt, hoặc từng dòng văn bản kèm mốc [00:12]...",
                    color = VietDubTextMuted,
                )
            },
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = VietDubSurface2,
                unfocusedContainerColor = VietDubSurface2,
                focusedBorderColor = VietDubAccent,
                unfocusedBorderColor = VietDubBorder,
                focusedTextColor = VietDubTextPrimary,
                unfocusedTextColor = VietDubTextPrimary,
                cursorColor = VietDubAccent,
            ),
        )
    }
}

@Composable
private fun LanguageSelectorCard(
    sourceLang: String,
    targetLang: String,
    translationMode: TranslationMode,
    enabledApiCount: Int,
    dictionaryEntryCount: Int,
    downloadedOfflineLangCount: Int,
    onSelectSourceLang: (String) -> Unit,
    onSelectTargetLang: (String) -> Unit,
    onSelectTranslationMode: (TranslationMode) -> Unit,
    onOpenDictionarySettings: () -> Unit,
) {
    val subtitle = when (translationMode) {
        TranslationMode.GOOGLE_OFFLINE_MLKIT -> if (downloadedOfflineLangCount >= 2) {
            "Google Dịch Offline (ML Kit) · Đã sẵn sàng trên máy, không giới hạn 429"
        } else {
            "Google Dịch Offline (ML Kit) · Tự tải gói ~30 MB 1 lần, dịch không giới hạn"
        }
        TranslationMode.MULTI_API_FAST -> if (dictionaryEntryCount > 0) {
            "Đa API song song ($enabledApiCount API xoay cổng) + Từ điển app ($dictionaryEntryCount mục)"
        } else {
            "Đa API song song ($enabledApiCount API miễn phí) · Tự dự phòng Offline khi gặp 429"
        }
        TranslationMode.DICTIONARY_ONLY_OFFLINE -> if (dictionaryEntryCount > 0) {
            "Dịch offline 0 API bằng từ điển của app ($dictionaryEntryCount mục)"
        } else {
            "Chế độ Từ điển (0 API) · Mở Cài đặt để khôi phục hoặc tải kho từ điển"
        }
        TranslationMode.SINGLE_GOOGLE_FREE ->
            "Google Dịch online (xoay 3 cổng chống 429) · Giữ chuẩn mốc thời gian"
    }

    TonalFlatCard {
        SectionHeader(
            title = "Ngôn ngữ & tốc độ dịch",
            subtitle = subtitle,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LanguageDropdownBox(
                label = "Nguồn",
                selectedCode = sourceLang,
                options = SupportedLanguages.sourceLanguages,
                onSelect = onSelectSourceLang,
                modifier = Modifier.weight(1f),
                testTag = "source_lang_selector",
            )

            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                tint = VietDubAccent,
                modifier = Modifier.size(20.dp),
            )

            LanguageDropdownBox(
                label = "Đích",
                selectedCode = targetLang,
                options = SupportedLanguages.targetLanguages,
                onSelect = onSelectTargetLang,
                modifier = Modifier.weight(1f),
                testTag = "target_lang_selector",
            )
        }

        TonalSegmentedGrid(
            options = listOf(
                TranslationMode.GOOGLE_OFFLINE_MLKIT.name to "G-Offline (0 giới hạn)",
                TranslationMode.MULTI_API_FAST.name to "Đa API (Nhanh)",
                TranslationMode.DICTIONARY_ONLY_OFFLINE.name to "Từ điển (0 API)",
                TranslationMode.SINGLE_GOOGLE_FREE.name to "Google Online",
            ),
            selectedKey = translationMode.name,
            onSelect = { key -> onSelectTranslationMode(TranslationMode.valueOf(key)) },
            columns = 2,
            testTagPrefix = "home_translation_mode",
        )

        if (translationMode == TranslationMode.DICTIONARY_ONLY_OFFLINE && dictionaryEntryCount < 500) {
            OutlinedButton(
                onClick = onOpenDictionarySettings,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("home_open_dictionary_settings_button"),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, VietDubCyan),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = VietDubSurface2,
                    contentColor = VietDubCyan,
                ),
            ) {
                Text(
                    if (dictionaryEntryCount == 0) {
                        "Tải kho từ điển của app trong Cài đặt"
                    } else {
                        "Tải thêm kho từ điển 109K / VietPhrase trong Cài đặt"
                    }
                )
            }
        }
    }
}

@Composable
private fun LanguageDropdownBox(
    label: String,
    selectedCode: String,
    options: List<LanguageOption>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    testTag: String,
) {
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(VietDubSurface2)
                .border(1.dp, VietDubBorder, RoundedCornerShape(12.dp))
                .clickable { expanded = true }
                .testTag(testTag)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextMuted,
                )
                Text(
                    text = SupportedLanguages.labelFor(selectedCode),
                    style = MaterialTheme.typography.titleSmall,
                    color = VietDubTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = VietDubTextSecondary,
                modifier = Modifier.size(18.dp),
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(VietDubSurface2),
        ) {
            options.forEach { opt ->
                val isSelected = opt.code.equals(selectedCode, ignoreCase = true)
                DropdownMenuItem(
                    text = {
                        Text(
                            text = opt.label,
                            color = if (isSelected) VietDubAccent else VietDubTextPrimary,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(opt.code)
                    },
                )
            }
        }
    }
}

@Composable
private fun VoiceSelectorCard(
    voices: List<VoiceOption>,
    selectedVoiceId: String,
    isPreviewing: Boolean,
    onSelectVoice: (VoiceOption) -> Unit,
    onTogglePreview: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedVoice = voices.firstOrNull { it.id == selectedVoiceId }
        ?: voices.firstOrNull { it.isAvailableNow }

    TonalFlatCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionHeader(
                title = "Giọng đọc dự kiến",
                subtitle = "Giọng Neural trực tuyến (Hoài My · Nam Minh · Google Dịch), tốc độ cao",
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Default.GraphicEq,
                contentDescription = null,
                tint = VietDubCyan,
                modifier = Modifier.size(20.dp),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(VietDubSurface2)
                        .border(1.dp, VietDubBorder, RoundedCornerShape(12.dp))
                        .clickable { expanded = true }
                        .testTag("voice_selector_dropdown")
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selectedVoice?.name ?: "Hoài My · Nữ chuẩn (Tự nhiên)",
                            style = MaterialTheme.typography.titleSmall,
                            color = VietDubTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = selectedVoice?.badge ?: "Edge Neural · Nhanh",
                            style = MaterialTheme.typography.bodySmall,
                            color = VietDubCyan,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = VietDubTextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }

                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    modifier = Modifier.background(VietDubSurface2),
                ) {
                    voices.forEach { voice ->
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        text = voice.name,
                                        color = when {
                                            voice.id == selectedVoiceId -> VietDubAccent
                                            voice.isAvailableNow -> VietDubTextPrimary
                                            else -> VietDubTextMuted
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        text = voice.badge,
                                        color = if (voice.isAvailableNow) VietDubCyan else VietDubWarning,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            },
                            onClick = {
                                expanded = false
                                onSelectVoice(voice)
                            },
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = onTogglePreview,
                modifier = Modifier
                    .heightIn(min = 52.dp)
                    .testTag("preview_voice_button"),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                border = BorderStroke(1.dp, if (isPreviewing) VietDubAccent else VietDubBorderActive),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (isPreviewing) VietDubSelected else VietDubSurface2,
                    contentColor = if (isPreviewing) VietDubAccent else VietDubCyan,
                ),
            ) {
                Icon(
                    imageVector = if (isPreviewing) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = stringResource(
                        if (isPreviewing) R.string.cd_stop_voice else R.string.cd_preview_voice
                    ),
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (isPreviewing) "Dừng" else "Nghe thử")
            }
        }
    }
}
