package com.example.data.translation

import com.example.domain.model.SubtitleCue
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Bộ phân tích & dịch nhanh hoàn toàn offline bằng từ điển ngoài (.txt, .tsv, .csv, .json, VietPhrase `=`).
 * Hỗ trợ:
 * - Khớp chính xác cả câu/cụm câu (O(1)).
 * - Khớp cụm từ dài nhất theo biên từ cho ngôn ngữ có khoảng trắng (Anh, Pháp, Đức...).
 * - Khớp tiền tố dài nhất bằng cây Trie cho ngôn ngữ CJK không khoảng trắng (Trung, Nhật, Hàn - kiểu VietPhrase).
 */
object ExternalDictionaryTranslator {

    private val leadingPunctRegex = Regex("""^[\s"'“”‘’(\[{-–—]+""")
    private val trailingPunctRegex = Regex("""[\s"'“”‘’)\]}.,!?;:…]+$""")
    private val multiSpaceRegex = Regex("""\s+""")
    private val speakerPrefixRegex = Regex("""^([\p{L}][\p{L}\p{N}\s.'-]{0,20}\s*[:：]\s+)(.+)$""")
    private val wordOrTokenRegex = Regex("""[\p{L}\p{N}]+(?:['’][\p{L}\p{N}]+)*|[^\p{L}\p{N}\s]+|\s+""")

    private val fvdpTagPrefixRegex = Regex("""^(?:\([^)]{1,45}\)\s*)+""")

