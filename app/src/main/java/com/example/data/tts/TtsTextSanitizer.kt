package com.example.data.tts

import java.util.Locale

/**
 * Chuẩn hóa văn bản trước khi dịch / trước khi đưa vào bộ đọc giọng nói (TTS):
 * - Nhận diện và lọc triệt để âm thanh môi trường, tiếng động, tiếng thở/khò khè, tiếng cười, tiếng ho,
 *   nhạc nền ở cả tiếng Anh lẫn tiếng Việt (trong ngoặc `[]`, `()`, `*...*`, nốt nhạc `♪`, hoặc đứng riêng 1 câu).
 * - Loại bỏ dấu gạch đầu dòng, dấu gạch hội thoại (-, –, —, •, *, >>) để TTS không đọc "trừ" / "gạch ngang".
 * - Giữ nguyên phép toán cộng/trừ thật ("10 - 3", "1 + 1 = 2"), số âm ("-5 độ", "-10%"), và từ nối ("Wi-Fi", "Covid-19").
 */
object TtsTextSanitizer {

    // Ký hiệu nốt nhạc (♪ ... ♪)
    private val musicNoteCueRegex = Regex("""[♪♫]+[^♪♫]*[♪♫]+|[♪♫]+""")

    // Chú thích trong ngoặc vuông [...] (thường là SFX / âm thanh môi trường trên YouTube CC: [Music], [Wheezing], [Tiếng thở khò khè]...)
    private val squareBracketCueRegex = Regex("""\[[^\]]{1,80}]""")

    // Chú thích trong ngoặc đơn (...) hoặc dấu sao *...*
    private val parenCueRegex = Regex("""\(([^)]{1,80})\)""")
    private val asteriskStageCueRegex = Regex("""\*([^*\n]{1,50})\*""")

    // Dấu trang trí lặp lại (---, ___, ***, ===, ~~~)
    private val repeatedDecoratorsRegex = Regex("""[-–—_*=~#]{2,}""")

    // Khi phụ đề 2 dòng có gạch hội thoại ở dòng sau ("- Xin chào\n- Khỏe không?"), chèn dấu phẩy nghỉ nhịp thay vì dính chữ
    private val multilineDialogueBreakRegex =
        Regex("""(?<=[^\s.!?…,;:])\n\s*(?:>{1,3}|[•·▪▫◦‣*]|[-–—]+)\s*(?=\p{L})""")

    // Dấu đầu dòng / ký hiệu chuyển người nói ở đầu chuỗi hoặc sau dấu xuống dòng (không xóa số âm "-5", "+10")
    private val leadingBulletWithSpaceRegex = Regex("""(?m)^\s*(?:>{1,3}|[•·▪▫◦‣*+]|[-–—]+)\s+(?!\d)""")
    private val leadingDashBeforeLetterRegex = Regex("""(?m)^\s*[-–—•·*]+\s*(?=\p{L})""")

    // Dấu gạch hội thoại / ngăn cách nằm giữa câu (không phải phép trừ giữa 2 chữ số)
    private val inlineSeparatorDashRegex = Regex("""(?<!\d)\s+[-–—]\s+(?!\d)""")
    private val inlineLeftNonDigitDashRegex = Regex("""(?<!\d)\s+[-–—]\s+(?=\d)""")
    private val inlineRightNonDigitDashRegex = Regex("""(?<=\d)\s+[-–—]\s+(?!\d)""")

    // Dấu cộng đứng riêng như bullet
    private val strayPlusBulletRegex = Regex("""(?m)^\s*\+\s+(?!\d)""")

    // Ký tự đặc biệt hay bị TTS đọc thành chữ thừa
    private val straySymbolsRegex = Regex("""[|\\~^`<>_•▪▫◦‣★☆►▶●○■□]+""")
    private val asteriskEmphasisRegex = Regex("""\*+""")

    // Kiểm tra còn ký tự chữ hoặc số thực sự để đọc hay không
    private val hasSpeakableCharRegex = Regex("""[\p{L}\d]""")
    private val multiSpaceRegex = Regex("""\s+""")
    private val multiCommaRegex = Regex("""(,\s*){2,}""")

