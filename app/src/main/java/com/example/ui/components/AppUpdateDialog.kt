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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.update.AppUpdateChecker
import com.example.data.update.AppUpdateInfo
import com.example.ui.state.AppUpdateUiState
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
fun AppUpdateSettingsCard(
    updateState: AppUpdateUiState,
    autoCheckEnabled: Boolean,
    onSetAutoCheckEnabled: (Boolean) -> Unit,
    onCheckNow: () -> Unit,
    onOpenAvailableUpdate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val available = updateState.availableUpdate

    TonalFlatCard(
        modifier = modifier,
        borderColor = if (available != null) VietDubAccent else VietDubBorderActive,
    ) {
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
                    imageVector = Icons.Default.SystemUpdate,
                    contentDescription = null,
                    tint = if (available != null) VietDubAccent else VietDubCyan,
                    modifier = Modifier.size(20.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Cập nhật ứng dụng",
                        style = MaterialTheme.typography.titleSmall,
                        color = VietDubTextPrimary,
                    )
                    Text(
                        text = "Phiên bản hiện tại: ${updateState.currentVersionLabel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = VietDubTextSecondary,
                    )
                }
            }

            if (available != null) {
                StatusPill(
                    text = "Có bản mới",
                    containerColor = VietDubSelected,
                    contentColor = VietDubAccent,
                )
            }
        }

        // Công tắc bật/tắt tự kiểm tra khi mở ứng dụng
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
                    text = "Tự kiểm tra cập nhật khi mở ứng dụng",
                    style = MaterialTheme.typography.titleSmall,
                    color = VietDubTextPrimary,
                )
                Text(
                    text = "Tự đối chiếu bản phát hành mới nhất trên GitHub và mở trình duyệt để bạn tải tệp APK an toàn.",
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextSecondary,
                )
            }
            Switch(
                checked = autoCheckEnabled,
                onCheckedChange = onSetAutoCheckEnabled,
                modifier = Modifier.testTag("auto_check_update_switch"),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VietDubOnAccent,
                    checkedTrackColor = VietDubAccent,
                    uncheckedThumbColor = VietDubTextSecondary,
                    uncheckedTrackColor = VietDubSurface,
                ),
            )
        }

        if (updateState.statusMessage.isNotBlank()) {
            val statusColor = when {
                updateState.isError -> VietDubDanger
                available != null -> VietDubAccent
                else -> VietDubCyan
            }
            Text(
                text = updateState.statusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = statusColor,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onCheckNow,
                enabled = !updateState.isChecking,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("check_update_now_button"),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, VietDubBorderActive),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = VietDubSurface2,
                    contentColor = VietDubTextPrimary,
                ),
            ) {
                if (updateState.isChecking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = VietDubAccent,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Đang kiểm tra...")
                } else {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Kiểm tra ngay")
                }
            }

            if (available != null) {
                Button(
                    onClick = onOpenAvailableUpdate,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("open_available_update_button"),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VietDubAccent,
                        contentColor = VietDubOnAccent,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.NewReleases,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Cập nhật")
                }
            }
        }
    }
}

@Composable
fun AppUpdateDialog(
    updateInfo: AppUpdateInfo,
    currentVersionLabel: String,
    onDownloadUpdate: (String) -> Unit,
    onOpenGitHubRelease: (String) -> Unit,
    onSkipVersion: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sizeLabel = AppUpdateChecker.formatFileSizeMb(updateInfo.apkSizeBytes)
    val notesText = updateInfo.releaseNotes
        .ifBlank { "Bản phát hành mới đã sẵn sàng trên GitHub với các cải tiến và sửa lỗi mới nhất." }
        .take(1500)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .widthIn(max = 520.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(VietDubSurface)
                .border(1.dp, VietDubBorderActive, RoundedCornerShape(16.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.NewReleases,
                    contentDescription = null,
                    tint = VietDubAccent,
                    modifier = Modifier.size(26.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Có bản cập nhật mới",
                        style = MaterialTheme.typography.titleLarge,
                        color = VietDubTextPrimary,
                    )
                    Text(
                        text = "$currentVersionLabel → ${updateInfo.tagName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = VietDubAccent,
                    )
                }
            }

            if (!updateInfo.apkFileName.isNullOrBlank()) {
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
                    Text(
                        text = updateInfo.apkFileName,
                        style = MaterialTheme.typography.bodySmall,
                        color = VietDubTextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    if (sizeLabel.isNotBlank()) {
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusPill(
                            text = sizeLabel,
                            containerColor = VietDubSelected,
                            contentColor = VietDubCyan,
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(VietDubSurface2)
                    .border(1.dp, VietDubBorder, RoundedCornerShape(10.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "Ghi chú phát hành",
                    style = MaterialTheme.typography.labelMedium,
                    color = VietDubWarning,
                )
                Text(
                    text = notesText,
                    style = MaterialTheme.typography.bodySmall,
                    color = VietDubTextSecondary,
                )
            }

            Text(
                text = "Bấm \"Tải bản cập nhật\" sẽ mở trình duyệt tới liên kết GitHub chính thức để tải và cài đặt an toàn.",
                style = MaterialTheme.typography.bodySmall,
                color = VietDubTextMuted,
            )

            Button(
                onClick = { onDownloadUpdate(updateInfo.preferredOpenUrl) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("update_download_button"),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VietDubAccent,
                    contentColor = VietDubOnAccent,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (updateInfo.apkDownloadUrl != null) "Tải bản cập nhật APK" else "Mở trang phát hành")
            }

            OutlinedButton(
                onClick = { onOpenGitHubRelease(updateInfo.releasePageUrl) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("update_github_button"),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, VietDubBorderActive),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = VietDubSurface2,
                    contentColor = VietDubTextPrimary,
                ),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Xem chi tiết trên GitHub")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onSkipVersion,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("update_skip_button"),
                ) {
                    Text(
                        text = "Bỏ qua bản này",
                        color = VietDubTextMuted,
                    )
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("update_later_button"),
                ) {
                    Text(
                        text = "Để sau",
                        color = VietDubTextSecondary,
                    )
                }
            }
        }
    }
}
