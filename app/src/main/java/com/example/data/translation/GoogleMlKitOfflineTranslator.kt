package com.example.data.translation

import com.example.domain.model.SubtitleCue
import com.example.domain.model.VietDubException
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Bộ dịch Google Neural chạy 100% OFFLINE ngay trên điện thoại bằng thư viện chính thức Google ML Kit.
 * - Không cần API key, miễn phí hoàn toàn.
 * - Không bao giờ gặp lỗi HTTP 429 hay giới hạn số lượng câu của Google Dịch online.
 * - Chỉ cần tải gói ngôn ngữ (~30 MB) 1 lần duy nhất rồi dịch hàng nghìn câu trong vài giây.
 */
class GoogleMlKitOfflineTranslator {

    private val modelManager = RemoteModelManager.getInstance()

    suspend fun listDownloadedLanguageCodes(): Set<String> = withContext(Dispatchers.IO) {
        runCatching {
            val models = modelManager.getDownloadedModels(TranslateRemoteModel::class.java).awaitCancellable()
            models.map { it.language }.toSet()
        }.getOrDefault(emptySet())
    }

    suspend fun downloadLanguagePair(
        sourceLangCode: String,
        targetLangCode: String,
        onStatus: (String) -> Unit = {},
    ) = withContext(Dispatchers.IO) {
        val src = mapToMlKitLang(sourceLangCode)
            ?: throw VietDubException.TranslationFailed("Ngôn ngữ nguồn ($sourceLangCode) chưa hỗ trợ gói Google Offline.")
        val tgt = mapToMlKitLang(targetLangCode)
            ?: throw VietDubException.TranslationFailed("Ngôn ngữ đích ($targetLangCode) chưa hỗ trợ gói Google Offline.")
        if (src == tgt) return@withContext

        val options = TranslatorOptions.Builder()
            .setSourceLanguage(src)
            .setTargetLanguage(tgt)
            .build()
        val translator = Translation.getClient(options)
        try {
            onStatus("Đang tải gói Google Dịch Offline (${src.uppercase()} → ${tgt.uppercase()}, ~30 MB)...")
            val conditions = DownloadConditions.Builder().build()
            translator.downloadModelIfNeeded(conditions).awaitCancellable()
            onStatus("Đã sẵn sàng gói Google Dịch Offline (${src.uppercase()} → ${tgt.uppercase()}).")
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            throw VietDubException.TranslationFailed(
                "Không tải được gói Google Dịch Offline. Kiểm tra mạng và dung lượng trống rồi thử lại (${e.message ?: ""}).",
                e,
            )
        } finally {
            runCatching { translator.close() }
        }
    }

    suspend fun deleteLanguageModel(mlKitLangCode: String) = withContext(Dispatchers.IO) {
        val model = TranslateRemoteModel.Builder(mlKitLangCode).build()
        runCatching { modelManager.deleteDownloadedModel(model).awaitCancellable() }
    }

    suspend fun translateLinesOffline(
        uniqueLines: List<String>,
        sourceLangHint: String,
        targetLangCode: String,
        onProgress: (doneUnique: Int, totalUnique: Int, statusMessage: String) -> Unit,
    ): Map<String, String> = withContext(Dispatchers.IO) {
        if (uniqueLines.isEmpty()) return@withContext emptyMap()

        val tgt = mapToMlKitLang(targetLangCode) ?: TranslateLanguage.VIETNAMESE
        val resolvedSrc = resolveSourceLanguage(sourceLangHint, uniqueLines)

        if (resolvedSrc == tgt) {
            onProgress(uniqueLines.size, uniqueLines.size, "Phụ đề đã trùng ngôn ngữ đích (${tgt.uppercase()}).")
            return@withContext uniqueLines.associateWith { it }
        }

        val options = TranslatorOptions.Builder()
            .setSourceLanguage(resolvedSrc)
            .setTargetLanguage(tgt)
            .build()
        val translator = Translation.getClient(options)

        try {
            val downloaded = listDownloadedLanguageCodes()
            val needsDownload = resolvedSrc !in downloaded || tgt !in downloaded
            if (needsDownload) {
                onProgress(
                    0,
                    uniqueLines.size,
                    "Đang tải gói Google Offline (${resolvedSrc.uppercase()} → ${tgt.uppercase()}, ~30 MB, chỉ tải 1 lần)..."
                )
            } else {
                onProgress(0, uniqueLines.size, "Đang khởi động Google Dịch Offline (${resolvedSrc.uppercase()} → ${tgt.uppercase()})...")
            }

            val conditions = DownloadConditions.Builder().build()
            translator.downloadModelIfNeeded(conditions).awaitCancellable()

            val resultMap = HashMap<String, String>(uniqueLines.size * 4 / 3 + 16)
            val total = uniqueLines.size

            for ((idx, line) in uniqueLines.withIndex()) {
                currentCoroutineContext().ensureActive()
                val translated = if (line.isBlank()) {
                    ""
                } else {
                    runCatching { translator.translate(line).awaitCancellable().trim() }
                        .getOrDefault(line)
                        .ifBlank { line }
                }
                resultMap[line] = translated
                if ((idx + 1) % 8 == 0 || idx == total - 1) {
                    onProgress(
                        idx + 1,
                        total,
                        "Đang dịch Google Offline không giới hạn (${idx + 1}/$total)..."
                    )
                }
            }
            resultMap
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            throw VietDubException.TranslationFailed(
                "Google Dịch Offline gặp lỗi: ${e.message ?: "Không tải hoặc chạy được gói ngôn ngữ."}",
                e,
            )
        } finally {
            runCatching { translator.close() }
        }
    }

