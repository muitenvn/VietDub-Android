package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.model.DubbingOutputMode
import com.example.domain.model.OnlineDictionaryPack
import com.example.domain.model.SrtExportMode
import com.example.domain.model.SupportedLanguages
import com.example.domain.model.TranslationMode
import com.example.ui.components.AppUpdateSettingsCard
import com.example.ui.components.ExternalDictionaryCard
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.ui.components.TonalFlatCard
import com.example.ui.components.TonalSegmentedRow
import com.example.ui.components.TranslationApiSettingsCard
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
fun SettingsScreen(
    uiState: VietDubUiState,
    onSetDefaultExportMode: (SrtExportMode) -> Unit,
    onSetDefaultDubbingOutputMode: (DubbingOutputMode) -> Unit,
    onSetPreferYoutubeDlForYouTube: (Boolean) -> Unit,
    onSetTranslationMode: (TranslationMode) -> Unit,
    onToggleTranslationEngine: (engineId: String, enabled: Boolean) -> Unit,
    onSetUseDictionaryBeforeApi: (Boolean) -> Unit,
    onSaveCustomLibreUrl: (String) -> Unit,
    onDownloadOfflineGoogleModels: () -> Unit,
    onDeleteOfflineGoogleModel: (String) -> Unit,
    onDownloadOnlineDictionaryPack: (OnlineDictionaryPack) -> Unit,
    onRestoreBuiltinDictionary: () -> Unit,
    onPickDictionaryFileReplace: () -> Unit,
    onPickDictionaryFileAppend: () -> Unit,
    onImportDictionaryText: (rawText: String, append: Boolean) -> Unit,
    onClearDictionary: () -> Unit,
    onTogglePreviewVoice: () -> Unit,
    onSetAutoCheckUpdates: (Boolean) -> Unit,
    onCheckForUpdatesNow: () -> Unit,
    onOpenAvailableUpdate: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Cài đặt",
                    style = MaterialTheme.typography.headlineMedium,
                    color = VietDubTextPrimary,
                )
                Text(
                    text = "Tách rõ tính năng miễn phí mặc định và các tùy chọn nâng cao không bắt buộc",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextSecondary,
                )
            }

            AppUpdateSettingsCard(
                updateState = uiState.appUpdate,
                autoCheckEnabled = uiState.settings.autoCheckUpdates,
                onSetAutoCheckEnabled = onSetAutoCheckUpdates,
                onCheckNow = onCheckForUpdatesNow,
                onOpenAvailableUpdate = onOpenAvailableUpdate,
            )

            // NHÓM 1: MIỄN PHÍ · DÙNG NGAY
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "MIỄN PHÍ · DÙNG NGAY",
                    style = MaterialTheme.typography.labelLarge,
                    color = VietDubAccent,
                )
                StatusPill(
                    text = "Không cần API key",
                    containerColor = VietDubSelected,
                    contentColor = VietDubAccent,
                )
            }

            TranslationApiSettingsCard(
                settings = uiState.settings,
                offlineGoogleModel = uiState.offlineGoogleModel,
                onSetTranslationMode = onSetTranslationMode,
                onToggleEngine = onToggleTranslationEngine,
                onSaveCustomLibreUrl = onSaveCustomLibreUrl,
                onDownloadOfflineGoogleModels = onDownloadOfflineGoogleModels,
                onDeleteOfflineGoogleModel = onDeleteOfflineGoogleModel,
            )

            ExternalDictionaryCard(
                stats = uiState.dictionaryStats,
                useDictionaryBeforeApi = uiState.settings.useDictionaryBeforeApi,
                onSetUseDictionaryBeforeApi = onSetUseDictionaryBeforeApi,
                onDownloadOnlinePack = onDownloadOnlineDictionaryPack,
                onRestoreBuiltinDictionary = onRestoreBuiltinDictionary,
                onPickDictionaryFileReplace = onPickDictionaryFileReplace,
                onPickDictionaryFileAppend = onPickDictionaryFileAppend,
                onImportDictionaryText = onImportDictionaryText,
                onClearDictionary = onClearDictionary,
            )

            TonalFlatCard(borderColor = VietDubBorderActive) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Cặp ngôn ngữ đang chọn",
                            style = MaterialTheme.typography.titleSmall,
                            color = VietDubTextPrimary,
                        )
                        Text(
                            text = "${SupportedLanguages.labelFor(uiState.settings.sourceLang)} → ${SupportedLanguages.labelFor(uiState.settings.targetLang)} · Trực tiếp trên điện thoại",
                            style = MaterialTheme.typography.bodySmall,
                            color = VietDubTextSecondary,
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = VietDubAccent,
                        modifier = Modifier.size(20.dp),
                    )
                }

                // Tùy chọn ưu tiên yt-dlp cục bộ cho YouTube
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(VietDubSurface2)
                        .border(1.dp, VietDubBorder, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Ưu tiên yt-dlp cục bộ cho YouTube",
                            style = MaterialTheme.typography.titleSmall,
                            color = VietDubTextPrimary,
                        )
                        Text(
                            text = "Mặc định dùng InnerTube trước cho nhanh và tự chuyển yt-dlp nếu cần. Bật nếu bạn muốn luôn chạy yt-dlp.",
                            style = MaterialTheme.typography.bodySmall,
                            color = VietDubTextSecondary,
                        )
                    }
                    Switch(
                        checked = uiState.settings.preferYoutubeDlForYouTube,
                        onCheckedChange = onSetPreferYoutubeDlForYouTube,
                        modifier = Modifier.testTag("prefer_ytdlp_switch"),
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = VietDubOnAccent,
                            checkedTrackColor = VietDubAccent,
                            uncheckedThumbColor = VietDubTextSecondary,
                            uncheckedTrackColor = VietDubSurface,
                        ),
                    )
                }

                // Định dạng xuất .srt mặc định
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Định dạng xuất tệp .srt mặc định",
                        style = MaterialTheme.typography.titleSmall,
                        color = VietDubTextPrimary,
                    )
                    TonalSegmentedRow(
                        options = listOf(
                            SrtExportMode.VIETNAMESE_ONLY.name to "Chỉ tiếng Việt",
                            SrtExportMode.BILINGUAL.name to "Song ngữ",
                        ),
                        selectedKey = uiState.settings.defaultExportMode.name,
                        onSelect = { key -> onSetDefaultExportMode(SrtExportMode.valueOf(key)) },
                        testTagPrefix = "settings_export_mode",
                    )
                }

                // Chế độ lồng tiếng mặc định (Xem ngay / Xuất MP4)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Chế độ lồng tiếng mặc định",
                        style = MaterialTheme.typography.titleSmall,
                        color = VietDubTextPrimary,
                    )
                    TonalSegmentedRow(
                        options = listOf(
                            DubbingOutputMode.LIVE_PREVIEW.name to DubbingOutputMode.LIVE_PREVIEW.label,
                            DubbingOutputMode.EXPORT_MP4.name to DubbingOutputMode.EXPORT_MP4.label,
                        ),
                        selectedKey = uiState.settings.defaultDubbingOutputMode.name,
                        onSelect = { key -> onSetDefaultDubbingOutputMode(DubbingOutputMode.valueOf(key)) },
                        testTagPrefix = "settings_dubbing_mode",
                    )
                    Text(
                        text = uiState.settings.defaultDubbingOutputMode.shortHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = VietDubTextSecondary,
                    )
                }

                // Giọng đọc hệ thống Android TTS
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(VietDubSurface2)
                        .border(1.dp, VietDubBorder, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp),
                    ) {
                        Text(
                            text = "Kho giọng đọc tiếng Việt miễn phí",
                            style = MaterialTheme.typography.titleSmall,
                            color = VietDubTextPrimary,
                        )
                        val count = uiState.availableVoices.count { it.isAvailableNow }
                        Text(
                            text = "Sẵn sàng $count giọng (Edge Neural Hoài My · Nam Minh · Google Dịch · giọng hệ thống Android offline). Chọn nhanh bằng bảng pop-up có tìm kiếm & nghe thử.",
                            style = MaterialTheme.typography.bodySmall,
                            color = VietDubCyan,
                        )
                    }

                    OutlinedButton(
                        onClick = onTogglePreviewVoice,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("settings_preview_voice_button"),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, VietDubBorderActive),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = VietDubSurface,
                            contentColor = VietDubAccent,
                        ),
                    ) {
                        Icon(
                            imageVector = if (uiState.isPreviewingVoice) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (uiState.isPreviewingVoice) "Dừng" else "Nghe thử")
                    }
                }
            }

            // NHÓM 2: TÙY CHỌN NÂNG CAO (KHÔNG BẮT BUỘC · LỘ TRÌNH GĐ2–GĐ5)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "TÙY CHỌN NÂNG CAO · KHÔNG BẮT BUỘC",
                    style = MaterialTheme.typography.labelLarge,
                    color = VietDubWarning,
                )
            }

            TonalFlatCard {
                SectionHeader(
                    title = "Lộ trình mở rộng trên kiến trúc 5 khối",
                    subtitle = "Ứng dụng luôn chạy miễn phí mặc định. Các khối dưới đây sẽ được kích hoạt theo từng giai đoạn.",
                )

                RoadmapRow(
                    stage = "GĐ 2",
                    title = "Lồng tiếng & ghép video MP4",
                    description = "Tải video bằng yt-dlp, tạo giọng miễn phí (Android TTS & giọng trực tuyến Nam Minh / Hoài My), ghép MP4 ngay trên máy.",
                )
                RoadmapRow(
                    stage = "GĐ 3",
                    title = "2 thanh âm lượng & tự giảm âm gốc",
                    description = "Chỉnh độc lập âm gốc và giọng lồng tiếng, tự hạ âm gốc khi đọc và tăng lại sau khoảng im chỉnh được (~0.5 giây).",
                )
                RoadmapRow(
                    stage = "GĐ 4",
                    title = "Nhận dạng giọng nói offline (Whisper)",
                    description = "Tải mô hình Whisper về điện thoại để tự tạo phụ đề cho các video không có phụ đề sẵn.",
                )
                RoadmapRow(
                    stage = "GĐ 5",
                    title = "Khóa API riêng tùy chọn (Google Cloud / DeepL / TTS trả phí)",
                    description = "Hoàn toàn không bắt buộc. Khi bật ở GĐ5, khóa API sẽ lưu cục bộ mã hóa trên thiết bị bằng EncryptedSharedPreferences.",
                    hasLockIcon = true,
                )
            }

            // Riêng tư & minh bạch
            TonalFlatCard(containerColor = VietDubSurface) {
                Text(
                    text = "Quyền riêng tư & bản quyền",
                    style = MaterialTheme.typography.titleSmall,
                    color = VietDubTextPrimary,
                )
                Text(
                    text = "• Không theo dõi, không phân tích hành vi, không gửi dữ liệu về máy chủ riêng.\n" +
                        "• Mọi kết nối trích xuất và dịch đi trực tiếp từ Wi-Fi/4G của điện thoại bạn.\n" +
                        "• Chỉ dùng cho mục đích cá nhân/học tập và tôn trọng quyền tác giả của nội dung gốc.",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextSecondary,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun RoadmapRow(
    stage: String,
    title: String,
    description: String,
    hasLockIcon: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(VietDubSurface2)
            .border(1.dp, VietDubBorder, RoundedCornerShape(10.dp))
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        StatusPill(
            text = stage,
            containerColor = VietDubSurface,
            contentColor = VietDubWarning,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = VietDubTextPrimary,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (hasLockIcon) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = VietDubTextMuted,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = VietDubTextSecondary,
            )
        }
    }
}