    fun parseDictionaryContent(rawContent: String): LinkedHashMap<String, String> {
        val cleaned = rawContent
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .trim()
        if (cleaned.isEmpty()) return LinkedHashMap()

        if (cleaned.startsWith("{") || cleaned.startsWith("[")) {
            val fromJson = parseJsonDictionary(cleaned)
            if (fromJson.isNotEmpty()) return fromJson
        }

        if (looksLikeFvdpDictionary(cleaned)) {
            val fromFvdp = parseFvdpDictionary(cleaned)
            if (fromFvdp.isNotEmpty()) return fromFvdp
        }

        val result = LinkedHashMap<String, String>()
        for (rawLine in cleaned.split("\n")) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue

            val pair = parseLineEntry(line) ?: continue
            val key = normalizeKey(pair.first)
            val value = cleanMeaning(pair.second)
            if (key.isNotEmpty() && value.isNotEmpty()) {
                result[key] = value
            }
        }
        return result
    }

    private fun looksLikeFvdpDictionary(cleaned: String): Boolean {
        var atLines = 0
        var dashLines = 0
        var checked = 0
        var idx = 0
        while (idx < cleaned.length && checked < 80) {
            val end = cleaned.indexOf('\n', idx).let { if (it < 0) cleaned.length else it }
            val line = cleaned.substring(idx, end).trim()
            if (line.isNotEmpty()) {
                checked++
                if (line.startsWith("@") && line.length >= 2) atLines++
                if (line.startsWith("- ") || line.startsWith("-")) dashLines++
            }
            idx = end + 1
        }
        return atLines >= 1 && dashLines >= 1
    }

    /**
     * Phân tích định dạng từ điển mở FVDP (ví dụ anhviet109K.txt):
     * @hello /hə'lou/
     * * thán từ
     * - chào, xin chào
     * =hello!+chào anh!
     */
    private fun parseFvdpDictionary(cleaned: String): LinkedHashMap<String, String> {
        val result = LinkedHashMap<String, String>()
        var currentKey: String? = null
        var hasMeaningForCurrent = false

        var idx = 0
        val len = cleaned.length
        while (idx < len) {
            val end = cleaned.indexOf('\n', idx).let { if (it < 0) len else it }
            val line = cleaned.substring(idx, end).trim()
            idx = end + 1

            if (line.isEmpty()) continue

            if (line.startsWith("@")) {
                val withoutAt = line.substring(1)
                val slashPos = withoutAt.indexOf('/')
                val rawHead = if (slashPos > 0) withoutAt.substring(0, slashPos) else withoutAt
                val normalized = normalizeKey(rawHead)
                currentKey = normalized.takeIf { it.isNotEmpty() }
                hasMeaningForCurrent = currentKey != null && result.containsKey(currentKey)
                continue
            }

            if (currentKey != null && !hasMeaningForCurrent && line.startsWith("-")) {
                val meaning = cleanFvdpMeaning(line.substring(1))
                if (meaning.isNotEmpty()) {
                    result[currentKey] = meaning
                    hasMeaningForCurrent = true
                }
            }
        }
        return result
    }

    private fun cleanFvdpMeaning(raw: String): String {
        var text = raw.trim()
        if (text.isEmpty()) return ""
        // Bỏ nhãn ngữ cảnh đầu dòng kiểu "(từ Mỹ,nghĩa Mỹ) (thông tục)"
        text = text.replace(fvdpTagPrefixRegex, "").trim()
        if (text.isEmpty()) return ""
        // Tách lấy nghĩa chính đầu tiên trước dấu chấm phẩy
        val semi = text.indexOf(';')
        if (semi > 0) {
            text = text.substring(0, semi).trim()
        }
        // Nếu nghĩa vẫn có nhiều cụm ngăn bởi dấu phẩy, lấy cụm gọn đầu tiên để dịch phụ đề tự nhiên
        val comma = text.indexOf(',')
        if (comma > 0 && text.length > 26) {
            text = text.substring(0, comma).trim()
        }
        // Bỏ chú thích trong ngoặc ở cuối nếu dài
        val paren = text.indexOf('(')
        if (paren > 2) {
            text = text.substring(0, paren).trim()
        }
        return text.replace(multiSpaceRegex, " ").trim().trimEnd(',', ';', ':')
    }

    private fun parseJsonDictionary(jsonText: String): LinkedHashMap<String, String> {
        val result = LinkedHashMap<String, String>()
        runCatching {
            if (jsonText.startsWith("{")) {
                val obj = JSONObject(jsonText)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val rawKey = keys.next()
                    val rawVal = obj.opt(rawKey)
                    val valStr = when (rawVal) {
                        is String -> rawVal
                        is JSONArray -> (0 until rawVal.length()).firstNotNullOfOrNull {
                            rawVal.optString(it).takeIf { s -> s.isNotBlank() }
                        }
                        else -> rawVal?.toString()
                    }.orEmpty()
                    val key = normalizeKey(rawKey)
                    val value = cleanMeaning(valStr)
                    if (key.isNotEmpty() && value.isNotEmpty()) {
                        result[key] = value
                    }
                }
            } else {
                val arr = JSONArray(jsonText)
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val rawKey = item.optString("source").ifBlank {
                        item.optString("src").ifBlank {
                            item.optString("key").ifBlank {
                                item.optString("en").ifBlank { item.optString("word") }
                            }
                        }
                    }
                    val rawVal = item.optString("target").ifBlank {
                        item.optString("tgt").ifBlank {
                            item.optString("value").ifBlank {
                                item.optString("vi").ifBlank { item.optString("meaning") }
                            }
                        }
                    }
                    val key = normalizeKey(rawKey)
                    val value = cleanMeaning(rawVal)
                    if (key.isNotEmpty() && value.isNotEmpty()) {
                        result[key] = value
                    }
                }
            }
        }
        if (result.isEmpty() && jsonText.startsWith("{")) {
            val pairRegex = Regex(""""((?:[^"\\]|\\.)*)"\s*:\s*"((?:[^"\\]|\\.)*)"""")
            for (match in pairRegex.findAll(jsonText)) {
                val rawKey = unescapeJsonString(match.groupValues[1])
                val rawVal = unescapeJsonString(match.groupValues[2])
                val key = normalizeKey(rawKey)
                val value = cleanMeaning(rawVal)
                if (key.isNotEmpty() && value.isNotEmpty()) {
                    result[key] = value
                }
            }
        }
        return result
    }

    private fun unescapeJsonString(raw: String): String {
        return raw
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace("\\n", " ")
            .replace("\\t", " ")
    }

    private fun parseLineEntry(line: String): Pair<String, String>? {
        // 1. TSV (tab): phổ biến nhất cho từ điển xuất ra từ Anki/StarDict/Excel
        val tabIdx = line.indexOf('\t')
        if (tabIdx > 0 && tabIdx < line.lastIndex) {
            return unquote(line.substring(0, tabIdx)) to unquote(line.substring(tabIdx + 1))
        }

        // 2. VietPhrase / Names format: key=value
        val eqIdx = line.indexOf('=')
        if (eqIdx > 0 && eqIdx < line.lastIndex) {
            return unquote(line.substring(0, eqIdx)) to unquote(line.substring(eqIdx + 1))
        }

        // 3. Pipe format: key|value
        val pipeIdx = line.indexOf('|')
        if (pipeIdx > 0 && pipeIdx < line.lastIndex) {
            return unquote(line.substring(0, pipeIdx)) to unquote(line.substring(pipeIdx + 1))
        }

        // 4. CSV: "key","value" hoặc key,value (chỉ tách dấu phẩy đầu tiên ngoài dấu ngoặc kép)
        val csvPair = splitFirstCsvComma(line)
        if (csvPair != null) {
            // Bỏ qua dòng tiêu đề CSV phổ biến (source,target / en,vi)
            val kLower = csvPair.first.trim().lowercase(Locale.ROOT)
            val vLower = csvPair.second.trim().lowercase(Locale.ROOT)
            if ((kLower == "source" && vLower == "target") ||
                (kLower == "en" && vLower == "vi") ||
                (kLower == "word" && vLower == "meaning")
            ) {
                return null
            }
            return csvPair
        }

        // 5. Dấu hai chấm: key: value
        val colonIdx = line.indexOf(':')
        if (colonIdx > 0 && colonIdx < line.lastIndex) {
            return unquote(line.substring(0, colonIdx)) to unquote(line.substring(colonIdx + 1))
        }

        return null
    }

    private fun splitFirstCsvComma(line: String): Pair<String, String>? {
        var inQuotes = false
        for (i in line.indices) {
            when (line[i]) {
                '"' -> inQuotes = !inQuotes
                ',' -> if (!inQuotes && i > 0 && i < line.lastIndex) {
                    return unquote(line.substring(0, i)) to unquote(line.substring(i + 1))
                }
            }
        }
        return null
    }

    private fun unquote(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            trimmed.substring(1, trimmed.length - 1).replace("\"\"", "\"").trim()
        } else {
            trimmed
        }
    }

    private fun cleanMeaning(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        // VietPhrase thường chứa nhiều nghĩa ngăn bởi dấu "/" -> ưu tiên lấy nghĩa chính đầu tiên
        val primary = if (trimmed.contains("/") && !trimmed.contains("://")) {
            trimmed.split("/").firstOrNull { it.trim().isNotEmpty() }?.trim() ?: trimmed
        } else {
            trimmed
        }
        return primary.replace(multiSpaceRegex, " ").trim()
    }

    fun normalizeKey(raw: String): String {
        return raw.trim().replace(multiSpaceRegex, " ").lowercase(Locale.ROOT)
    }

    fun formatAsTsv(entries: Map<String, String>): String {
        val sb = StringBuilder(entries.size * 24)
        for ((k, v) in entries) {
            val cleanK = k.replace("\t", " ").replace("\n", " ").trim()
            val cleanV = v.replace("\t", " ").replace("\n", " ").trim()
            if (cleanK.isNotEmpty() && cleanV.isNotEmpty()) {
                sb.append(cleanK).append('\t').append(cleanV).append('\n')
            }
        }
        return sb.toString()
    }

    fun translateCuesOffline(
        cues: List<SubtitleCue>,
        dictionary: CompiledDictionary,
        onProgress: (done: Int, total: Int, statusMessage: String) -> Unit,
    ): List<SubtitleCue> {
        val total = cues.size
        val result = ArrayList<SubtitleCue>(total)
        for ((idx, cue) in cues.withIndex()) {
            val translated = dictionary.translateOffline(cue.originalText)
            result.add(cue.copy(translatedText = translated.ifBlank { cue.originalText }))
            if ((idx + 1) % 50 == 0 || idx == total - 1) {
                onProgress(idx + 1, total, "Đang dịch offline bằng từ điển ngoài (${idx + 1}/$total)...")
            }
        }
        return result
    }

    class CompiledDictionary(entries: Map<String, String>) {

        private class TrieNode {
            val children = HashMap<Char, TrieNode>(4)
            var value: String? = null
        }

        val size: Int = entries.size
        private val exactMap = HashMap<String, String>(entries.size * 4 / 3 + 16)
        private val wordPhraseMap = HashMap<String, String>(entries.size * 4 / 3 + 16)
        private val cjkRoot = TrieNode()
        private var hasCjkEntries = false
        private var maxWordPhraseTokens = 1

        init {
            for ((rawKey, value) in entries) {
                val key = normalizeKey(rawKey)
                if (key.isEmpty() || value.isBlank()) continue
                exactMap[key] = value
                if (containsCjk(key)) {
                    hasCjkEntries = true
                    insertTrie(key, value)
                } else {
                    val wordTokens = extractWordsOnly(key)
                    if (wordTokens.isNotEmpty()) {
                        val phraseKey = wordTokens.joinToString(" ")
                        wordPhraseMap[phraseKey] = value
                        if (wordTokens.size <= MAX_NGRAM_WORDS && wordTokens.size > maxWordPhraseTokens) {
                            maxWordPhraseTokens = wordTokens.size
                        }
                    }
                }
            }
        }

        fun translateExact(text: String): String? {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return null

            // Kiểm tra trực tiếp cả câu
            val direct = exactMap[normalizeKey(trimmed)]
            if (direct != null) return direct

            // Kiểm tra sau khi tách dấu câu đầu/cuối (ví dụ "Hello!" -> "Xin chào!")
            val lead = leadingPunctRegex.find(trimmed)?.value.orEmpty()
            val afterLead = trimmed.removePrefix(lead)
            val trail = trailingPunctRegex.find(afterLead)?.value.orEmpty()
            val core = afterLead.removeSuffix(trail).trim()
            if (core.isNotEmpty()) {
                val coreMatch = exactMap[normalizeKey(core)]
                if (coreMatch != null) {
                    val cased = if (core.firstOrNull()?.isUpperCase() == true) {
                        capitalizeFirst(coreMatch)
                    } else {
                        coreMatch
                    }
                    return "$lead$cased$trail"
                }
            }
            return null
        }

        fun translateOffline(text: String): String {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return ""

            // Bảo toàn nhãn tên nhân vật nếu có ("Nam: Hello world")
            val speakerMatch = speakerPrefixRegex.matchEntire(trimmed)
            if (speakerMatch != null) {
                val prefix = speakerMatch.groupValues[1]
                val body = speakerMatch.groupValues[2]
                return prefix + translateBodyOffline(body)
            }
            return translateBodyOffline(trimmed)
        }

        private fun translateBodyOffline(body: String): String {
            translateExact(body)?.let { return it }

            return if (hasCjkEntries && containsCjk(body)) {
                translateCjkWithTrie(body)
            } else {
                translateWordTokens(body)
            }
        }

        private fun translateCjkWithTrie(text: String): String {
            val lower = text.lowercase(Locale.ROOT)
            val out = StringBuilder(text.length * 2)
            var i = 0
            while (i < lower.length) {
                var node = cjkRoot
                var bestVal: String? = null
                var bestEnd = i
                var j = i
                while (j < lower.length) {
                    val next = node.children[lower[j]] ?: break
                    node = next
                    j++
                    if (node.value != null) {
                        bestVal = node.value
                        bestEnd = j
                    }
                }
                if (bestVal != null) {
                    if (out.isNotEmpty() && !out.last().isWhitespace() && out.last() !in "([{\"“‘") {
                        out.append(' ')
                    }
                    out.append(bestVal)
                    i = bestEnd
                } else {
                    val ch = text[i]
                    if (ch in "，。！？；：、" ) {
                        out.append(
                            when (ch) {
                                '，' -> ", "
                                '。' -> ". "
                                '！' -> "! "
                                '？' -> "? "
                                '；' -> "; "
                                '：' -> ": "
                                '、' -> ", "
                                else -> ch.toString()
                            }
                        )
                    } else {
                        out.append(ch)
                    }
                    i++
                }
            }
            return cleanupPunctuationSpacing(out.toString())
        }

        private fun translateWordTokens(text: String): String {
            val rawTokens = wordOrTokenRegex.findAll(text).map { it.value }.toList()
            if (rawTokens.isEmpty()) return text

            val out = StringBuilder(text.length * 2)
            var idx = 0
            while (idx < rawTokens.size) {
                val token = rawTokens[idx]
                if (!isWordToken(token)) {
                    out.append(token)
                    idx++
                    continue
                }

                // Gom tối đa maxWordPhraseTokens từ liên tiếp (chỉ ngăn bởi khoảng trắng) để khớp cụm từ dài nhất
                val candidateWordIndices = ArrayList<Int>(maxWordPhraseTokens)
                val candidateWordsLower = ArrayList<String>(maxWordPhraseTokens)
                var scan = idx
                while (scan < rawTokens.size && candidateWordIndices.size < maxWordPhraseTokens) {
                    val t = rawTokens[scan]
                    if (isWordToken(t)) {
                        candidateWordIndices.add(scan)
                        candidateWordsLower.add(t.lowercase(Locale.ROOT))
                        scan++
                    } else if (t.isBlank()) {
                        scan++
                    } else {
                        break
                    }
                }

                var matchedTranslation: String? = null
                var matchedLastTokenIdx = idx
                for (len in candidateWordsLower.size downTo 1) {
                    val phraseKey = candidateWordsLower.subList(0, len).joinToString(" ")
                    val found = wordPhraseMap[phraseKey]
                    if (found != null) {
                        matchedTranslation = found
                        matchedLastTokenIdx = candidateWordIndices[len - 1]
                        break
                    }
                }

                if (matchedTranslation != null) {
                    val firstWord = rawTokens[idx]
                    val cased = if (firstWord.firstOrNull()?.isUpperCase() == true && out.isEmpty()) {
                        capitalizeFirst(matchedTranslation)
                    } else {
                        matchedTranslation
                    }
                    out.append(cased)
                    idx = matchedLastTokenIdx + 1
                } else {
                    out.append(token)
                    idx++
                }
            }
            return cleanupPunctuationSpacing(out.toString())
        }

        private fun insertTrie(key: String, value: String) {
            var node = cjkRoot
            for (ch in key) {
                node = node.children.getOrPut(ch) { TrieNode() }
            }
            node.value = value
        }

        private fun extractWordsOnly(text: String): List<String> {
            return wordOrTokenRegex.findAll(text)
                .map { it.value }
                .filter { isWordToken(it) }
                .map { it.lowercase(Locale.ROOT) }
                .toList()
        }

        private fun isWordToken(token: String): Boolean {
            return token.isNotEmpty() && token[0].isLetterOrDigit()
        }

        private fun containsCjk(text: String): Boolean {
            return text.any { ch ->
                val code = ch.code
                (code in 0x4E00..0x9FFF) ||
                    (code in 0x3400..0x4DBF) ||
                    (code in 0x3040..0x30FF) ||
                    (code in 0xAC00..0xD7AF)
            }
        }

        private fun capitalizeFirst(s: String): String {
            if (s.isEmpty()) return s
            val first = s[0]
            return if (first.isLowerCase()) first.titlecase(Locale.getDefault()) + s.substring(1) else s
        }

        private fun cleanupPunctuationSpacing(text: String): String {
            return text
                .replace(Regex("""\s+([.,!?;:])"""), "$1")
                .replace(multiSpaceRegex, " ")
                .trim()
        }

        companion object {
            private const val MAX_NGRAM_WORDS = 8
        }
    }
}