    suspend fun translateCuesOffline(
        cues: List<SubtitleCue>,
        sourceLangHint: String,
        targetLangCode: String,
        onProgress: (done: Int, total: Int, statusMessage: String) -> Unit,
    ): List<SubtitleCue> {
        val sanitized = cues.map { it.originalText.replace(Regex("""[\r\n]+"""), " ").trim() }
        val uniqueLines = sanitized.filter { it.isNotBlank() }.distinct()
        val map = translateLinesOffline(
            uniqueLines = uniqueLines,
            sourceLangHint = sourceLangHint,
            targetLangCode = targetLangCode,
            onProgress = { doneUnique, totalUnique, msg ->
                val estCues = if (totalUnique > 0) (cues.size.toLong() * doneUnique / totalUnique).toInt() else cues.size
                onProgress(estCues.coerceIn(0, cues.size), cues.size, msg)
            },
        )
        return cues.mapIndexed { i, cue ->
            val translated = map[sanitized[i]]?.trim().orEmpty()
            cue.copy(translatedText = translated.ifBlank { cue.originalText })
        }
    }

    private suspend fun resolveSourceLanguage(hint: String, sampleLines: List<String>): String {
        val explicit = mapToMlKitLang(hint)
        if (explicit != null) return explicit

        // Tự nhận diện ngôn ngữ offline bằng ML Kit Language ID từ 8 câu đầu
        val sampleText = sampleLines.asSequence()
            .filter { it.length >= 6 }
            .take(8)
            .joinToString(". ")
            .take(600)

        if (sampleText.isNotBlank()) {
            val identifier = LanguageIdentification.getClient()
            try {
                val detected = runCatching { identifier.identifyLanguage(sampleText).awaitCancellable() }.getOrNull()
                val mapped = detected?.takeIf { it != "und" }?.let { mapToMlKitLang(it) }
                if (mapped != null) return mapped
            } finally {
                runCatching { identifier.close() }
            }
        }

        // Dự phòng theo hệ chữ viết nếu chuỗi quá ngắn
        val joined = sampleLines.take(5).joinToString(" ")
        return when {
            joined.any { it.code in 0xAC00..0xD7AF } -> TranslateLanguage.KOREAN
            joined.any { it.code in 0x3040..0x30FF } -> TranslateLanguage.JAPANESE
            joined.any { it.code in 0x4E00..0x9FFF } -> TranslateLanguage.CHINESE
            joined.any { it.code in 0x0E00..0x0E7F } -> TranslateLanguage.THAI
            joined.any { it.code in 0x0400..0x04FF } -> TranslateLanguage.RUSSIAN
            else -> TranslateLanguage.ENGLISH
        }
    }

    companion object {
        fun mapToMlKitLang(code: String?): String? {
            if (code.isNullOrBlank() || code.equals("auto", ignoreCase = true)) return null
            val lower = code.trim().lowercase()
            return when {
                lower == "vi" || lower.startsWith("vi-") -> TranslateLanguage.VIETNAMESE
                lower == "en" || lower.startsWith("en-") -> TranslateLanguage.ENGLISH
                lower == "zh" || lower.startsWith("zh-") -> TranslateLanguage.CHINESE
                lower == "ja" || lower.startsWith("ja-") -> TranslateLanguage.JAPANESE
                lower == "ko" || lower.startsWith("ko-") -> TranslateLanguage.KOREAN
                lower == "fr" || lower.startsWith("fr-") -> TranslateLanguage.FRENCH
                lower == "es" || lower.startsWith("es-") -> TranslateLanguage.SPANISH
                lower == "de" || lower.startsWith("de-") -> TranslateLanguage.GERMAN
                lower == "ru" || lower.startsWith("ru-") -> TranslateLanguage.RUSSIAN
                lower == "th" || lower.startsWith("th-") -> TranslateLanguage.THAI
                lower == "id" || lower.startsWith("id-") -> TranslateLanguage.INDONESIAN
                else -> TranslateLanguage.fromLanguageTag(lower.substringBefore("-"))
            }
        }

        private suspend fun <T> Task<T>.awaitCancellable(): T = suspendCancellableCoroutine { cont ->
            addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result)
            }
            addOnFailureListener { err ->
                if (cont.isActive) cont.resumeWithException(err)
            }
            addOnCanceledListener {
                if (cont.isActive) cont.cancel()
            }
        }
    }
}
