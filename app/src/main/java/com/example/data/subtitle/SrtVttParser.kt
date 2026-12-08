package com.example.data.subtitle

import com.example.domain.model.SrtExportMode
import com.example.domain.model.SubtitleCue
import org.json.JSONObject
import java.util.Locale
import kotlin.math.max

object SrtVttParser {

    private val srtTimeRegex = Regex(
        """(\d{1,2}:)?(\d{1,2}):(\d{2})[.,](\d{1,3})\s*-->\s*(\d{1,2}:)?(\d{1,2}):(\d{2})[.,](\d{1,3})"""
    )
    private val inlineTagRegex = Regex("""<[^>]+>""")
    private val vttCueSettingRegex = Regex("""\s+(align|position|line|size|vertical):[^\s]+""")
    private val plainTimestampLineRegex = Regex("""^\[?(\d{1,2}:)?(\d{1,2}):(\d{2})(?:[.,]\d{1,3})?]?\s*[-–:]?\s*(.+)$""")
    private val standaloneTimestampLineRegex = Regex("""^\[?(\d{1,2}:)?(\d{1,2}):(\d{2})(?:[.,]\d{1,3})?]?$""")

    fun parseSubtitleContent(rawContent: String): List<SubtitleCue> {
        val cleaned = rawContent
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .trim()
        if (cleaned.isEmpty()) return emptyList()

        return when {
            cleaned.startsWith("{") && cleaned.contains("\"events\"") -> parseYouTubeJson3(cleaned)
            cleaned.startsWith("<") && (
                cleaned.contains("<text", ignoreCase = true) ||
                    cleaned.contains("<p ", ignoreCase = true) ||
                    cleaned.contains("<p\t", ignoreCase = true) ||
                    cleaned.contains("<timedtext", ignoreCase = true) ||
                    cleaned.contains("<transcript", ignoreCase = true) ||
                    cleaned.contains("<tt ", ignoreCase = true)
                ) -> parseYouTubeXml(cleaned)
            cleaned.contains("-->") -> parseSrtOrVtt(cleaned)
            else -> parseTranscriptText(cleaned)
        }
    }

    fun parseYouTubeJson3(jsonString: String): List<SubtitleCue> {
        val root = JSONObject(jsonString)
        val events = root.optJSONArray("events") ?: return emptyList()
        val rawCues = mutableListOf<SubtitleCue>()

        for (i in 0 until events.length()) {
            val event = events.optJSONObject(i) ?: continue
            val startMs = event.optLong("tStartMs", -1L)
            if (startMs < 0L) continue
            val durationMs = event.optLong("dDurationMs", 0L)
            val segs = event.optJSONArray("segs") ?: continue
            val textBuilder = StringBuilder()
            for (s in 0 until segs.length()) {
                val seg = segs.optJSONObject(s) ?: continue
                textBuilder.append(seg.optString("utf8", ""))
            }
            val cleanText = cleanCueText(textBuilder.toString())
            if (cleanText.isBlank()) continue
            val endMs = if (durationMs > 0L) startMs + durationMs else startMs + 2500L
            rawCues.add(
                SubtitleCue(
                    index = rawCues.size + 1,
                    startMs = startMs,
                    endMs = endMs,
                    originalText = cleanText,
                )
            )
        }

        return normalizeAndDeduplicate(rawCues)
    }