    // Từ khóa nhận diện âm thanh môi trường / tiếng động / tiếng thở / tiếng khò khè / tiếng cơ thể (Anh + Việt)
    private val ambientSoundKeywords = listOf(
        // Hơi thở, khò khè, ho, ngáy, tiếng cơ thể (Anh)
        "wheez", "breath", "panting", "pants", "gasp", "sigh", "groan", "grunt", "moan",
        "snor", "cough", "sneez", "sniff", "snort", "throat", "yawn", "hiccup", "gulp",
        "swallow", "chok", "whimper", "sob", "crying", "cries", "weep", "laugh", "chuckl",
        "giggl", "snicker", "cackl", "scream", "shriek", "whisper", "mutter", "mumbl",
        "humming", "whistl", "chew", "slurp", "burp", "spit", "exhal", "inhal",
        // Hơi thở, khò khè, ho, ngáy, tiếng cơ thể (Việt)
        "khò khè", "thở khò khè", "thở dài", "thở gấp", "thở hổn hển", "thở nặng",
        "thở mạnh", "tiếng thở", "hít thở", "hít sâu", "thở ra", "hổn hển",
        "rên rỉ", "tiếng rên", "ngáy", "tiếng ngáy", "tiếng ho", "ho khan", "ho sặc",
        "hắt hơi", "khịt mũi", "hắng giọng", "tiếng ngáp", "nấc cụt", "tiếng khóc",
        "nức nở", "tiếng cười", "cười lớn", "cười khúc khích", "cười khẩy", "cười nhạo",
        "la hét", "tiếng hét", "thì thầm", "lẩm bẩm", "ngâm nga", "huýt sáo",
        // Âm thanh môi trường, nhạc nền, SFX (Anh)
        "music", "singing", "song", "melody", "instrumental", "applause", "clapping",
        "cheering", "booing", "crowd", "chatter", "murmur", "inaudible", "unintelligible",
        "indistinct", "silence", "quiet", "static", "noise", "ambient", "background",
        "sound effect", "sfx", "audio", "echo", "wind", "rain", "thunder", "storm",
        "water", "splash", "fire", "crackl", "footstep", "knock", "door", "slam",
        "creak", "bell", "ringing", "beep", "buzz", "alarm", "siren", "horn", "engine",
        "motor", "traffic", "gunshot", "explosion", "boom", "crash", "bang", "thud",
        "clicking", "typing", "camera", "shutter", "barking", "meow", "chirp", "bird",
        "rooster", "dog", "cat", "phone", "vibrat", "screech", "rustl", "whoosh",
        "rumbl", "rattl", "jingl", "ticking", "clock",
        // Âm thanh môi trường, nhạc nền, SFX (Việt)
        "âm nhạc", "nhạc nền", "tiếng nhạc", "bài hát", "ca hát", "vỗ tay", "tiếng vỗ tay",
        "hoan hô", "đám đông", "xì xào", "không nghe rõ", "im lặng", "tĩnh lặng",
        "tiếng nhiễu", "tiếng ồn", "âm thanh môi trường", "tiếng môi trường", "tiếng nền",
        "hiệu ứng âm thanh", "tiếng gió", "gió thổi", "tiếng mưa", "mưa rơi", "tiếng sấm",
        "tiếng nước", "lửa cháy", "tiếng bước chân", "bước chân", "tiếng gõ cửa", "gõ cửa",
        "tiếng cửa", "đóng cửa", "mở cửa", "tiếng chuông", "chuông reo", "tiếng còi",
        "còi báo động", "tiếng động cơ", "tiếng xe", "tiếng súng", "tiếng nổ", "va chạm",
        "đổ vỡ", "tiếng chó sủa", "chó sủa", "chim hót", "tiếng gà gáy", "tiếng bíp",
        "tiếng rè", "tiếng rít", "tiếng sột soạt", "tiếng lách tách", "tiếng tích tắc",
    )

