package com.example.ui.components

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.tts.SpeakerDetector
import com.example.domain.model.CharacterRole
import com.example.domain.model.VoiceOption
import com.example.ui.theme.VietDubAccent
import com.example.ui.theme.VietDubBorder
import com.example.ui.theme.VietDubBorderActive
import com.example.ui.theme.VietDubCyan
import com.example.ui.theme.VietDubDanger
import com.example.ui.theme.VietDubSelected
import com.example.ui.theme.VietDubSpeaker5
import com.example.ui.theme.VietDubSpeaker6
import com.example.ui.theme.VietDubSurface
import com.example.ui.theme.VietDubSurface2
import com.example.ui.theme.VietDubTextMuted
import com.example.ui.theme.VietDubTextPrimary
import com.example.ui.theme.VietDubTextSecondary
import com.example.ui.theme.VietDubWarning

fun speakerColorFor(colorIndex: Int): Color {
    return when (colorIndex % 6) {
        0 -> VietDubAccent
        1 -> VietDubCyan
        2 -> VietDubWarning
        3 -> VietDubDanger
        4 -> VietDubSpeaker5
        else -> VietDubSpeaker6
    }
}

@Composable
fun CharacterCastCard(
    characters: List<CharacterRole>,
    cueCountBySpeaker: Map<String, Int>,
    availableVoices: List<VoiceOption>,
    isPreviewingVoice: Boolean,
    previewingVoiceId: String?,
    isBusy: Boolean,
    canAutoSplit: Boolean,
    onAddCharacter: () -> Unit,
    onRemoveCharacter: (String) -> Unit,
    onSelectCharacterVoice: (roleId: String, voiceId: String) -> Unit,
    onPreviewVoice: (VoiceOption) -> Unit,
    onAutoSplitRoles: () -> Unit,
    onUnifySingleRole: () -> Unit,
) {
    val usableVoices = remember(availableVoices) { availableVoices.filter { it.isAvailableNow } }

    TonalFlatCard(
        containerColor = VietDubSurface,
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
                    imageVector = Icons.Default.Groups,
                    contentDescription = null,
                    tint = VietDubAccent,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Giọng từng nhân vật (${characters.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = VietDubTextPrimary,
                )
            }
            StatusPill(
                text = "${usableVoices.size} giọng miễn phí",
                containerColor = VietDubSelected,
                contentColor = VietDubAccent,
            )
        }

        Text(
            text = "Mỗi nhân vật dùng một giọng miễn phí riêng. Chạm nhãn nhân vật ở từng câu bên dưới để đổi vai 1 chạm.",
            style = MaterialTheme.typography.bodySmall,
            color = VietDubTextSecondary,
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            characters.forEach { role ->
                CharacterRoleRow(
                    role = role,
                    cueCount = cueCountBySpeaker[role.id] ?: 0,
                    usableVoices = usableVoices,
                    isPreviewingVoice = isPreviewingVoice,
                    previewingVoiceId = previewingVoiceId,
                    canRemove = characters.size > 1 && !isBusy,
                    isBusy = isBusy,
                    onSelectVoice = { voiceId -> onSelectCharacterVoice(role.id, voiceId) },
                    onPreviewVoice = onPreviewVoice,
                    onRemove = { onRemoveCharacter(role.id) },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onAddCharacter,
                enabled = !isBusy && characters.size < SpeakerDetector.MAX_CHARACTERS,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("add_character_button"),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                border = BorderStroke(1.dp, VietDubBorderActive),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = VietDubSurface2,
                    contentColor = VietDubAccent,
                    disabledContentColor = VietDubTextMuted,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Thêm nhân vật",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (canAutoSplit) {
                OutlinedButton(
                    onClick = onAutoSplitRoles,
                    enabled = !isBusy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("auto_split_characters_button"),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    border = BorderStroke(1.dp, VietDubBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = VietDubSurface2,
                        contentColor = VietDubCyan,
                        disabledContentColor = VietDubTextMuted,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.SwapHoriz,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (characters.size <= 1) "Chia 2 vai" else "Chia ${characters.size} vai",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (characters.size > 1) {
            OutlinedButton(
                onClick = onUnifySingleRole,
                enabled = !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("unify_single_character_button"),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                border = BorderStroke(1.dp, VietDubBorder),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = VietDubSurface2,
                    contentColor = VietDubTextSecondary,
                    disabledContentColor = VietDubTextMuted,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Gộp tất cả về 1 giọng thống nhất")
            }
        }
    }
}

@Composable
private fun CharacterRoleRow(
    role: CharacterRole,
    cueCount: Int,
    usableVoices: List<VoiceOption>,
    isPreviewingVoice: Boolean,
    previewingVoiceId: String?,
    canRemove: Boolean,
    isBusy: Boolean,
    onSelectVoice: (String) -> Unit,
    onPreviewVoice: (VoiceOption) -> Unit,
    onRemove: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedVoice = usableVoices.firstOrNull { it.id == role.voiceId } ?: usableVoices.firstOrNull()
    val roleColor = speakerColorFor(role.colorIndex)
    val isThisVoicePlaying = isPreviewingVoice && selectedVoice != null && previewingVoiceId == selectedVoice.id

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(VietDubSurface2)
            .border(1.dp, VietDubBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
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
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(roleColor),
                )
                Text(
                    text = role.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = roleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "· $cueCount câu",
                    style = MaterialTheme.typography.labelSmall,
                    color = VietDubTextSecondary,
                )
            }

            if (canRemove) {
                IconButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("remove_character_${role.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Xóa ${role.name}",
                        tint = VietDubTextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(VietDubSurface)
                        .border(1.dp, VietDubBorder, RoundedCornerShape(8.dp))
                        .clickable(enabled = !isBusy) { expanded = true }
                        .testTag("character_voice_picker_${role.id}")
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selectedVoice?.name ?: "Giọng mặc định",
                            style = MaterialTheme.typography.bodySmall,
                            color = VietDubTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = selectedVoice?.badge ?: "Miễn phí",
                            style = MaterialTheme.typography.labelSmall,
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
                    usableVoices.forEach { voice ->
                        val isSelected = voice.id == selectedVoice?.id
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        text = voice.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (isSelected) VietDubAccent else VietDubTextPrimary,
                                    )
                                    Text(
                                        text = voice.badge,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = VietDubCyan,
                                    )
                                }
                            },
                            onClick = {
                                expanded = false
                                onSelectVoice(voice.id)
                            },
                        )
                    }
                }
            }

            IconButton(
                onClick = { selectedVoice?.let(onPreviewVoice) },
                enabled = selectedVoice != null,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isThisVoicePlaying) VietDubSelected else VietDubSurface)
                    .border(
                        width = 1.dp,
                        color = if (isThisVoicePlaying) VietDubAccent else VietDubBorder,
                        shape = RoundedCornerShape(8.dp),
                    )
                    .testTag("preview_character_voice_${role.id}"),
            ) {
                Icon(
                    imageVector = if (isThisVoicePlaying) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = if (isThisVoicePlaying) "Dừng nghe thử" else "Nghe thử giọng ${role.name}",
                    tint = if (isThisVoicePlaying) VietDubAccent else VietDubCyan,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
fun SpeakerAssignChip(
    role: CharacterRole,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val roleColor = speakerColorFor(role.colorIndex)
    Row(
        modifier = modifier
            .heightIn(min = 32.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(VietDubSurface2)
            .border(1.dp, roleColor.copy(alpha = 0.55f), RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = Icons.Default.RecordVoiceOver,
            contentDescription = "Đổi nhân vật cho câu này",
            tint = roleColor,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = role.name,
            style = MaterialTheme.typography.labelSmall,
            color = roleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
