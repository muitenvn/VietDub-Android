package com.example.data.storage

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.translation.ExternalDictionaryTranslator
import com.example.domain.model.ExternalDictionaryStats
import com.example.domain.model.OnlineDictionaryPack
import com.example.domain.model.VietDubException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * Lưu trữ cục bộ từ điển của ứng dụng trong thư mục nội bộ (không cần quyền bộ nhớ).
 * - Lần đầu mở app tự nạp sẵn từ điển tích hợp (`vietdub_builtin_dict.tsv`).
 * - Hỗ trợ tải 1 chạm các gói từ điển mở trên mạng (Anh–Việt 109K FVDP, Trung–Việt VietPhrase).
 * - Hỗ trợ nạp tệp ngoài qua Android SAF hoặc dán trực tiếp từ clipboard.
 */
class ExternalDictionaryRepository(
    private val appContext: Context,
    private val httpClient: OkHttpClient,
) {

    private val dictFile = File(appContext.filesDir, "external_dictionary.tsv")
    private val metaFile = File(appContext.filesDir, "external_dictionary.meta")
    private val clearedFlagFile = File(appContext.filesDir, "external_dictionary.cleared")

    private val _stats = MutableStateFlow(ExternalDictionaryStats())
    val stats: StateFlow<ExternalDictionaryStats> = _stats.asStateFlow()

    @Volatile
    private var cachedEntries: LinkedHashMap<String, String> = LinkedHashMap()

    @Volatile
    private var cachedCompiled: ExternalDictionaryTranslator.CompiledDictionary? = null

    suspend fun loadSavedDictionary(): ExternalDictionaryStats = withContext(Dispatchers.IO) {
        if (!dictFile.exists() || dictFile.length() == 0L) {
            if (!clearedFlagFile.exists()) {
                val seeded = runCatching { seedBuiltinDictionaryInternal() }.getOrNull()
                if (seeded != null && seeded.isLoaded) {
                    return@withContext seeded
                }
            }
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
            sourceName = sourceName ?: "Từ điển của app",
            isLoaded = parsed.isNotEmpty(),
        )
        _stats.value = newStats
        newStats
    }

    fun getCompiledDictionary(): ExternalDictionaryTranslator.CompiledDictionary? = cachedCompiled

    suspend fun restoreBuiltinDictionary(): ExternalDictionaryStats = withContext(Dispatchers.IO) {
        runCatching { clearedFlagFile.delete() }
        seedBuiltinDictionaryInternal()
    }

    private fun seedBuiltinDictionaryInternal(): ExternalDictionaryStats {
        val rawText = appContext.assets.open(BUILTIN_ASSET_NAME).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val parsed = ExternalDictionaryTranslator.parseDictionaryContent(rawText)
        if (parsed.isEmpty()) {
            return ExternalDictionaryStats(entryCount = 0, sourceName = null, isLoaded = false)
        }
        val tsv = ExternalDictionaryTranslator.formatAsTsv(parsed)
        dictFile.writeText(tsv, Charsets.UTF_8)
        metaFile.writeText(BUILTIN_LABEL, Charsets.UTF_8)

        cachedEntries = parsed
        cachedCompiled = ExternalDictionaryTranslator.CompiledDictionary(parsed)
        val updated = ExternalDictionaryStats(
            entryCount = parsed.size,
            sourceName = BUILTIN_LABEL,
            isLoaded = true,
        )
        _stats.value = updated
        return updated
    }

    suspend fun downloadOnlinePack(
        pack: OnlineDictionaryPack,
        append: Boolean = true,
    ): ExternalDictionaryStats = withContext(Dispatchers.IO) {
        _stats.update {
            it.copy(
                isDownloading = true,
                downloadStatusMessage = "Đang tải ${pack.title}...",
            )
        }
        try {
            var downloadedText: String? = null
            var lastError: Throwable? = null

            for ((idx, url) in pack.urls.withIndex()) {
                try {
                    if (idx > 0) {
                        _stats.update {
                            it.copy(downloadStatusMessage = "Đang thử nguồn dự phòng cho ${pack.title}...")
                        }
                    }
                    downloadedText = downloadTextWithLimit(url, MAX_DICT_FILE_BYTES) { downloadedBytes ->
                        val mb = downloadedBytes / (1024f * 1024f)
                        _stats.update {
                            it.copy(
                                downloadStatusMessage = String.format(
                                    java.util.Locale.US,
                                    "Đang tải %s (%.1f MB)...",
                                    pack.title,
                                    mb,
                                )
                            )
                        }
                    }
                    if (!downloadedText.isNullOrBlank()) break
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    lastError = e
                }
            }

            val raw = downloadedText ?: throw VietDubException.NoNetwork(
                "Không tải được gói từ điển từ mạng (${lastError?.message ?: "kiểm tra kết nối internet"})."
            )

            _stats.update {
                it.copy(downloadStatusMessage = "Đang xử lý & lập chỉ mục ${pack.title}...")
            }

            importFromRawTextInternal(
                rawText = raw,
                sourceLabel = pack.title,
                append = append,
            )
        } catch (ce: CancellationException) {
            _stats.update { it.copy(isDownloading = false, downloadStatusMessage = null) }
            throw ce
        } catch (e: VietDubException) {
            _stats.update { it.copy(isDownloading = false, downloadStatusMessage = null) }
            throw e
        } catch (e: Exception) {
            _stats.update { it.copy(isDownloading = false, downloadStatusMessage = null) }
            throw VietDubException.FileImportError(
                "Lỗi tải gói từ điển: ${e.message ?: "Không đọc được dữ liệu từ mạng."}",
                e,
            )
        }
    }

    private fun downloadTextWithLimit(
        url: String,
        maxBytes: Int,
        onBytesRead: (Int) -> Unit,
    ): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "VietDub-Android/1.0")
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code}")
            }
            val body = response.body ?: throw IOException("Phản hồi rỗng")
            val buffer = ByteArray(16 * 1024)
            val output = ByteArrayOutputStream(64 * 1024)
            var total = 0
            var lastReported = 0
            body.byteStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) {
                        throw VietDubException.FileImportError(
                            "Gói từ điển vượt quá giới hạn ${maxBytes / (1024 * 1024)} MB."
                        )
                    }
                    output.write(buffer, 0, read)
                    if (total - lastReported >= 512 * 1024) {
                        lastReported = total
                        onBytesRead(total)
                    }
                }
            }
            return output.toString(Charsets.UTF_8.name())
        }
    }

    suspend fun importFromUri(uri: Uri, append: Boolean): ExternalDictionaryStats = withContext(Dispatchers.IO) {
        val displayName = queryDisplayName(uri) ?: "tu_dien_ngoai.txt"
        val rawText = try {
            appContext.contentResolver.openInputStream(uri)?.use { stream ->
                val bytes = stream.readBytes()
                if (bytes.size > MAX_DICT_FILE_BYTES) {
                    throw VietDubException.FileImportError(
                        "Tệp từ điển vượt quá 35 MB. Hãy chia nhỏ hoặc chọn tệp gọn hơn để không tràn RAM."
                    )
                }
                bytes.toString(Charsets.UTF_8)
            } ?: throw VietDubException.FileImportError("Không đọc được tệp từ điển đã chọn.")
        } catch (e: VietDubException) {
            throw e
        } catch (e: Exception) {
            throw VietDubException.FileImportError("Không mở được tệp từ điển: ${e.message ?: "Lỗi đọc tệp."}", e)
        }

        importFromRawTextInternal(rawText = rawText, sourceLabel = displayName, append = append)
    }

    suspend fun importFromRawText(
        rawText: String,
        sourceLabel: String,
        append: Boolean,
    ): ExternalDictionaryStats = withContext(Dispatchers.IO) {
        importFromRawTextInternal(rawText = rawText, sourceLabel = sourceLabel, append = append)
    }

    private fun importFromRawTextInternal(
        rawText: String,
        sourceLabel: String,
        append: Boolean,
    ): ExternalDictionaryStats {
        val newlyParsed = ExternalDictionaryTranslator.parseDictionaryContent(rawText)
        if (newlyParsed.isEmpty()) {
            throw VietDubException.FileImportError(
                "Không tìm thấy cặp từ hợp lệ nào. Hỗ trợ dạng: `hello=xin chào`, `hello<Tab>xin chào`, FVDP `@từ`, CSV hoặc JSON."
            )
        }

        runCatching { clearedFlagFile.delete() }

        val merged = LinkedHashMap<String, String>()
        if (append && cachedEntries.isNotEmpty()) {
            merged.putAll(cachedEntries)
        }
        merged.putAll(newlyParsed)

        val tsvText = ExternalDictionaryTranslator.formatAsTsv(merged)
        dictFile.writeText(tsvText, Charsets.UTF_8)

        val currentLabel = _stats.value.sourceName.orEmpty()
        val finalSourceName = when {
            !append || currentLabel.isBlank() -> sourceLabel
            currentLabel.contains(sourceLabel) -> currentLabel
            else -> "$currentLabel + $sourceLabel"
        }
        metaFile.writeText(finalSourceName, Charsets.UTF_8)

        cachedEntries = merged
        cachedCompiled = ExternalDictionaryTranslator.CompiledDictionary(merged)

        val updated = ExternalDictionaryStats(
            entryCount = merged.size,
            sourceName = finalSourceName,
            isLoaded = true,
            isDownloading = false,
            downloadStatusMessage = null,
        )
        _stats.value = updated
        return updated
    }

    suspend fun clearDictionary(): ExternalDictionaryStats = withContext(Dispatchers.IO) {
        runCatching { dictFile.delete() }
        runCatching { metaFile.delete() }
        runCatching { clearedFlagFile.writeText("1", Charsets.UTF_8) }
        cachedEntries = LinkedHashMap()
        cachedCompiled = null
        val empty = ExternalDictionaryStats(
            entryCount = 0,
            sourceName = null,
            isLoaded = false,
            isDownloading = false,
            downloadStatusMessage = null,
        )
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
        private const val BUILTIN_ASSET_NAME = "vietdub_builtin_dict.tsv"
        private const val BUILTIN_LABEL = "Từ điển tích hợp sẵn (VietDub)"
        private const val MAX_DICT_FILE_BYTES = 35 * 1024 * 1024 // 35 MB
    }
}