    // Câu độc lập chỉ chứa mô tả âm thanh môi trường / tiếng thở (không có ngoặc, hay xuất hiện sau khi dịch tự động)
    private val standaloneAmbientExactSet = setOf(
        // Tiếng Anh
        "music", "applause", "laughter", "cheering", "wheezing", "wheeze", "wheezes",
        "breathing", "heavy breathing", "panting", "sigh", "sighs", "sighing",
        "groan", "groans", "groaning", "grunt", "grunts", "grunting", "moan", "moans",
        "snoring", "snore", "snort", "cough", "coughs", "coughing", "sneeze", "sneezing",
        "sniff", "sniffs", "sniffles", "sniffing", "gasp", "gasps", "gasping",
        "chuckle", "chuckles", "chuckling", "giggle", "giggles", "crying", "sobbing",
        "screaming", "screams", "yelling", "whispering", "mumbling", "humming", "whistling",
        "footsteps", "silence", "inaudible", "unintelligible", "static", "background noise",
        "ambient sound", "ambient noise", "applause and cheering", "laughter and applause",
        "clears throat", "throat clearing", "door slams", "door closes", "door opens",
        "phone rings", "phone ringing", "bell rings", "alarm rings", "wind blowing",
        "thunder", "gunshot", "explosion", "barking", "dog barking", "beeping",
        // Tiếng Việt (kể cả sau khi Google Dịch chuyển thể từ tiếng Anh)
        "âm nhạc", "nhạc", "nhạc nền", "tiếng nhạc", "vỗ tay", "tiếng vỗ tay",
        "tiếng cười", "cười", "cười lớn", "cười khúc khích", "hoan hô",
        "khò khè", "thở khò khè", "tiếng khò khè", "tiếng thở khò khè",
        "thở", "tiếng thở", "thở dài", "thở gấp", "thở hổn hển", "thở nặng", "thở nặng nhọc",
        "thở mạnh", "hổn hển", "rên", "rên rỉ", "tiếng rên", "ngáy", "tiếng ngáy",
        "ho", "tiếng ho", "ho sặc sụa", "hắt hơi", "khịt mũi", "hắng giọng",
        "tiếng khóc", "khóc", "nức nở", "la hét", "tiếng hét", "hét lên",
        "tiếng bước chân", "bước chân", "im lặng", "không nghe rõ", "tiếng ồn",
        "tiếng ồn nền", "âm thanh môi trường", "tiếng môi trường", "tiếng gió",
        "tiếng mưa", "tiếng sấm", "tiếng gõ cửa", "tiếng cửa đóng", "tiếng chuông",
        "tiếng còi", "tiếng nổ", "tiếng súng", "tiếng xe", "chó sủa", "chim hót",
        "tiếng bíp", "tiếng rè", "tiếng nhiễu",
    )

