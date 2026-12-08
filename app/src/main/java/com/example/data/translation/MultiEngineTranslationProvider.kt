package com.example.data.translation

import com.example.data.storage.ExternalDictionaryRepository
import com.example.domain.model.SubtitleCue
import com.example.domain.model.TranslationApiEngine
import com.example.domain.model.TranslationMode
import com.example.domain.model.VietDubException
import com.example.domain.provider.TranslationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class TranslationRuntimeConfig(
    val mode: TranslationMode = TranslationMode.MULTI_API_FAST,
    val enabledEngineIds: Set<String> = TranslationApiEngine.defaultEnabledIds,
    val useDictionaryBeforeApi: Boolean = true,
    val customLibreUrl: String = "",
)

/**
 * Bộ điều phối dịch siêu tốc:
 * - Chế độ Từ điển ngoài (0 API · Offline): dịch tức thì hoàn toàn trên máy không gọi mạng.
 * - Chế độ Đa API song song: ưu tiên khớp từ điển ngoài trước (0 ms), khử trùng lặp câu giống nhau,
 *   rồi chia lô chạy song song qua nhiều API miễn phí (Microsoft Edge, Google Clients5, Google GTX,
 *   Lingva, MyMemory, LibreTranslate tùy chọn) kèm tự động né API đang quá tải/429.
 */
