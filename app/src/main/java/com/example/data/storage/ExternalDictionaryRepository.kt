package com.example.data.storage

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.translation.ExternalDictionaryTranslator
import com.example.domain.model.ExternalDictionaryStats
import com.example.domain.model.VietDubException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Lưu trữ cục bộ tệp từ điển ngoài trong thư mục nội bộ của ứng dụng (không cần quyền bộ nhớ).
 * Nạp qua Android SAF (OpenDocument) hoặc dán trực tiếp từ clipboard.
 */
class ExternalDictionaryRepository(
    private val appContext: Context,
) {

    private val dictFile = File(appContext.filesDir, "external_dictionary.tsv")
    private val metaFile = File(appContext.filesDir, "external_dictionary.meta")

    private val _stats = MutableStateFlow(ExternalDictionaryStats())
    val stats: StateFlow<ExternalDictionaryStats> = _stats.asStateFlow()

    @Volatile
    private var cachedEntries: LinkedHashMap<String, String> = LinkedHashMap()

    @Volatile
    private var cachedCompiled: ExternalDictionaryTranslator.CompiledDictionary? = null

    suspend fun loadSavedDictionary(): ExternalDictionaryStats = withContext(Dispatchers.IO) {
        if (!dictFile.exists() || dictFile.length() == 0L) {
            cachedEntries = LinkedHashMap()
            cachedCompiled = null
            val empty = ExternalDictionaryStats(entryCount = 0, sourceName = null, isLoaded = false)
            _stats.value = empty
            return@withContext empty
        }
        val raw = runCatching { dictFile.readText(Charsets.UTF_8) }.getOrDefault("")
        val parsed = ExternalDictionaryTranslator.parseDictionaryContent(raw)
        val sourceName = runCatching { metaFile.readText(Charsets.UTF_8).trim().ifBlank { null } }.getOrNull()
        cachedEntries = parsed
        cachedCompiled = if (parsed.isNotEmpty()) {
            ExternalDictionaryTranslator.CompiledDictionary(parsed)
        } else {
            null
        }
        val newStats = ExternalDictionaryStats(
            entryCount = parsed.size,
            sourceName = sourceName ?: "Từ điển đã lưu",
            isLoaded = parsed.isNotEmpty(),
        )
        _stats.value = newStats
        newStats
    }

    fun getCompiledDictionary(): ExternalDictionaryTranslator.CompiledDictionary? = cachedCompiled

    suspend fun importFromUri(uri: Uri, append: Boolean): ExternalDictionaryStats = withContext(Dispatchers.IO) {
        val displayName = queryDisplayName(uri) ?: "tu_dien_ngoai.txt"
        val rawText = try {
            appContext.contentResolver.openInputStream(uri)?.use { stream ->
                val bytes = stream.readBytes()
                if (bytes.size > MAX_DICT_FILE_BYTES) {
                    throw VietDubException.FileImportError(
                        "Tệp từ điển vượt quá 25 MB. Hãy chia nhỏ hoặc chọn tệp gọn hơn để không tràn RAM."
                    )
                }
                bytes.toString(Charsets.UTF_8)
            } ?: throw VietDubException.FileImportError("Không đọc được tệp từ điển đã chọn.")
        } catch (e: VietDubException) {
            throw e
        } catch (e: Exception) {
            throw VietDubException.FileImportError("Không mở được tệp từ điển: ${e.message ?: "Lỗi đọc tệp."}", e)
        }

        importFromRawText(rawText = rawText, sourceLabel = displayName, append = append)
    }

    suspend fun importFromRawText(
        rawText: String,
        sourceLabel: String,
        append: Boolean,
    ): ExternalDictionaryStats = withContext(Dispatchers.IO) {
        val newlyParsed = ExternalDictionaryTranslator.parseDictionaryContent(rawText)
        if (newlyParsed.isEmpty()) {
            throw VietDubException.FileImportError(
                "Không tìm thấy cặp từ hợp lệ nào. Hỗ trợ dạng: `hello=xin chào`, `hello<Tab>xin chào`, CSV hoặc JSON."
            )
        }

        val merged = LinkedHashMap<String, String>()
        if (append && cachedEntries.isNotEmpty()) {
            merged.putAll(cachedEntries)
        }
        merged.putAll(newlyParsed)

        val tsvText = ExternalDictionaryTranslator.formatAsTsv(merged)
        dictFile.writeText(tsvText, Charsets.UTF_8)

        val finalSourceName = if (append && !_stats.value.sourceName.isNullOrBlank()) {
            "${_stats.value.sourceName} + $sourceLabel"
        } else {
            sourceLabel
        }
        metaFile.writeText(finalSourceName, Charsets.UTF_8)

        cachedEntries = merged
        cachedCompiled = ExternalDictionaryTranslator.CompiledDictionary(merged)

        val updated = ExternalDictionaryStats(
            entryCount = merged.size,
            sourceName = finalSourceName,
            isLoaded = true,
        )
        _stats.value = updated
        updated
    }

    suspend fun clearDictionary(): ExternalDictionaryStats = withContext(Dispatchers.IO) {
        runCatching { dictFile.delete() }
        runCatching { metaFile.delete() }
        cachedEntries = LinkedHashMap()
        cachedCompiled = null
        val empty = ExternalDictionaryStats(entryCount = 0, sourceName = null, isLoaded = false)
        _stats.value = empty
        empty
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    companion object {
        private const val MAX_DICT_FILE_BYTES = 25 * 1024 * 1024 // 25 MB
    }
}
