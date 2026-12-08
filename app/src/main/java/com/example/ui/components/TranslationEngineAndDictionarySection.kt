package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.storage.UserSettings
import com.example.domain.model.BuiltinDictionaryCatalog
import com.example.domain.model.ExternalDictionaryStats
import com.example.domain.model.OfflineGoogleModelUiState
import com.example.domain.model.OnlineDictionaryPack
import com.example.domain.model.SupportedLanguages
import com.example.domain.model.TranslationApiEngine
import com.example.domain.model.TranslationMode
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TranslationApiSettingsCard(
    settings: UserSettings,
    offlineGoogleModel: OfflineGoogleModelUiState,
    onSetTranslationMode: (TranslationMode) -> Unit,
    onToggleEngine: (engineId: String, enabled: Boolean) -> Unit,
    onSaveCustomLibreUrl: (String) -> Unit,
    onDownloadOfflineGoogleModels: () -> Unit,
    onDeleteOfflineGoogleModel: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var libreUrlDraft by remember(settings.customLibreTranslateUrl) {
        mutableStateOf(settings.customLibreTranslateUrl)
    }

    TonalFlatCard(
        modifier = modifier,
        borderColor = VietDubBorderActive,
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
                Icon(
                    imageVector = Icons.Default.Bolt,
                    contentDescription = null,
                    tint = VietDubAccent,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Chế độ dịch & chống giới hạn Google",
                    style = MaterialTheme.typography.titleMedium,
                    color = VietDubTextPrimary,
                )
            }
            val pillLabel = when (settings.translationMode) {
                TranslationMode.GOOGLE_OFFLINE_MLKIT -> "0 giới hạn"
                TranslationMode.MULTI_API_FAST -> "${settings.enabledTranslationEngines.size} API"
                TranslationMode.DICTIONARY_ONLY_OFFLINE -> "0 API"
                TranslationMode.SINGLE_GOOGLE_FREE -> "3 cổng"
            }
            StatusPill(
                text = pillLabel,
                containerColor = VietDubSelected,
                contentColor = VietDubAccent,
            )
        }

        TonalSegmentedGrid(
            options = listOf(
                TranslationMode.GOOGLE_OFFLINE_MLKIT.name to "G-Offline (0 giới hạn)",
                TranslationMode.MULTI_API_FAST.name to "Đa API (Nhanh)",
                TranslationMode.DICTIONARY_ONLY_OFFLINE.name to "Từ điển (0 API)",
                TranslationMode.SINGLE_GOOGLE_FREE.name to "Google Online",
            ),
            selectedKey = settings.translationMode.name,
            onSelect = { key -> onSetTranslationMode(TranslationMode.valueOf(key)) },
            columns = 2,
            testTagPrefix = "settings_translation_mode",
        )

        val modeHint = when (settings.translationMode) {
            TranslationMode.GOOGLE_OFFLINE_MLKIT ->
                "Dùng bộ dịch Google Neural chính thức chạy trực tiếp trên điện thoại (ML Kit). Tải gói ngôn ngữ ~30 MB đúng 1 lần rồi dịch cả video dài không bao giờ gặp lỗi giới hạn 429."
            TranslationMode.MULTI_API_FAST ->
                "Gộp lô lớn + xoay 3 cổng Google (GTX / Clients5 / Mobile /m) kết hợp Edge, Lingva, MyMemory. Nếu mạng vẫn bị 429, app tự chuyển sang Google Offline để dịch nốt không bị đứt giữa chừng."
            TranslationMode.DICTIONARY_ONLY_OFFLINE ->
                "Dịch tức thì 100% offline trên máy bằng Từ điển của app bên dưới — không cần mạng, không gọi API."
            TranslationMode.SINGLE_GOOGLE_FREE ->
                "Chỉ dùng Google Dịch online nhưng tự động xoay 3 cổng khác nhau (Clients5, GTX, Mobile /m) và dự phòng sang Google Offline nếu bị 429."
        }
        Text(
            text = modeHint,
            style = MaterialTheme.typography.bodySmall,
            color = VietDubTextSecondary,
        )

        // Khối quản lý gói ngôn ngữ Google Dịch Offline (ML Kit)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(VietDubSurface2)
                .border(
                    width = 1.dp,
                    color = if (settings.translationMode == TranslationMode.GOOGLE_OFFLINE_MLKIT) VietDubBorderActive else VietDubBorder,
                    shape = RoundedCornerShape(10.dp),
                )
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Default.OfflinePin,
                        contentDescription = null,
                        tint = VietDubAccent,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Gói Google Dịch Offline trên máy",
                        style = MaterialTheme.typography.titleSmall,
                        color = VietDubTextPrimary,
                    )
                }
                StatusPill(
                    text = "${offlineGoogleModel.downloadedLangCodes.size} ngôn ngữ",
                    containerColor = if (offlineGoogleModel.downloadedLangCodes.isNotEmpty()) VietDubSelected else VietDubSurface,
                    contentColor = if (offlineGoogleModel.downloadedLangCodes.isNotEmpty()) VietDubAccent else VietDubTextMuted,
                )
            }

            if (offlineGoogleModel.downloadedLangCodes.isEmpty()) {
                Text(
                    text = "Chưa tải gói nào. Bấm nút bên dưới để tải trước (~30 MB/ngôn ngữ), hoặc app sẽ tự tải lần đầu khi bạn bấm Dịch.",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextSecondary,
                )
            } else {
                Text(
                    text = "Đã lưu sẵn trong máy (bấm mã ngôn ngữ để xóa nếu muốn giải phóng bộ nhớ):",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    offlineGoogleModel.downloadedLangCodes.sorted().forEach { code ->
                        OutlinedButton(
                            onClick = { onDeleteOfflineGoogleModel(code) },
                            modifier = Modifier
                                .heightIn(min = 40.dp)
                                .testTag("delete_mlkit_model_$code"),
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, VietDubBorderActive),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = VietDubSelected,
                                contentColor = VietDubAccent,
                            ),
                        ) {
                            Text("${code.uppercase()} · Xóa")
                        }
                    }
                }
            }

            if (offlineGoogleModel.isDownloading && !offlineGoogleModel.statusMessage.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = VietDubAccent,
                    )
                    Text(
                        text = offlineGoogleModel.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = VietDubCyan,
                    )
                }
            }

            val previewSrc = if (settings.sourceLang == "auto") "en" else settings.sourceLang
            val pairText = "${SupportedLanguages.labelFor(previewSrc)} → ${SupportedLanguages.labelFor(settings.targetLang)}"
            Button(
                onClick = onDownloadOfflineGoogleModels,
                enabled = !offlineGoogleModel.isDownloading,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("download_offline_google_model_button"),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VietDubAccent,
                    contentColor = VietDubOnAccent,
                    disabledContainerColor = VietDubSurface,
                    disabledContentColor = VietDubTextMuted,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.CloudDownload,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    if (offlineGoogleModel.isDownloading) {
                        "Đang tải gói Google Offline..."
                    } else {
                        "Tải gói Google Offline ($pairText)"
                    }
                )
            }
        }

        if (settings.translationMode == TranslationMode.MULTI_API_FAST) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TranslationApiEngine.entries.forEach { engine ->
                    val enabled = engine.id in settings.enabledTranslationEngines
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (enabled) VietDubSurface2 else VietDubSurface)
                            .border(
                                width = 1.dp,
                                color = if (enabled) VietDubBorderActive else VietDubBorder,
                                shape = RoundedCornerShape(10.dp),
                            )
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
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = engine.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = VietDubTextPrimary,
                                )
                                StatusPill(
                                    text = engine.shortTag,
                                    containerColor = if (enabled) VietDubSelected else VietDubSurface2,
                                    contentColor = if (enabled) VietDubCyan else VietDubTextMuted,
                                )
                            }
                            Text(
                                text = engine.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = VietDubTextSecondary,
                            )
                        }
                        Switch(
                            checked = enabled,
                            onCheckedChange = { onToggleEngine(engine.id, it) },
                            modifier = Modifier.testTag("toggle_api_${engine.id}"),
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = VietDubOnAccent,
                                checkedTrackColor = VietDubAccent,
                                uncheckedThumbColor = VietDubTextSecondary,
                                uncheckedTrackColor = VietDubSurface2,
                            ),
                        )
                    }
                }
            }

            // Máy chủ LibreTranslate tùy chọn (không bắt buộc)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(VietDubSurface2)
                    .border(1.dp, VietDubBorder, RoundedCornerShape(10.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Thêm máy chủ LibreTranslate riêng (tùy chọn)",
                    style = MaterialTheme.typography.titleSmall,
                    color = VietDubTextPrimary,
                )
                Text(
                    text = "Để trống nếu chỉ dùng các API miễn phí ở trên. Có thể nhập dạng URL hoặc URL|API_KEY.",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = libreUrlDraft,
                        onValueChange = { libreUrlDraft = it },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("custom_libre_url_input"),
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = "https://libre.example.com/translate",
                                color = VietDubTextMuted,
                            )
                        },
                        shape = RoundedCornerShape(10.dp),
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
                    OutlinedButton(
                        onClick = { onSaveCustomLibreUrl(libreUrlDraft) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("save_custom_libre_url_button"),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, VietDubBorderActive),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = VietDubSurface,
                            contentColor = VietDubAccent,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Save,
                            contentDescription = "Lưu máy chủ LibreTranslate",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ExternalDictionaryCard(
    stats: ExternalDictionaryStats,
    useDictionaryBeforeApi: Boolean,
    onSetUseDictionaryBeforeApi: (Boolean) -> Unit,
    onDownloadOnlinePack: (OnlineDictionaryPack) -> Unit,
    onRestoreBuiltinDictionary: () -> Unit,
    onPickDictionaryFileReplace: () -> Unit,
    onPickDictionaryFileAppend: () -> Unit,
    onImportDictionaryText: (rawText: String, append: Boolean) -> Unit,
    onClearDictionary: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showPasteDialog by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var showClearConfirm by remember { mutableStateOf(false) }

    TonalFlatCard(
        modifier = modifier,
        borderColor = if (stats.isLoaded) VietDubBorderActive else VietDubBorder,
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
                Icon(
                    imageVector = Icons.Default.MenuBook,
                    contentDescription = null,
                    tint = VietDubCyan,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Từ điển của app (Dịch không cần API)",
                    style = MaterialTheme.typography.titleMedium,
                    color = VietDubTextPrimary,
                )
            }
            StatusPill(
                text = if (stats.isLoaded) "${stats.entryCount} mục" else "Trống",
                containerColor = if (stats.isLoaded) VietDubSelected else VietDubSurface2,
                contentColor = if (stats.isLoaded) VietDubAccent else VietDubTextMuted,
            )
        }

        Text(
            text = if (stats.isLoaded) {
                "Đang có: ${stats.sourceName ?: "Từ điển của app"} (${stats.entryCount} mục). Sẵn sàng dịch offline tức thì hoặc dịch nhanh trước khi gọi API."
            } else {
                "App có sẵn từ điển mặc định và kho từ điển mở tải 1 chạm từ mạng (Anh–Việt 109K, Trung–Việt VietPhrase). Bạn cũng có thể nạp thêm tệp riêng."
            },
            style = MaterialTheme.typography.bodySmall,
            color = VietDubTextSecondary,
        )

        // Kho gói từ điển mở tải 1 chạm ngay trong app
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(VietDubSurface2)
                .border(1.dp, VietDubBorderActive, RoundedCornerShape(10.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Tải thêm kho từ điển đầy đủ cho app (1 chạm · Miễn phí)",
                style = MaterialTheme.typography.titleSmall,
                color = VietDubTextPrimary,
            )

            if (stats.isDownloading && !stats.downloadStatusMessage.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = VietDubCyan,
                    )
                    Text(
                        text = stats.downloadStatusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = VietDubCyan,
                    )
                }
            }

            BuiltinDictionaryCatalog.packs.forEach { pack ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(VietDubSurface)
                        .border(1.dp, VietDubBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = pack.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = VietDubTextPrimary,
                        )
                        Text(
                            text = pack.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = VietDubTextSecondary,
                        )
                    }
                    Button(
                        onClick = { onDownloadOnlinePack(pack) },
                        enabled = !stats.isDownloading,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("download_dict_pack_${pack.id}"),
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VietDubAccent,
                            contentColor = VietDubOnAccent,
                            disabledContainerColor = VietDubSurface2,
                            disabledContentColor = VietDubTextMuted,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Default.CloudDownload,
                            contentDescription = "Tải ${pack.title}",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Tải")
                    }
                }
            }

            if (!stats.isLoaded) {
                OutlinedButton(
                    onClick = onRestoreBuiltinDictionary,
                    enabled = !stats.isDownloading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("restore_builtin_dictionary_button"),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, VietDubBorderActive),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = VietDubSurface,
                        contentColor = VietDubAccent,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Khôi phục từ điển mặc định của app")
                }
            }
        }

        // Công tắc ưu tiên từ điển trước khi gọi API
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
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Ưu tiên từ điển của app trước khi gọi API",
                    style = MaterialTheme.typography.titleSmall,
                    color = VietDubTextPrimary,
                )
                Text(
                    text = "Các câu khớp từ điển sẽ dịch tức thì 0 ms mà không tốn lượt gọi mạng.",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextSecondary,
                )
            }
            Switch(
                checked = useDictionaryBeforeApi,
                onCheckedChange = onSetUseDictionaryBeforeApi,
                modifier = Modifier.testTag("use_dict_before_api_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VietDubOnAccent,
                    checkedTrackColor = VietDubAccent,
                    uncheckedThumbColor = VietDubTextSecondary,
                    uncheckedTrackColor = VietDubSurface,
                ),
            )
        }

        // Các nút nạp tệp riêng / dán / gộp / xóa từ điển
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onPickDictionaryFileReplace,
                enabled = !stats.isDownloading,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("pick_dictionary_file_button"),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, VietDubBorderActive),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = VietDubSurface2,
                    contentColor = VietDubAccent,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.UploadFile,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (stats.isLoaded) "Thay tệp riêng" else "Chọn tệp từ máy")
            }

            OutlinedButton(
                onClick = { showPasteDialog = true },
                enabled = !stats.isDownloading,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("paste_dictionary_button"),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, VietDubBorderActive),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = VietDubSurface2,
                    contentColor = VietDubCyan,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.ContentPaste,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Dán nhanh")
            }
        }

        if (stats.isLoaded) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onPickDictionaryFileAppend,
                    enabled = !stats.isDownloading,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("append_dictionary_file_button"),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, VietDubBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = VietDubSurface2,
                        contentColor = VietDubTextPrimary,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Gộp thêm tệp")
                }

                OutlinedButton(
                    onClick = { showClearConfirm = true },
                    enabled = !stats.isDownloading,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("clear_dictionary_button"),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, VietDubDanger),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = VietDubSurface2,
                        contentColor = VietDubDanger,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "Xóa từ điển",
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Xóa")
                }
            }
        }
    }

    if (showPasteDialog) {
        AlertDialog(
            onDismissRequest = { showPasteDialog = false },
            containerColor = VietDubSurface,
            titleContentColor = VietDubTextPrimary,
            textContentColor = VietDubTextSecondary,
            title = {
                Text("Dán danh sách từ điển")
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Mỗi dòng 1 cặp dạng từ=nghĩa, từ<Tab>nghĩa, FVDP @từ, CSV hoặc JSON:",
                        style = MaterialTheme.typography.bodySmall,
                        color = VietDubTextSecondary,
                    )
                    OutlinedTextField(
                        value = pasteText,
                        onValueChange = { pasteText = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 140.dp, max = 220.dp)
                            .testTag("paste_dictionary_input"),
                        placeholder = {
                            Text(
                                text = "hello=xin chào\ngood morning=chào buổi sáng\n你好=xin chào",
                                color = VietDubTextMuted,
                            )
                        },
                        shape = RoundedCornerShape(10.dp),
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
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (pasteText.isNotBlank()) {
                            onImportDictionaryText(pasteText, true)
                            pasteText = ""
                            showPasteDialog = false
                        }
                    },
                    modifier = Modifier.testTag("confirm_paste_dictionary_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VietDubAccent,
                        contentColor = VietDubOnAccent,
                    ),
                ) {
                    Text("Lưu & gộp")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showPasteDialog = false },
                    modifier = Modifier.testTag("cancel_paste_dictionary_button"),
                ) {
                    Text("Hủy", color = VietDubTextSecondary)
                }
            },
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            containerColor = VietDubSurface,
            titleContentColor = VietDubWarning,
            textContentColor = VietDubTextSecondary,
            title = {
                Text("Xóa từ điển trên máy?")
            },
            text = {
                Text("Toàn bộ ${stats.entryCount} mục từ điển đang lưu sẽ bị xóa. Bạn luôn có thể bấm khôi phục hoặc tải lại sau.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirm = false
                        onClearDictionary()
                    },
                    modifier = Modifier.testTag("confirm_clear_dictionary_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VietDubDanger,
                        contentColor = VietDubTextPrimary,
                    ),
                ) {
                    Text("Xóa hẳn")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showClearConfirm = false },
                    modifier = Modifier.testTag("cancel_clear_dictionary_button"),
                ) {
                    Text("Giữ lại", color = VietDubTextSecondary)
                }
            },
        )
    }
}
