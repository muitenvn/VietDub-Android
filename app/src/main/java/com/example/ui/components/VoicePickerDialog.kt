package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.domain.model.VoiceOption
import com.example.domain.model.VoiceProviderType
import com.example.ui.theme.VietDubAccent
import com.example.ui.theme.VietDubBorder
import com.example.ui.theme.VietDubBorderActive
import com.example.ui.theme.VietDubCyan
import com.example.ui.theme.VietDubSelected
import com.example.ui.theme.VietDubSurface
import com.example.ui.theme.VietDubSurface2
import com.example.ui.theme.VietDubTextMuted
import com.example.ui.theme.VietDubTextPrimary
import com.example.ui.theme.VietDubTextSecondary
import com.example.ui.theme.VietDubWarning

private enum class VoiceFilterCategory(val label: String) {
    ALL("Tất cả"),
    EDGE("Edge Neural"),
    GOOGLE("Google Dịch"),
    ANDROID("Hệ thống máy"),
}

@Composable
fun VoicePickerDialog(
    title: String,
    voices: List<VoiceOption>,
    selectedVoiceId: String?,
    isPreviewingVoice: Boolean,
    previewingVoiceId: String?,
    previewErrorMessage: String? = null,
    onSelectVoice: (VoiceOption) -> Unit,
    onPreviewVoice: (VoiceOption) -> Unit,
    onDismiss: () -> Unit,
) {
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(VoiceFilterCategory.ALL) }

    val edgeCount = remember(voices) {
        voices.count { it.providerType == VoiceProviderType.FREE_ONLINE_EDGE_STAGE2 }
    }
    val googleCount = remember(voices) {
        voices.count { it.providerType == VoiceProviderType.GOOGLE_TRANSLATE_FREE_ONLINE }
    }
    val androidCount = remember(voices) {
        voices.count { it.providerType == VoiceProviderType.ANDROID_SYSTEM_TTS }
    }

    val filteredVoices = remember(voices, searchQuery, activeFilter) {
        val q = searchQuery.trim().lowercase()
        voices.filter { voice ->
            val matchCategory = when (activeFilter) {
                VoiceFilterCategory.ALL -> true
                VoiceFilterCategory.EDGE -> voice.providerType == VoiceProviderType.FREE_ONLINE_EDGE_STAGE2
                VoiceFilterCategory.GOOGLE -> voice.providerType == VoiceProviderType.GOOGLE_TRANSLATE_FREE_ONLINE
                VoiceFilterCategory.ANDROID -> voice.providerType == VoiceProviderType.ANDROID_SYSTEM_TTS
            }
            val matchQuery = q.isEmpty() ||
                voice.name.lowercase().contains(q) ||
                voice.badge.lowercase().contains(q)
            matchCategory && matchQuery
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 560.dp)
                .heightIn(max = 640.dp)
                .testTag("voice_picker_dialog"),
            shape = RoundedCornerShape(16.dp),
            color = VietDubSurface,
            border = BorderStroke(1.dp, VietDubBorderActive),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.RecordVoiceOver,
                            contentDescription = null,
                            tint = VietDubAccent,
                            modifier = Modifier.size(22.dp),
                        )
                        Column {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                color = VietDubTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${voices.size} giọng (${edgeCount} Edge · ${googleCount} Google · ${androidCount} Hệ thống)",
                                style = MaterialTheme.typography.labelSmall,
                                color = VietDubTextSecondary,
                            )
                        }
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("voice_picker_close_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Đóng hộp chọn giọng",
                            tint = VietDubTextSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // Thanh tìm kiếm
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = {
                        Text(
                            text = "Tìm tên giọng (ví dụ: Hoài My, Nam, offline...)",
                            style = MaterialTheme.typography.bodySmall,
                            color = VietDubTextMuted,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = VietDubTextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Xóa tìm kiếm",
                                    tint = VietDubTextSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("voice_picker_search_input"),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = VietDubBorderActive,
                        unfocusedBorderColor = VietDubBorder,
                        focusedContainerColor = VietDubSurface2,
                        unfocusedContainerColor = VietDubSurface2,
                        focusedTextColor = VietDubTextPrimary,
                        unfocusedTextColor = VietDubTextPrimary,
                    ),
                )

                // Bộ lọc nguồn giọng
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VoiceFilterCategory.entries.forEach { cat ->
                        val count = when (cat) {
                            VoiceFilterCategory.ALL -> voices.size
                            VoiceFilterCategory.EDGE -> edgeCount
                            VoiceFilterCategory.GOOGLE -> googleCount
                            VoiceFilterCategory.ANDROID -> androidCount
                        }
                        val selected = activeFilter == cat
                        Row(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) VietDubSelected else VietDubSurface2)
                                .border(
                                    width = 1.dp,
                                    color = if (selected) VietDubAccent else VietDubBorder,
                                    shape = RoundedCornerShape(10.dp),
                                )
                                .clickable { activeFilter = cat }
                                .testTag("voice_filter_${cat.name.lowercase()}")
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${cat.label} ($count)",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) VietDubAccent else VietDubTextSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }

                // Cảnh báo lỗi nghe thử trực tuyến (nếu có)
                if (!previewErrorMessage.isNullOrBlank()) {
                    Text(
                        text = previewErrorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = VietDubWarning,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(VietDubSurface2)
                            .border(1.dp, VietDubWarning.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }

                // Danh sách cuộn rộng rãi
                if (filteredVoices.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(min = 120.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Không tìm thấy giọng phù hợp.",
                            style = MaterialTheme.typography.bodySmall,
                            color = VietDubTextMuted,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(vertical = 2.dp),
                    ) {
                        items(filteredVoices, key = { it.id }) { voice ->
                            val isSelected = voice.id == selectedVoiceId
                            val isPlaying = isPreviewingVoice && previewingVoiceId == voice.id
                            val badgeColor = when (voice.providerType) {
                                VoiceProviderType.FREE_ONLINE_EDGE_STAGE2 -> VietDubAccent
                                VoiceProviderType.GOOGLE_TRANSLATE_FREE_ONLINE -> VietDubCyan
                                else -> VietDubTextSecondary
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isSelected) VietDubSelected else VietDubSurface2)
                                    .border(
                                        width = 1.dp,
                                        color = if (isSelected) VietDubAccent else VietDubBorder,
                                        shape = RoundedCornerShape(12.dp),
                                    )
                                    .clickable {
                                        onSelectVoice(voice)
                                        onDismiss()
                                    }
                                    .testTag("voice_picker_item_${voice.id}")
                                    .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Default.CheckCircle,
                                                contentDescription = "Đang chọn",
                                                tint = VietDubAccent,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                        Text(
                                            text = voice.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = if (isSelected) VietDubAccent else VietDubTextPrimary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = voice.badge,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = badgeColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                IconButton(
                                    onClick = { onPreviewVoice(voice) },
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (isPlaying) VietDubSelected else VietDubSurface)
                                        .border(
                                            width = 1.dp,
                                            color = if (isPlaying) VietDubAccent else VietDubBorder,
                                            shape = RoundedCornerShape(10.dp),
                                        )
                                        .testTag("voice_picker_preview_${voice.id}"),
                                ) {
                                    Icon(
                                        imageVector = if (isPlaying) Icons.Default.Stop else Icons.Default.PlayArrow,
                                        contentDescription = if (isPlaying) "Dừng nghe thử ${voice.name}" else "Nghe thử ${voice.name}",
                                        tint = if (isPlaying) VietDubAccent else VietDubCyan,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                // Footer
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, VietDubBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = VietDubSurface2,
                        contentColor = VietDubTextPrimary,
                    ),
                ) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Xong")
                }
            }
        }
    }
}
