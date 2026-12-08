package com.example.data.tts

import com.example.domain.model.CharacterRole
import com.example.domain.model.SubtitleCue
import com.example.domain.model.VoiceOption

/**
 * Tự động nhận diện nhân vật trong phụ đề và gán mỗi nhân vật một giọng đọc miễn phí khác nhau:
 * 1. Phụ đề có tên nhân vật ("Nam: Xin chào", "[Lan] Đi thôi") -> tách đúng từng nhân vật.
 * 2. Phụ đề hội thoại có dấu chuyển lượt ("- ...", ">> ...") -> tự tách luân phiên Nhân vật 1 / Nhân vật 2.
 * 3. Phụ đề thường -> mặc định Nhân vật 1, người dùng có thể thêm nhân vật và đổi vai 1 chạm.
 * Tự loại bỏ tiền tố tên nhân vật trước khi tổng hợp giọng nói.
 */
object SpeakerDetector {

    const val MAX_CHARACTERS = 6

    // Khớp "Tên nhân vật: nội dung" (bắt đầu bằng chữ cái, dài 1..24 ký tự, tối đa 3 từ, không phải URL/giờ)
    private val colonSpeakerRegex = Regex("""^\s*([\p{L}][\p{L}\p{N}\s.'-]{0,23})\s*[:：]\s+(.+)$""")
    // Khớp "[Tên nhân vật] nội dung"
    private val bracketSpeakerRegex = Regex("""^\s*\[([\p{L}][\p{L}\p{N}\s.'-]{0,23})]\s+(.+)$""")
    // Khớp dấu mở đầu lời thoại chuyển người nói ("- ", "– ", "— ", ">>")
    private val dialogueTurnRegex = Regex("""^\s*(?:>{2,3}|[-–—]\s+)(?!\d)""")

    private val nonSpeakerKeywords = setOf(
        "http", "https", "ftp", "www", "note", "lưu ý", "chú ý", "ví dụ", "example",
        "music", "âm nhạc", "nhạc", "cười", "laughter", "applause", "vỗ tay", "sfx",
    )

    fun assignCharacters(
        cues: List<SubtitleCue>,
        availableVoices: List<VoiceOption>,
        defaultVoiceId: String,
    ): Pair<List<SubtitleCue>, List<CharacterRole>> {
        val usableVoices = availableVoices.filter { it.isAvailableNow }
        val fallbackVoiceId = usableVoices.firstOrNull { it.id == defaultVoiceId }?.id
            ?: usableVoices.firstOrNull()?.id
            ?: defaultVoiceId

        if (cues.isEmpty()) {
            return emptyList<SubtitleCue>() to listOf(
                CharacterRole(
                    id = SubtitleCue.DEFAULT_SPEAKER_ID,
                    name = "Nhân vật 1",
                    voiceId = fallbackVoiceId,
                    colorIndex = 0,
                )
            )
        }

        // Bước 1: Quét tên nhân vật tường minh ("Nam: ...", "[Lan] ...")
        val detectedNamesByCue = cues.map { cue ->
            extractExplicitSpeakerName(cue.translatedText)
                ?: extractExplicitSpeakerName(cue.originalText)
        }
        val uniqueExplicitNames = linkedMapOf<String, String>()
        detectedNamesByCue.forEach { name ->
            if (name != null) {
                val key = name.lowercase()
                if (key !in uniqueExplicitNames && uniqueExplicitNames.size < MAX_CHARACTERS) {
                    uniqueExplicitNames[key] = name
                }
            }
        }

        if (uniqueExplicitNames.size >= 2) {
            val usedVoices = mutableSetOf<String>()
            val roles = mutableListOf<CharacterRole>()
            val keyToRoleId = HashMap<String, String>()

            uniqueExplicitNames.entries.forEachIndexed { idx, (normKey, displayName) ->
                val roleId = "char_${idx + 1}"
                val voiceId = if (idx == 0) {
                    fallbackVoiceId
                } else {
                    pickDistinctVoiceId(idx, usableVoices, usedVoices, fallbackVoiceId)
                }
                usedVoices.add(voiceId)
                keyToRoleId[normKey] = roleId
                roles.add(
                    CharacterRole(
                        id = roleId,
                        name = displayName,
                        voiceId = voiceId,
                        colorIndex = idx % MAX_CHARACTERS,
                    )
                )
            }

            var lastSpeakerId = roles.first().id
            val updatedCues = cues.mapIndexed { idx, cue ->
                val detected = detectedNamesByCue[idx]?.lowercase()
                val assignedId = if (detected != null && keyToRoleId.containsKey(detected)) {
                    keyToRoleId.getValue(detected)
                } else {
                    lastSpeakerId
                }
                lastSpeakerId = assignedId
                cue.copy(speakerId = assignedId)
            }
            return updatedCues to roles
        }

        // Bước 2: Nếu không có tên tường minh nhưng có nhiều câu đánh dấu lượt hội thoại ("- ", ">>") -> tách 2 nhân vật luân phiên
        val dialogueCueCount = cues.count { cue ->
            dialogueTurnRegex.containsMatchIn(cue.originalText) ||
                dialogueTurnRegex.containsMatchIn(cue.translatedText)
        }
        if (dialogueCueCount >= 2) {
            val voice1 = fallbackVoiceId
            val voice2 = pickDistinctVoiceId(1, usableVoices, setOf(voice1), fallbackVoiceId)
            val role1 = CharacterRole(id = "char_1", name = "Nhân vật 1", voiceId = voice1, colorIndex = 0)
            val role2 = CharacterRole(id = "char_2", name = "Nhân vật 2", voiceId = voice2, colorIndex = 1)

            var currentIdx = 0
            var seenFirstDialogue = false
            val updatedCues = cues.map { cue ->
                val startsNewTurn = dialogueTurnRegex.containsMatchIn(cue.originalText) ||
                    dialogueTurnRegex.containsMatchIn(cue.translatedText)
                if (startsNewTurn) {
                    if (seenFirstDialogue) {
                        currentIdx = 1 - currentIdx
                    } else {
                        seenFirstDialogue = true
                    }
                }
                cue.copy(speakerId = if (currentIdx == 0) role1.id else role2.id)
            }
            return updatedCues to listOf(role1, role2)
        }

        // Bước 3: Mặc định 1 nhân vật (người dùng có thể bấm "+ Thêm nhân vật" hoặc "Chia 2 vai xen kẽ")
        val defaultRole = CharacterRole(
            id = SubtitleCue.DEFAULT_SPEAKER_ID,
            name = "Nhân vật 1",
            voiceId = fallbackVoiceId,
            colorIndex = 0,
        )
        return cues.map { it.copy(speakerId = defaultRole.id) } to listOf(defaultRole)
    }

