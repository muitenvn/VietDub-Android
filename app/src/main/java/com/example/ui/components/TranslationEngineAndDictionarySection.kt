package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import com.example.domain.model.ExternalDictionaryStats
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

@Composable
fun TranslationApiSettingsCard(
    settings: UserSettings,
    onSetTranslationMode: (TranslationMode) -> Unit,
    onToggleEngine: (engineId: String, enabled: Boolean) -> Unit,
    onSaveCustomLibreUrl: (String) -> Unit,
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
                    text = "Chế độ dịch & kho đa API miễn phí",
                    style = MaterialTheme.typography.titleMedium,
                    color = VietDubTextPrimary,
                )
            }
            val pillLabel = when (settings.translationMode) {
                TranslationMode.MULTI_API_FAST -> "${settings.enabledTranslationEngines.size} API"
                TranslationMode.DICTIONARY_ONLY_OFFLINE -> "0 API"
                TranslationMode.SINGLE_GOOGLE_FREE -> "1 API"
            }
            StatusPill(
                text = pillLabel,
                containerColor = VietDubSelected,
                contentColor = VietDubAccent,
            )
        }

        TonalSegmentedRow(
            options = TranslationMode.entries.map { it.name to it.shortLabel },
            selectedKey = settings.translationMode.name,
            onSelect = { key -> onSetTranslationMode(TranslationMode.valueOf(key)) },
            testTagPrefix = "settings_translation_mode",
        )

        val modeHint = when (settings.translationMode) {
            TranslationMode.MULTI_API_FAST ->
                "Chia lô chạy song song qua nhiều API miễn phí cùng lúc giúp dịch nhanh hơn 3–5 lần và tự chuyển nguồn nếu một API bị giới hạn."
            TranslationMode.DICTIONARY_ONLY_OFFLINE ->
                "Dịch tức thì 100% offline trên máy bằng Từ điển ngoài bạn nạp bên dưới — không cần mạng, không gọi API."
            TranslationMode.SINGLE_GOOGLE_FREE ->
                "Chỉ dùng duy nhất Google Dịch miễn phí (ổn định văn phong đồng nhất cho toàn video)."
        }
        Text(
            text = modeHint,
            style = MaterialTheme.typography.bodySmall,
            color = VietDubTextSecondary,
        )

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
                    text = "Từ điển ngoài (Dịch không cần API)",
                    style = MaterialTheme.typography.titleMedium,
                    color = VietDubTextPrimary,
                )
            }
            StatusPill(
                text = if (stats.isLoaded) "${stats.entryCount} mục" else "Chưa nạp",
                containerColor = if (stats.isLoaded) VietDubSelected else VietDubSurface2,
                contentColor = if (stats.isLoaded) VietDubAccent else VietDubTextMuted,
            )
        }

        Text(
            text = if (stats.isLoaded) {
                "Đang nạp: ${stats.sourceName ?: "Từ điển cục bộ"} (${stats.entryCount} mục). Sẵn sàng dịch offline tức thì hoặc kết hợp trước khi gọi API."
            } else {
                "Nạp tệp từ điển .txt (VietPhrase: từ=nghĩa), .tsv, .csv hoặc .json từ máy để dịch nhanh không cần API. Hỗ trợ cả tiếng Anh và tiếng Trung/Nhật/Hàn."
            },
            style = MaterialTheme.typography.bodySmall,
            color = VietDubTextSecondary,
        )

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
                    text = "Ưu tiên từ điển ngoài trước khi gọi API",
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

        // Các nút nạp / gộp / dán / xóa từ điển
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onPickDictionaryFileReplace,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("pick_dictionary_file_button"),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VietDubAccent,
                    contentColor = VietDubOnAccent,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.UploadFile,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (stats.isLoaded) "Thay tệp mới" else "Chọn tệp từ điển")
            }

            OutlinedButton(
                onClick = { showPasteDialog = true },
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
                        contentDescription = "Xóa từ điển ngoài",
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
                Text("Dán danh sách từ điển ngoài")
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Mỗi dòng 1 cặp dạng từ=nghĩa, từ<Tab>nghĩa, CSV hoặc JSON:",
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
                Text("Xóa từ điển ngoài?")
            },
            text = {
                Text("Toàn bộ ${stats.entryCount} mục từ điển đã nạp trên máy sẽ bị xóa. Bạn có chắc muốn tiếp tục không?")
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