    // Từ tượng thanh / tiếng ậm ừ, khò khè, ho, cười ngắn lặp lại khi đứng 1 mình cả câu (không lọc từ trả lời thật như "có", "không", "ừ", "vâng")
    private val vocalNoiseTokenRegex = Regex(
        """^(?:u+h+|u+m+|e+r+m*|a+h+|o+h+|e+h+|h+m+|h+u+h+|m+m+|p+f+t+|s+h+|p+s+t+|b+r+|g+r+|a+r+g+h+|o+o+h+|w+h+o+a+|h+a+(?:h+a+)*|h+e+(?:h+e+)*|h+i+(?:h+i+)*|h+o+(?:h+o+)*|k+h+ò+|k+h+è+|k+h+ụ+|h+ộ+c+|h+ừ+m*|ư+m+|ặ+c+|h+ứ+|h+ì+|h+a+|h+e+)$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Trả về `true` nếu toàn bộ câu chỉ là âm thanh môi trường, nhạc nền, tiếng thở/khò khè hoặc tạp âm không phải lời thoại.
     * Dùng để lọc trước khi dịch lẫn trước khi tạo giọng đọc TTS.
     */
    fun isPureAmbientOrNonSpeech(rawText: String): Boolean {
        if (rawText.isBlank()) return true
        return sanitizeForSpeech(rawText).isEmpty()
    }

    /**
     * Kiểm tra một chuỗi chú thích ngắn (bên trong `(...)`, `[...]`, `*...*` hoặc câu đơn ngắn) có phải mô tả âm thanh môi trường / tiếng động / tiếng thở hay không.
     */
    fun isAmbientSoundDescription(rawText: String): Boolean {
        val cleaned = rawText
            .trim()
            .trim('[', ']', '(', ')', '*', '"', '\'', '“', '”', '.', '!', '?', ',', ';', ':', '-', '–', '—')
            .replace(multiSpaceRegex, " ")
            .lowercase(Locale.ROOT)
        if (cleaned.isEmpty()) return false
        if (cleaned in standaloneAmbientExactSet) return true

        val words = cleaned.split(' ')
        // Chỉ coi là mô tả âm thanh độc lập khi ngắn (<= 5 từ) và chứa từ khóa âm thanh/thở/môi trường
        if (words.size <= 5) {
            if (ambientSoundKeywords.any { kw -> containsWholeOrPrefix(cleaned, kw) }) {
                // Tránh xóa câu thoại bình thường có đại từ nhân xưng rõ ràng như "tôi nghe nhạc", "bạn ho à", "I like music"
                val looksLikeSpokenSentence = words.size >= 3 && words.any { w ->
                    w in spokenPronounGuardSet
                }
                if (!looksLikeSpokenSentence) return true
            }
        }
        return false
    }

    private val spokenPronounGuardSet = setOf(
        "i", "you", "we", "they", "he", "she", "it", "my", "your", "our", "don't", "do", "did", "can", "will", "are", "is", "was",
        "tôi", "mình", "bạn", "anh", "chị", "em", "chúng", "họ", "nó", "ông", "bà", "cô", "chú", "đừng", "hãy", "đang", "đã", "sẽ", "không", "có", "thích", "nghe",
    )

    private fun containsWholeOrPrefix(haystack: String, keyword: String): Boolean {
        val idx = haystack.indexOf(keyword)
        if (idx < 0) return false
        val beforeOk = idx == 0 || !haystack[idx - 1].isLetterOrDigit()
        return beforeOk
    }

    fun sanitizeForSpeech(rawText: String): String {
        if (rawText.isBlank()) return ""

        var text = rawText
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()

        // 1. Bỏ ký hiệu nốt nhạc và chú thích âm thanh trong ngoặc vuông [...]
        text = text.replace(musicNoteCueRegex, " ")
        text = text.replace(squareBracketCueRegex, " ")

        // 2. Bỏ chú thích âm thanh môi trường / tiếng thở / khò khè trong ngoặc đơn (...) và *...*
        text = parenCueRegex.replace(text) { m ->
            val inside = m.groupValues[1]
            if (isAmbientSoundDescription(inside)) " " else m.value
        }
        text = asteriskStageCueRegex.replace(text) { m ->
            val inside = m.groupValues[1]
            if (isAmbientSoundDescription(inside)) " " else inside
        }

        // 3. Bỏ đường kẻ / ký tự lặp --- ___ *** ===
        text = text.replace(repeatedDecoratorsRegex, " ")

        // 4. Nhận diện và bỏ dấu gạch đầu dòng / dấu hội thoại đầu dòng (giữ số âm "-5", "+10")
        text = text.replace(multilineDialogueBreakRegex, ", ")
        text = text.replace(strayPlusBulletRegex, "")
        text = text.replace(leadingBulletWithSpaceRegex, "")
        text = text.replace(leadingDashBeforeLetterRegex, "")

        // 5. Đổi dấu gạch ngăn cách giữa câu (" - ", " – ", " — ") thành dấu phẩy nghỉ nhẹ,
        //    nhưng tuyệt đối giữ nguyên phép trừ "10 - 3"
        text = text.replace(inlineSeparatorDashRegex, ", ")
        text = text.replace(inlineLeftNonDigitDashRegex, ", ")
        text = text.replace(inlineRightNonDigitDashRegex, ", ")

        // 6. Loại bỏ ký tự đặc biệt thừa (*, |, \, ~, ^, `, <, >...)
        text = text.replace(asteriskEmphasisRegex, "")
        text = text.replace(straySymbolsRegex, " ")

        // 7. Gộp dòng & làm sạch dấu câu thừa ở đầu chuỗi
        text = text
            .replace('\n', ' ')
            .replace(multiCommaRegex, ", ")
            .replace(multiSpaceRegex, " ")
            .trim()
            .trimStart(',', ';', ':')
            .trim()

        // 8. Nếu chỉ còn dấu câu/ký hiệu không có chữ hay số -> bỏ qua
        if (!hasSpeakableCharRegex.containsMatchIn(text)) {
            return ""
        }

        // 9. Nếu cả câu còn lại chỉ là mô tả âm thanh môi trường / tiếng thở khò khè (VD: "Khò khè.", "Tiếng bước chân", "Wheezing") -> bỏ qua
        if (isAmbientSoundDescription(text)) {
            return ""
        }

        // 10. Nếu cả câu chỉ gồm 1..4 âm đệm / tiếng khò khè / tiếng cười / tiếng ho vô nghĩa (VD: "uh um", "khò khè", "hahaha", "khụ khụ") -> bỏ qua
        if (isOnlyVocalNoiseTokens(text)) {
            return ""
        }

        return text
    }

    private fun isOnlyVocalNoiseTokens(text: String): Boolean {
        val tokens = text
            .split(Regex("""[\s,;.!?…'"“”‘’\-–—]+"""))
            .filter { it.isNotBlank() }
        if (tokens.isEmpty() || tokens.size > 4) return false
        return tokens.all { vocalNoiseTokenRegex.matches(it) }
    }
}