class MultiEngineTranslationProvider(
    httpClient: OkHttpClient,
    private val dictionaryRepository: ExternalDictionaryRepository,
    private val configProvider: () -> TranslationRuntimeConfig,
) : TranslationProvider {

    override val id: String = "multi_engine_free_and_dictionary"
    override val displayName: String = "Đa API miễn phí + Từ điển ngoài"
    override val requiresApiKey: Boolean = false

    private val edgeClient = MicrosoftEdgeApiClient(httpClient)
    private val googleClients5Client = GoogleClients5ApiClient(httpClient)
    private val googleGtxClient = GoogleGtxApiClient(httpClient)
    private val lingvaClient = LingvaApiClient(httpClient)
    private val myMemoryClient = MyMemoryApiClient(httpClient)
    private val customLibreClient = CustomLibreTranslateApiClient(httpClient) { configProvider().customLibreUrl }

    private val allClients: List<BatchTranslationApiClient> = listOf(
        edgeClient,
        googleClients5Client,
        googleGtxClient,
        lingvaClient,
        myMemoryClient,
        customLibreClient,
    )

    private val cooldownUntilMs = ConcurrentHashMap<String, Long>()
    private val roundRobinCounter = AtomicInteger(0)

    fun cancelActive() {
        allClients.forEach { it.cancelActive() }
    }

    override suspend fun translateCues(
        cues: List<SubtitleCue>,
        sourceLang: String,
        targetLang: String,
        onProgress: (translatedCount: Int, totalCount: Int, statusMessage: String) -> Unit,
    ): List<SubtitleCue> = withContext(Dispatchers.IO) {
        if (cues.isEmpty()) return@withContext emptyList()

        val normalizedSrc = sourceLang.ifBlank { "auto" }
        val normalizedTarget = targetLang.ifBlank { "vi" }

        // Trùng ngôn ngữ nguồn & đích -> giữ nguyên tức thì
        if (!normalizedSrc.equals("auto", ignoreCase = true) &&
            normalizedSrc.substringBefore("-").equals(normalizedTarget.substringBefore("-"), ignoreCase = true)
        ) {
            onProgress(cues.size, cues.size, "Phụ đề đã trùng ngôn ngữ đích (${normalizedTarget.uppercase()}).")
            return@withContext cues.map { it.copy(translatedText = it.originalText) }
        }

        val config = configProvider()
        val dictionary = dictionaryRepository.getCompiledDictionary()

        // CHẾ ĐỘ 1: CHỈ DÙNG TỪ ĐIỂN NGOÀI (0 API · OFFLINE TỨC THÌ)
        if (config.mode == TranslationMode.DICTIONARY_ONLY_OFFLINE) {
            if (dictionary == null || dictionary.size == 0) {
                throw VietDubException.TranslationFailed(
                    "Bạn đang bật chế độ dịch không cần API bằng từ điển ngoài nhưng chưa nạp tệp từ điển nào. " +
                        "Hãy vào tab Cài đặt → Từ điển ngoài để chọn tệp (.txt / .tsv / .csv / .json) hoặc dán danh sách từ."
                )
            }
            onProgress(0, cues.size, "Đang dịch offline bằng từ điển ngoài (${dictionary.size} mục)...")
            return@withContext ExternalDictionaryTranslator.translateCuesOffline(
                cues = cues,
                dictionary = dictionary,
                onProgress = onProgress,
            )
        }

        // CHẾ ĐỘ 2 & 3: ĐA API SONG SONG HOẶC CHỈ GOOGLE DỊCH (KÈM ƯU TIÊN TỪ ĐIỂN NGOÀI)
        val sanitizedByIdx = cues.map { sanitizeSingleLine(it.originalText) }
        val translatedMap = ConcurrentHashMap<String, String>()
        var dictHitCueCount = 0

        if (config.useDictionaryBeforeApi && dictionary != null && dictionary.size > 0) {
            for (line in sanitizedByIdx) {
                if (line.isBlank()) continue
                val exact = dictionary.translateExact(line)
                if (exact != null) {
                    translatedMap[line] = exact
                    dictHitCueCount++
                }
            }
        }

        // Khử trùng lặp câu giống hệt nhau để không gọi API thừa
        val uniqueNeedApi = LinkedHashSet<String>()
        for (line in sanitizedByIdx) {
            if (line.isNotBlank() && !translatedMap.containsKey(line)) {
                uniqueNeedApi.add(line)
            }
        }

        if (uniqueNeedApi.isEmpty()) {
            onProgress(
                cues.size,
                cues.size,
                "Hoàn tất dịch tức thì ${cues.size} câu bằng từ điển ngoài (0 lần gọi API)."
            )
            return@withContext cues.mapIndexed { i, cue ->
                val translated = translatedMap[sanitizedByIdx[i]] ?: cue.originalText
                cue.copy(translatedText = translated.ifBlank { cue.originalText })
            }
        }

        val activeEngines = resolveActiveEngines(config, normalizedSrc, normalizedTarget)
        val engineCount = activeEngines.size
        val maxConcurrency = when {
            config.mode == TranslationMode.SINGLE_GOOGLE_FREE -> 3
            engineCount >= 3 -> 6
            engineCount == 2 -> 4
            else -> 3
        }

        val uniqueList = uniqueNeedApi.toList()
        val batches = createSmartBatches(uniqueList, activeEngines)
        val completedUnique = AtomicInteger(0)
        val totalUnique = uniqueList.size
        val semaphore = Semaphore(maxConcurrency)

        val dictSuffix = if (dictHitCueCount > 0) " · $dictHitCueCount câu khớp từ điển" else ""
        val engineLabel = if (engineCount > 1) "$engineCount API song song" else activeEngines.first().shortLabel
        onProgress(
            dictHitCueCount,
            cues.size,
            "Đang dịch bằng $engineLabel$dictSuffix..."
        )

        coroutineScope {
            batches.map { batch ->
                async {
                    semaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        val (usedLabel, results) = translateBatchWithFailover(
                            lines = batch,
                            engines = activeEngines,
                            sourceLang = normalizedSrc,
                            targetLang = normalizedTarget,
                        )
                        for (i in batch.indices) {
                            translatedMap[batch[i]] = results.getOrElse(i) { batch[i] }.ifBlank { batch[i] }
                        }
                        val doneUnique = completedUnique.addAndGet(batch.size)
                        val estDoneCues = (dictHitCueCount + ((cues.size - dictHitCueCount).toLong() * doneUnique / totalUnique).toInt())
                            .coerceIn(0, cues.size)
                        onProgress(
                            estDoneCues,
                            cues.size,
                            "Đang dịch $estDoneCues/${cues.size} câu ($engineLabel · $usedLabel)$dictSuffix..."
                        )
                    }
                }
            }.awaitAll()
        }

        cues.mapIndexed { i, cue ->
            val key = sanitizedByIdx[i]
            val translated = translatedMap[key]?.trim().orEmpty()
            cue.copy(translatedText = translated.ifBlank { cue.originalText })
        }
    }

    private fun resolveActiveEngines(
        config: TranslationRuntimeConfig,
        sourceLang: String,
        targetLang: String,
    ): List<BatchTranslationApiClient> {
        if (config.mode == TranslationMode.SINGLE_GOOGLE_FREE) {
            return listOf(googleGtxClient)
        }

        val enabled = config.enabledEngineIds
        val selected = mutableListOf<BatchTranslationApiClient>()

        if (customLibreClient.isConfigured()) {
            selected.add(customLibreClient)
        }
        if (TranslationApiEngine.MICROSOFT_EDGE.id in enabled &&
            edgeClient.supportsLanguagePair(sourceLang, targetLang)
        ) {
            selected.add(edgeClient)
        }
        if (TranslationApiEngine.GOOGLE_CLIENTS5.id in enabled &&
            googleClients5Client.supportsLanguagePair(sourceLang, targetLang)
        ) {
            selected.add(googleClients5Client)
        }
        if (TranslationApiEngine.GOOGLE_GTX.id in enabled &&
            googleGtxClient.supportsLanguagePair(sourceLang, targetLang)
        ) {
            selected.add(googleGtxClient)
        }
        if (TranslationApiEngine.LINGVA.id in enabled &&
            lingvaClient.supportsLanguagePair(sourceLang, targetLang)
        ) {
            selected.add(lingvaClient)
        }
        if (TranslationApiEngine.MYMEMORY.id in enabled &&
            myMemoryClient.supportsLanguagePair(sourceLang, targetLang)
        ) {
            selected.add(myMemoryClient)
        }

        if (selected.isEmpty()) {
            selected.add(googleGtxClient)
        }
        return selected
    }

    private suspend fun translateBatchWithFailover(
        lines: List<String>,
        engines: List<BatchTranslationApiClient>,
        sourceLang: String,
        targetLang: String,
    ): Pair<String, List<String>> {
        val now = System.currentTimeMillis()
        val startOffset = Math.floorMod(roundRobinCounter.getAndIncrement(), engines.size)

        // Xếp thứ tự: ưu tiên engine không bị cooldown trước, vòng tròn chia đều tải
        val ordered = ArrayList<BatchTranslationApiClient>(engines.size)
        val cooledDown = ArrayList<BatchTranslationApiClient>()
        for (i in engines.indices) {
            val eng = engines[(startOffset + i) % engines.size]
            val until = cooldownUntilMs[eng.engineId] ?: 0L
            if (until <= now) {
                ordered.add(eng)
            } else {
                cooledDown.add(eng)
            }
        }
        ordered.addAll(cooledDown)

        var lastError: Throwable? = null
        var anyRateLimited = false

        for (engine in ordered) {
            currentCoroutineContext().ensureActive()
            // Nếu lô lớn hơn giới hạn riêng của engine (ví dụ MyMemory tối đa 420 ký tự), chia nhỏ cục bộ cho engine đó
            try {
                val res = translateRespectingEngineLimits(engine, lines, sourceLang, targetLang)
                return engine.shortLabel to res
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: ApiEngineFailure) {
                lastError = e
                if (e.isRateLimitOrBlocked) {
                    anyRateLimited = true
                    cooldownUntilMs[engine.engineId] = System.currentTimeMillis() + ENGINE_COOLDOWN_MS
                }
            } catch (e: Exception) {
                lastError = e
            }
        }

        if (anyRateLimited) {
            throw VietDubException.RateLimited(
                "Tất cả API dịch đang tạm giới hạn tần suất từ mạng hiện tại. Hãy đợi 1 phút hoặc chuyển sang chế độ Từ điển ngoài offline."
            )
        }
        throw VietDubException.TranslationFailed(
            lastError?.message ?: "Không kết nối được tới các API dịch. Hãy kiểm tra Wi-Fi/4G hoặc dùng Từ điển ngoài.",
            lastError,
        )
    }

    private suspend fun translateRespectingEngineLimits(
        engine: BatchTranslationApiClient,
        lines: List<String>,
        sourceLang: String,
        targetLang: String,
    ): List<String> {
        val totalChars = lines.sumOf { it.length + 1 }
        if (lines.size <= engine.maxBatchLines && totalChars <= engine.maxBatchChars) {
            return engine.translateBatch(lines, sourceLang, targetLang)
        }
        val out = ArrayList<String>(lines.size)
        var chunk = ArrayList<String>()
        var chunkChars = 0
        for (line in lines) {
            if (chunk.isNotEmpty() && (chunk.size >= engine.maxBatchLines || chunkChars + line.length + 1 > engine.maxBatchChars)) {
                out.addAll(engine.translateBatch(chunk, sourceLang, targetLang))
                chunk = ArrayList()
                chunkChars = 0
            }
            chunk.add(line)
            chunkChars += line.length + 1
        }
        if (chunk.isNotEmpty()) {
            out.addAll(engine.translateBatch(chunk, sourceLang, targetLang))
        }
        return out
    }

    private fun createSmartBatches(
        lines: List<String>,
        engines: List<BatchTranslationApiClient>,
    ): List<List<String>> {
        // Lô vừa phải (~16 câu / ~1500 ký tự) để nhiều API song song nhận việc đều và phản hồi nhanh ngay từ giây đầu tiên
        val targetMaxLines = if (engines.size >= 2) 16 else 22
        val targetMaxChars = if (engines.size >= 2) 1500 else 2000

        val batches = mutableListOf<List<String>>()
        var current = mutableListOf<String>()
        var currentChars = 0

        for (line in lines) {
            val len = line.length + 1
            if (current.isNotEmpty() && (current.size >= targetMaxLines || currentChars + len > targetMaxChars)) {
                batches.add(current)
                current = mutableListOf()
                currentChars = 0
            }
            current.add(line)
            currentChars += len
        }
        if (current.isNotEmpty()) {
            batches.add(current)
        }
        return batches
    }

    private fun sanitizeSingleLine(text: String): String {
        return text.replace(Regex("""[\r\n]+"""), " ").replace(Regex("""\s+"""), " ").trim()
    }

    companion object {
        private const val ENGINE_COOLDOWN_MS = 60_000L
    }
}
