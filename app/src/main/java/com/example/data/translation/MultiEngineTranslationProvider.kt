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
 * Bộ điều phối dịch tốc độ cao và chống giới hạn 429:
 * - Chế độ Google Offline (ML Kit): dịch bằng mô hình neural chính chủ Google ngay trên máy, 0 giới hạn 429.
 * - Chế độ Từ điển của app (0 API): dịch tức thì 100% offline bằng từ điển tích hợp / tải về.
 * - Chế độ Đa API song song & Google online: ưu tiên khớp từ điển trước (0 ms), khử trùng lặp,
 *   gom lô lớn xoay tên miền/cổng (Edge, Google Clients5, Google Mobile /m, Google GTX, Lingva, MyMemory),
 *   và tự chuyển sang Google Offline (ML Kit) nếu toàn bộ cổng online đồng loạt bị giới hạn 429.
 */
class MultiEngineTranslationProvider(
    httpClient: OkHttpClient,
    private val dictionaryRepository: ExternalDictionaryRepository,
    private val mlKitOfflineTranslator: GoogleMlKitOfflineTranslator,
    private val configProvider: () -> TranslationRuntimeConfig,
) : TranslationProvider {

    override val id: String = "multi_engine_free_and_dictionary"
    override val displayName: String = "Google Offline + Đa API miễn phí + Từ điển app"
    override val requiresApiKey: Boolean = false

    private val edgeClient = MicrosoftEdgeApiClient(httpClient)
    private val googleClients5Client = GoogleClients5ApiClient(httpClient)
    private val googleMobileHtmlClient = GoogleMobileHtmlApiClient(httpClient)
    private val googleGtxClient = GoogleGtxApiClient(httpClient)
    private val lingvaClient = LingvaApiClient(httpClient)
    private val myMemoryClient = MyMemoryApiClient(httpClient)
    private val customLibreClient = CustomLibreTranslateApiClient(httpClient) { configProvider().customLibreUrl }

    private val allClients: List<BatchTranslationApiClient> = listOf(
        edgeClient,
        googleClients5Client,
        googleMobileHtmlClient,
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

        if (!normalizedSrc.equals("auto", ignoreCase = true) &&
            normalizedSrc.substringBefore("-").equals(normalizedTarget.substringBefore("-"), ignoreCase = true)
        ) {
            onProgress(cues.size, cues.size, "Phụ đề đã trùng ngôn ngữ đích (${normalizedTarget.uppercase()}).")
            return@withContext cues.map { it.copy(translatedText = it.originalText) }
        }

        val config = configProvider()
        val dictionary = dictionaryRepository.getCompiledDictionary()

        // CHẾ ĐỘ 1: CHỈ DÙNG TỪ ĐIỂN CỦA APP (0 API · OFFLINE TỨC THÌ)
        if (config.mode == TranslationMode.DICTIONARY_ONLY_OFFLINE) {
            if (dictionary == null || dictionary.size == 0) {
                throw VietDubException.TranslationFailed(
                    "Chưa có dữ liệu từ điển. Hãy vào tab Cài đặt → Từ điển của app để tải gói Anh–Việt / Trung–Việt 1 chạm hoặc chọn tệp từ máy."
                )
            }
            onProgress(0, cues.size, "Đang dịch tức thì bằng từ điển của app (${dictionary.size} mục)...")
            return@withContext ExternalDictionaryTranslator.translateCuesOffline(
                cues = cues,
                dictionary = dictionary,
                onProgress = onProgress,
            )
        }

        // Tiền xử lý: khớp từ điển trước (0 ms) + khử trùng lặp câu giống nhau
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

        val uniqueNeedTranslate = LinkedHashSet<String>()
        for (line in sanitizedByIdx) {
            if (line.isNotBlank() && !translatedMap.containsKey(line)) {
                uniqueNeedTranslate.add(line)
            }
        }

        if (uniqueNeedTranslate.isEmpty()) {
            onProgress(
                cues.size,
                cues.size,
                "Hoàn tất dịch tức thì ${cues.size} câu bằng từ điển của app (0 lần gọi API)."
            )
            return@withContext cues.mapIndexed { i, cue ->
                val translated = translatedMap[sanitizedByIdx[i]] ?: cue.originalText
                cue.copy(translatedText = translated.ifBlank { cue.originalText })
            }
        }

        val uniqueList = uniqueNeedTranslate.toList()

        // CHẾ ĐỘ 2: GOOGLE DỊCH OFFLINE CHÍNH CHỦ (ML KIT · 0 GIỚI HẠN 429)
        if (config.mode == TranslationMode.GOOGLE_OFFLINE_MLKIT) {
            val offlineResults = mlKitOfflineTranslator.translateLinesOffline(
                uniqueLines = uniqueList,
                sourceLangHint = normalizedSrc,
                targetLangCode = normalizedTarget,
                onProgress = { doneUnique, totalUnique, msg ->
                    val estDone = (dictHitCueCount + ((cues.size - dictHitCueCount).toLong() * doneUnique / totalUnique.coerceAtLeast(1)).toInt())
                        .coerceIn(0, cues.size)
                    onProgress(estDone, cues.size, msg)
                },
            )
            translatedMap.putAll(offlineResults)
            return@withContext cues.mapIndexed { i, cue ->
                val translated = translatedMap[sanitizedByIdx[i]]?.trim().orEmpty()
                cue.copy(translatedText = translated.ifBlank { cue.originalText })
            }
        }

        // CHẾ ĐỘ 3 & 4: ĐA API SONG SONG / GOOGLE ONLINE XOAY CỔNG (+ TỰ CỨU BẰNG GOOGLE OFFLINE KHI BỊ 429 TOÀN BỘ)
        val activeEngines = resolveActiveEngines(config, normalizedSrc, normalizedTarget)
        val engineCount = activeEngines.size
        val maxConcurrency = when {
            config.mode == TranslationMode.SINGLE_GOOGLE_FREE -> 2
            engineCount >= 3 -> 5
            engineCount == 2 -> 4
            else -> 2
        }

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

        try {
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
        } catch (rateErr: VietDubException.RateLimited) {
            // Lưới an toàn chống 429: các câu chưa dịch được tự động chuyển sang Google Dịch Offline (ML Kit)
            val remainingLines = uniqueList.filter { !translatedMap.containsKey(it) }
            if (remainingLines.isNotEmpty()) {
                onProgress(
                    dictHitCueCount + (uniqueList.size - remainingLines.size),
                    cues.size,
                    "API online bị giới hạn 429 — tự chuyển ${remainingLines.size} câu còn lại sang Google Dịch Offline..."
                )
                val fallbackMap = runCatching {
                    mlKitOfflineTranslator.translateLinesOffline(
                        uniqueLines = remainingLines,
                        sourceLangHint = normalizedSrc,
                        targetLangCode = normalizedTarget,
                        onProgress = { doneFallback, totalFallback, msg ->
                            val alreadyDone = uniqueList.size - remainingLines.size + doneFallback
                            val est = (dictHitCueCount + ((cues.size - dictHitCueCount).toLong() * alreadyDone / totalUnique).toInt())
                                .coerceIn(0, cues.size)
                            onProgress(est, cues.size, msg)
                        },
                    )
                }.getOrElse { throw rateErr }
                translatedMap.putAll(fallbackMap)
            }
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
            // Xoay vòng cả 3 cổng chính chủ Google (Clients5, Mobile /m, GTX 3 tên miền) để tránh bị 429 một chỗ
            return listOf(googleClients5Client, googleGtxClient, googleMobileHtmlClient)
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
        if (TranslationApiEngine.GOOGLE_MOBILE_WEB.id in enabled &&
            googleMobileHtmlClient.supportsLanguagePair(sourceLang, targetLang)
        ) {
            selected.add(googleMobileHtmlClient)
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
                "Các API dịch online đang tạm giới hạn tần suất (429). Hãy chuyển sang Google Offline (ML Kit) hoặc Từ điển của app để dịch không giới hạn."
            )
        }
        throw VietDubException.TranslationFailed(
            lastError?.message ?: "Không kết nối được tới các API dịch. Hãy kiểm tra mạng hoặc chuyển sang Google Offline.",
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
        // Gom lô lớn hơn (~28 câu / ~2.600 ký tự) giúp giảm 60% số lần gọi HTTP -> tránh kích hoạt giới hạn 429
        val targetMaxLines = if (engines.size >= 2) 28 else 34
        val targetMaxChars = if (engines.size >= 2) 2600 else 3200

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