    /**
     * Loại bỏ nhãn tên nhân vật ở đầu câu ("Nam: Xin chào" -> "Xin chào") trước khi đọc TTS
     * để giọng đọc của nhân vật đó không tự đọc tên mình lên.
     */
    fun stripSpeakerLabelForSpeech(rawText: String): String {
        val trimmed = rawText.trim()
        val colonMatch = colonSpeakerRegex.matchEntire(trimmed)
        if (colonMatch != null) {
            val name = colonMatch.groupValues[1].trim()
            if (isValidSpeakerName(name)) {
                return colonMatch.groupValues[2].trim()
            }
        }
        val bracketMatch = bracketSpeakerRegex.matchEntire(trimmed)
        if (bracketMatch != null) {
            val name = bracketMatch.groupValues[1].trim()
            if (isValidSpeakerName(name)) {
                return bracketMatch.groupValues[2].trim()
            }
        }
        return trimmed
    }

    fun pickDistinctVoiceId(
        roleIndex: Int,
        availableVoices: List<VoiceOption>,
        usedVoiceIds: Set<String>,
        fallbackVoiceId: String,
    ): String {
        val usable = availableVoices.filter { it.isAvailableNow }
        if (usable.isEmpty()) return fallbackVoiceId

        // Ưu tiên các giọng chưa dùng thuộc nhóm preset nhân vật đa sắc thái trước
        val unused = usable.filter { it.id !in usedVoiceIds }
        if (unused.isNotEmpty()) {
            // Xen kẽ nam/nữ nếu có thể để 2 nhân vật nghe khác biệt rõ rệt ngay lập tức
            val wantFemale = roleIndex % 2 == 1
            val genderMatch = unused.firstOrNull { v ->
                val lower = v.name.lowercase()
                if (wantFemale) {
                    lower.contains("nữ") || lower.contains("trẻ em")
                } else {
                    lower.contains("nam")
                }
            }
            return (genderMatch ?: unused.first()).id
        }

        return usable[roleIndex % usable.size].id
    }

    internal fun extractExplicitSpeakerName(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null

        val colonMatch = colonSpeakerRegex.matchEntire(trimmed)
        if (colonMatch != null) {
            val candidate = colonMatch.groupValues[1].trim()
            if (isValidSpeakerName(candidate)) return candidate
        }

        val bracketMatch = bracketSpeakerRegex.matchEntire(trimmed)
        if (bracketMatch != null) {
            val candidate = bracketMatch.groupValues[1].trim()
            if (isValidSpeakerName(candidate)) return candidate
        }

        return null
    }

    private fun isValidSpeakerName(candidate: String): Boolean {
        if (candidate.isBlank() || candidate.length > 24) return false
        val words = candidate.split(Regex("""\s+"""))
        if (words.size > 3) return false
        val lower = candidate.lowercase()
        if (lower in nonSpeakerKeywords) return false
        if (lower.startsWith("http") || lower.contains("://")) return false
        return candidate.any { it.isLetter() }
    }
}