    fun parseYouTubeXml(xml: String): List<SubtitleCue> {
        val rawCues = mutableListOf<SubtitleCue>()

        // Định dạng timedtext: <text start="1.23" dur="3.45">...</text>
        val textTagRegex = Regex(
            """<text\b([^>]*)>([\s\S]*?)</text>""",
            setOf(RegexOption.IGNORE_CASE)
        )
        val attrStartRegex = Regex("""start="([\d.]+)"""")
        val attrDurRegex = Regex("""dur="([\d.]+)"""")

        val textMatches = textTagRegex.findAll(xml).toList()
        if (textMatches.isNotEmpty()) {
            for (match in textMatches) {
                val attrs = match.groupValues[1]
                val body = cleanCueText(match.groupValues[2])
                if (body.isBlank()) continue
                val startSec = attrStartRegex.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
                val durSec = attrDurRegex.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: 2.5
                val startMs = (startSec * 1000.0).toLong()
                val endMs = startMs + max(500L, (durSec * 1000.0).toLong())
                rawCues.add(
                    SubtitleCue(
                        index = rawCues.size + 1,
                        startMs = startMs,
                        endMs = endMs,
                        originalText = body,
                    )
                )
            }
            return normalizeAndDeduplicate(rawCues)
        }

        // Định dạng srv3 (<p t="1200" d="3400">) hoặc TTML (<p begin="00:00:01.200" end="00:00:03.400"> / dur="2.2s")
        val pTagRegex = Regex("""<p\b([^>]*)>([\s\S]*?)</p>""", setOf(RegexOption.IGNORE_CASE))
        val attrTRegex = Regex("""\bt="(\d+)"""")
        val attrDRegex = Regex("""\bd="(\d+)"""")
        val attrBeginRegex = Regex("""\bbegin="([^"]+)"""")
        val attrEndRegex = Regex("""\bend="([^"]+)"""")
        val attrTtmlDurRegex = Regex("""\bdur="([^"]+)"""")
        for (match in pTagRegex.findAll(xml)) {
            val attrs = match.groupValues[1]
            val body = cleanCueText(match.groupValues[2])
            if (body.isBlank()) continue
            val tMs = attrTRegex.find(attrs)?.groupValues?.get(1)?.toLongOrNull()
            if (tMs != null) {
                val durMs = attrDRegex.find(attrs)?.groupValues?.get(1)?.toLongOrNull() ?: 2500L
                rawCues.add(
                    SubtitleCue(
                        index = rawCues.size + 1,
                        startMs = tMs,
                        endMs = tMs + max(500L, durMs),
                        originalText = body,
                    )
                )
            } else {
                val beginStr = attrBeginRegex.find(attrs)?.groupValues?.get(1) ?: continue
                val startMs = parseTtmlTimeMs(beginStr) ?: continue
                val endStr = attrEndRegex.find(attrs)?.groupValues?.get(1)
                val durStr = attrTtmlDurRegex.find(attrs)?.groupValues?.get(1)
                val endMs = when {
                    endStr != null -> parseTtmlTimeMs(endStr) ?: (startMs + 2500L)
                    durStr != null -> startMs + (parseTtmlTimeMs(durStr) ?: 2500L)
                    else -> startMs + 2500L
                }
                rawCues.add(
                    SubtitleCue(
                        index = rawCues.size + 1,
                        startMs = startMs,
                        endMs = max(startMs + 500L, endMs),
                        originalText = body,
                    )
                )
            }
        }

        return normalizeAndDeduplicate(rawCues)
    }

    private fun parseTtmlTimeMs(raw: String): Long? {
        val trimmed = raw.trim().lowercase(Locale.US)
        if (trimmed.isEmpty()) return null
        if (trimmed.endsWith("ms")) {
            return trimmed.removeSuffix("ms").toDoubleOrNull()?.toLong()
        }
        if (trimmed.endsWith("s") && !trimmed.contains(":")) {
            return trimmed.removeSuffix("s").toDoubleOrNull()?.let { (it * 1000.0).toLong() }
        }
        val colonMatch = Regex("""^(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?:[.,](\d{1,3}))?$""").matchEntire(trimmed)
        if (colonMatch != null) {
            return parseTimestampGroups(
                colonMatch.groupValues[1],
                colonMatch.groupValues[2],
                colonMatch.groupValues[3],
                colonMatch.groupValues[4].ifEmpty { "0" },
            )
        }
        return trimmed.toDoubleOrNull()?.let { (it * 1000.0).toLong() }
    }

    fun parseSrtOrVtt(content: String): List<SubtitleCue> {
        val lines = content.split("\n")
        val rawCues = mutableListOf<SubtitleCue>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.startsWith("WEBVTT") || line.startsWith("NOTE") || line.startsWith("STYLE") || line.startsWith("Kind:") || line.startsWith("Language:")) {
                i++
                continue
            }
            val cleanedTimeLine = line.replace(vttCueSettingRegex, "")
            val timeMatch = srtTimeRegex.find(cleanedTimeLine)
            if (timeMatch != null) {
                val startMs = parseTimestampGroups(
                    timeMatch.groupValues[1],
                    timeMatch.groupValues[2],
                    timeMatch.groupValues[3],
                    timeMatch.groupValues[4],
                )
                val endMs = parseTimestampGroups(
                    timeMatch.groupValues[5],
                    timeMatch.groupValues[6],
                    timeMatch.groupValues[7],
                    timeMatch.groupValues[8],
                )
                i++
                val textLines = mutableListOf<String>()
                while (i < lines.size && lines[i].isNotBlank()) {
                    textLines.add(lines[i].trim())
                    i++
                }
                val body = cleanCueText(textLines.joinToString("\n"))
                if (body.isNotBlank()) {
                    rawCues.add(
                        SubtitleCue(
                            index = rawCues.size + 1,
                            startMs = startMs,
                            endMs = max(startMs + 300L, endMs),
                            originalText = body,
                        )
                    )
                }
            } else {
                i++
            }
        }
        return normalizeAndDeduplicate(rawCues)
    }

    fun parseTranscriptText(content: String): List<SubtitleCue> {
        val lines = content.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()

        // Kiểm tra định dạng bản chép lời YouTube dán tay (mốc thời gian ở 1 dòng riêng, nội dung ở dòng kế tiếp):
        // VD: "0:00\nXin chào các bạn\n0:04\nHôm nay..."
        val twoLinePairs = mutableListOf<Pair<Long, String>>()
        var lineIdx = 0
        while (lineIdx < lines.size) {
            val tsMatch = standaloneTimestampLineRegex.matchEntire(lines[lineIdx])
            if (tsMatch != null) {
                val h = tsMatch.groupValues[1].removeSuffix(":").toLongOrNull() ?: 0L
                val m = tsMatch.groupValues[2].toLongOrNull() ?: 0L
                val s = tsMatch.groupValues[3].toLongOrNull() ?: 0L
                val startMs = (h * 3600L + m * 60L + s) * 1000L
                lineIdx++
                val textParts = mutableListOf<String>()
                while (lineIdx < lines.size && standaloneTimestampLineRegex.matchEntire(lines[lineIdx]) == null) {
                    textParts.add(lines[lineIdx])
                    lineIdx++
                }
                val combined = cleanCueText(textParts.joinToString(" "))
                if (combined.isNotBlank()) {
                    twoLinePairs.add(startMs to combined)
                }
            } else {
                lineIdx++
            }
        }
        if (twoLinePairs.size >= 2) {
            return buildCuesFromTimestampedPairs(twoLinePairs)
        }

        // Kiểm tra xem người dùng có dán bản chép lời kèm mốc trên cùng 1 dòng ([00:12] / 00:12 Nội dung)
        val timestampedPairs = mutableListOf<Pair<Long, String>>()
        for (line in lines) {
            val match = plainTimestampLineRegex.find(line)
            if (match != null) {
                val h = match.groupValues[1].removeSuffix(":").toLongOrNull() ?: 0L
                val m = match.groupValues[2].toLongOrNull() ?: 0L
                val s = match.groupValues[3].toLongOrNull() ?: 0L
                val text = cleanCueText(match.groupValues[4])
                if (text.isNotBlank()) {
                    timestampedPairs.add(((h * 3600L + m * 60L + s) * 1000L) to text)
                }
            }
        }

        if (timestampedPairs.size >= max(1, lines.size / 2)) {
            return buildCuesFromTimestampedPairs(timestampedPairs)
        }

        // Văn bản thuần: tách theo dòng (hoặc câu nếu là 1 đoạn dài), tạo mốc thời gian tuần tự ước lượng
        val chunks = if (lines.size == 1 && lines[0].length > 140) {
            lines[0]
                .split(Regex("""(?<=[.!?。！？])\s+"""))
                .map { cleanCueText(it) }
                .filter { it.isNotBlank() }
        } else {
            lines.map { cleanCueText(it) }.filter { it.isNotBlank() }
        }

        var cursorMs = 0L
        return chunks.mapIndexed { idx, chunk ->
            val dur = estimateDurationMs(chunk)
            val cue = SubtitleCue(
                index = idx + 1,
                startMs = cursorMs,
                endMs = cursorMs + dur,
                originalText = chunk,
            )
            cursorMs += dur + 150L
            cue
        }
    }

    private fun buildCuesFromTimestampedPairs(pairs: List<Pair<Long, String>>): List<SubtitleCue> {
        return pairs.mapIndexed { idx, (startMs, text) ->
            val nextStart = pairs.getOrNull(idx + 1)?.first
            val estimatedEnd = startMs + estimateDurationMs(text)
            val endMs = if (nextStart != null && nextStart > startMs + 400L) {
                minOf(nextStart, startMs + 10_000L)
            } else {
                estimatedEnd
            }
            SubtitleCue(
                index = idx + 1,
                startMs = startMs,
                endMs = max(startMs + 600L, endMs),
                originalText = text,
            )
        }
    }

    fun formatToSrt(cues: List<SubtitleCue>, mode: SrtExportMode): String {
        val sb = StringBuilder()
        cues.forEachIndexed { idx, cue ->
            sb.append(idx + 1).append('\n')
            sb.append(formatTimestampSrt(cue.startMs))
                .append(" --> ")
                .append(formatTimestampSrt(cue.endMs))
                .append('\n')
            val translated = cue.translatedText.ifBlank { cue.originalText }
            when (mode) {
                SrtExportMode.VIETNAMESE_ONLY -> sb.append(translated)
                SrtExportMode.BILINGUAL -> {
                    sb.append(translated)
                    if (cue.originalText.isNotBlank() && cue.originalText != translated) {
                        sb.append('\n').append(cue.originalText)
                    }
                }
            }
            sb.append("\n\n")
        }
        return sb.toString().trimEnd() + "\n"
    }

    fun formatTimestampSrt(ms: Long): String {
        val safeMs = max(0L, ms)
        val hours = safeMs / 3_600_000L
        val minutes = (safeMs % 3_600_000L) / 60_000L
        val seconds = (safeMs % 60_000L) / 1_000L
        val millis = safeMs % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }

    fun formatTimestampShort(ms: Long): String {
        val safeMs = max(0L, ms)
        val totalSec = safeMs / 1_000L
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    private fun parseTimestampGroups(hGroup: String, mGroup: String, sGroup: String, msGroup: String): Long {
        val h = hGroup.removeSuffix(":").toLongOrNull() ?: 0L
        val m = mGroup.toLongOrNull() ?: 0L
        val s = sGroup.toLongOrNull() ?: 0L
        val msPadded = msGroup.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return h * 3_600_000L + m * 60_000L + s * 1_000L + msPadded
    }

    private fun cleanCueText(raw: String): String {
        val noTags = raw.replace(inlineTagRegex, "")
        val decoded = decodeHtmlEntities(noTags)
        return decoded
            .split("\n")
            .map { it.trim().replace(Regex("""\s+"""), " ") }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" ")
            .trim()
    }

    private fun decodeHtmlEntities(text: String): String {
        return text
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
            .replace(Regex("""&#(\d+);""")) { m ->
                m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
            }
    }

    /**
     * Khử trùng lặp cuộn dòng (roll-up) hay gặp ở phụ đề tự động WebVTT/YouTube
     * và đảm bảo mốc thời gian tăng hợp lệ.
     */
    private fun normalizeAndDeduplicate(rawCues: List<SubtitleCue>): List<SubtitleCue> {
        if (rawCues.isEmpty()) return emptyList()
        val sorted = rawCues.sortedBy { it.startMs }
        val result = mutableListOf<SubtitleCue>()

        for (cue in sorted) {
            val prev = result.lastOrNull()
            if (prev != null) {
                // Trùng hoàn toàn nội dung liền kề -> kéo dài mốc kết thúc
                if (prev.originalText.equals(cue.originalText, ignoreCase = true) &&
                    cue.startMs <= prev.endMs + 400L
                ) {
                    result[result.lastIndex] = prev.copy(endMs = max(prev.endMs, cue.endMs))
                    continue
                }
                // Phụ đề tự động dạng cuộn dòng: câu sau bắt đầu bằng nguyên văn câu trước
                if (cue.originalText.startsWith(prev.originalText) &&
                    cue.originalText.length > prev.originalText.length &&
                    cue.startMs - prev.startMs <= 2500L
                ) {
                    val delta = cue.originalText.removePrefix(prev.originalText).trim()
                    if (delta.isNotEmpty()) {
                        result[result.lastIndex] = prev.copy(endMs = max(prev.startMs + 300L, minOf(prev.endMs, cue.startMs)))
                        result.add(cue.copy(originalText = delta))
                        continue
                    }
                }
                // Nếu câu trước quá ngắn (chỉ lặp 1 phần nhỏ) và nằm gọn trong mốc câu sau
                if (prev.endMs - prev.startMs <= 120L && cue.originalText.contains(prev.originalText)) {
                    result[result.lastIndex] = cue
                    continue
                }
            }
            result.add(cue)
        }

        // Căn lại mốc kết thúc không vượt quá mốc bắt đầu câu kế tiếp quá sâu và đánh số thứ tự sạch
        return result.mapIndexed { idx, cue ->
            val next = result.getOrNull(idx + 1)
            val safeEnd = when {
                cue.endMs <= cue.startMs -> cue.startMs + 1500L
                next != null && next.startMs > cue.startMs + 250L && cue.endMs > next.startMs + 200L -> next.startMs
                else -> cue.endMs
            }
            cue.copy(index = idx + 1, endMs = max(cue.startMs + 250L, safeEnd))
        }
    }

    private fun estimateDurationMs(text: String): Long {
        val words = text.split(Regex("""\s+""")).count { it.isNotBlank() }
        return (1200L + words * 360L).coerceIn(1800L, 6500L)
    }
}
