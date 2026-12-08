package com.example.data.tts

/**
 * Chuẩn hóa văn bản trước khi đưa vào bộ đọc giọng nói (TTS):
 * - Nhận diện và loại bỏ dấu gạch đầu dòng, dấu gạch hội thoại (-, –, —, •, *, >>) để TTS không đọc "trừ" / "gạch ngang".
 * - Giữ nguyên phép toán cộng/trừ thật (ví dụ: "10 - 3", "1 + 1 = 2") và số âm ("-5 độ", "-10%").
 * - Giữ nguyên từ nối có gạch ngang liền (ví dụ: "Wi-Fi", "Covid-19").
 * - Loại bỏ chú thích không phải lời thoại ([Âm nhạc], [Music], [Vỗ tay], ♪...♪) để tránh đọc thừa hoặc gây lỗi WAV rỗng.
 */
object TtsTextSanitizer {

    // Chú thích âm thanh/sân khấu nằm trong ngoặc vuông hoặc dấu nốt nhạc
    private val musicNoteCueRegex = Regex("""[♪♫]+[^♪♫]*[♪♫]+|[♪♫]+""")
    private val bracketStageCueRegex = Regex(
        """\[[^\]]{1,40}]|\((?:âm nhạc|nhạc|cười|tiếng cười|vỗ tay|thở dài|music|laughter|applause|cheering|sighs?|inaudible|silence)\)""",
        RegexOption.IGNORE_CASE,
    )

    // Dấu trang trí lặp lại (---, ___, ***, ===, ~~~)
    private val repeatedDecoratorsRegex = Regex("""[-–—_*=~#]{2,}""")

    // Khi phụ đề 2 dòng có gạch hội thoại ở dòng sau ("- Xin chào\n- Khỏe không?"), chèn dấu phẩy nghỉ nhịp thay vì dính chữ
    private val multilineDialogueBreakRegex =
        Regex("""(?<=[^\s.!?…,;:])\n\s*(?:>{1,3}|[•·▪▫◦‣*]|[-–—]+)\s*(?=\p{L})""")

    // Dấu đầu dòng / ký hiệu chuyển người nói ở đầu chuỗi hoặc sau dấu xuống dòng:
    // Khớp "-", "–", "—", "•", "·", "*", ">>", "+", chỉ khi KHÔNG đứng ngay trước chữ số (tránh xóa số âm "-5", "+10")
    private val leadingBulletWithSpaceRegex = Regex("""(?m)^\s*(?:>{1,3}|[•·▪▫◦‣*+]|[-–—]+)\s+(?!\d)""")
    private val leadingDashBeforeLetterRegex = Regex("""(?m)^\s*[-–—•·*]+\s*(?=\p{L})""")

    // Dấu gạch hội thoại / ngăn cách nằm giữa câu (có khoảng trắng hai bên), KHÔNG phải phép trừ giữa 2 chữ số
    // Ví dụ: "Xin chào - Tôi là Nam" -> "Xin chào, Tôi là Nam"; còn "10 - 3" giữ nguyên!
    private val inlineSeparatorDashRegex = Regex("""(?<!\d)\s+[-–—]\s+(?!\d)""")
    private val inlineLeftNonDigitDashRegex = Regex("""(?<!\d)\s+[-–—]\s+(?=\d)""")
    private val inlineRightNonDigitDashRegex = Regex("""(?<=\d)\s+[-–—]\s+(?!\d)""")

    // Dấu cộng đứng riêng như bullet/kí hiệu không thuộc phép toán (không nằm giữa chữ số hoặc trước số)
    private val strayPlusBulletRegex = Regex("""(?m)^\s*\+\s+(?!\d)""")

    // Ký tự đặc biệt hay bị TTS đọc thành chữ thừa
    private val straySymbolsRegex = Regex("""[|\\~^`<>_•▪▫◦‣★☆►▶●○■□]+""")
    private val asteriskEmphasisRegex = Regex("""\*+""")

    // Kiểm tra còn ký tự chữ hoặc số thực sự để đọc hay không
    private val hasSpeakableCharRegex = Regex("""[\p{L}\d]""")
    private val multiSpaceRegex = Regex("""\s+""")
    private val multiCommaRegex = Regex("""(,\s*){2,}""")

    fun sanitizeForSpeech(rawText: String): String {
        if (rawText.isBlank()) return ""

        var text = rawText
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()

        // 1. Bỏ ký hiệu nốt nhạc và chú thích [Âm nhạc], [Applause]...
        text = text.replace(musicNoteCueRegex, " ")
        text = text.replace(bracketStageCueRegex, " ")

        // 2. Bỏ đường kẻ / ký tự lặp --- ___ *** ===
        text = text.replace(repeatedDecoratorsRegex, " ")

        // 3. Nhận diện và bỏ dấu gạch đầu dòng / dấu hội thoại đầu dòng (giữ số âm "-5", "+10")
        text = text.replace(multilineDialogueBreakRegex, ", ")
        text = text.replace(strayPlusBulletRegex, "")
        text = text.replace(leadingBulletWithSpaceRegex, "")
        text = text.replace(leadingDashBeforeLetterRegex, "")

        // 4. Đổi dấu gạch ngăn cách giữa câu (" - ", " – ", " — ") thành dấu phẩy nghỉ nhẹ,
        //    nhưng tuyệt đối giữ nguyên phép trừ "10 - 3"
        text = text.replace(inlineSeparatorDashRegex, ", ")
        text = text.replace(inlineLeftNonDigitDashRegex, ", ")
        text = text.replace(inlineRightNonDigitDashRegex, ", ")

        // 5. Loại bỏ ký tự đặc biệt thừa (*, |, \, ~, ^, `, <, >...)
        text = text.replace(asteriskEmphasisRegex, "")
        text = text.replace(straySymbolsRegex, " ")

        // 6. Gộp dòng & làm sạch dấu câu thừa ở đầu chuỗi
        text = text
            .replace('\n', ' ')
            .replace(multiCommaRegex, ", ")
            .replace(multiSpaceRegex, " ")
            .trim()
            .trimStart(',', ';', ':')
            .trim()

        // Nếu chỉ còn dấu câu/ký hiệu không có chữ hay số -> trả rỗng để bỏ qua không đọc
        if (!hasSpeakableCharRegex.containsMatchIn(text)) {
            return ""
        }

        return text
    }
}
