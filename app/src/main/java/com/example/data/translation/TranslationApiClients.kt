package com.example.data.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

internal class ApiEngineFailure(
    val engineId: String,
    val isRateLimitOrBlocked: Boolean,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

internal interface BatchTranslationApiClient {
    val engineId: String
    val shortLabel: String
    val maxBatchLines: Int
    val maxBatchChars: Int

    fun supportsLanguagePair(sourceLang: String, targetLang: String): Boolean = true

    suspend fun translateBatch(
        lines: List<String>,
        sourceLang: String,
        targetLang: String,
    ): List<String>

    fun cancelActive()
}

private const val SHARED_BROWSER_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

private fun executeTrackedString(
    httpClient: OkHttpClient,
    activeCalls: MutableSet<Call>,
    engineId: String,
    request: Request,
): String {
    val call = httpClient.newCall(request)
    activeCalls.add(call)
    return try {
        call.execute().use { resp ->
            if (resp.code == 429 || resp.code == 503 || resp.code == 403 || resp.code == 401) {
                throw ApiEngineFailure(
                    engineId = engineId,
                    isRateLimitOrBlocked = true,
                    message = "$engineId giới hạn/từ chối (HTTP ${resp.code})",
                )
            }
            if (!resp.isSuccessful) {
                throw ApiEngineFailure(
                    engineId = engineId,
                    isRateLimitOrBlocked = resp.code >= 500,
                    message = "$engineId trả lỗi HTTP ${resp.code}",
                )
            }
            resp.body?.string().orEmpty()
        }
    } catch (e: ApiEngineFailure) {
        throw e
    } catch (e: IOException) {
        if (call.isCanceled()) throw CancellationException("Đã hủy dịch.", e)
        throw ApiEngineFailure(
            engineId = engineId,
            isRateLimitOrBlocked = false,
            message = "$engineId lỗi mạng: ${e.message}",
            cause = e,
        )
    } finally {
        activeCalls.remove(call)
    }
}

/**
 * 1. Google Dịch GTX (translate.googleapis.com) — ổn định, hỗ trợ batch qua newline + tách đôi nếu lệch dòng.
 */
internal class GoogleGtxApiClient(
    private val httpClient: OkHttpClient,
) : BatchTranslationApiClient {

    override val engineId: String = "google_gtx"
    override val shortLabel: String = "Google GTX"
    override val maxBatchLines: Int = 24
    override val maxBatchChars: Int = 2000

    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()

    override fun cancelActive() {
        activeCalls.forEach { runCatching { it.cancel() } }
        activeCalls.clear()
    }

    override suspend fun translateBatch(
        lines: List<String>,
        sourceLang: String,
        targetLang: String,
    ): List<String> {
        currentCoroutineContext().ensureActive()
        if (lines.isEmpty()) return emptyList()
        if (lines.size == 1) {
            return listOf(translateSingle(lines[0], sourceLang, targetLang))
        }

        val joined = lines.joinToString("\n")
        val raw = translateSingle(joined, sourceLang, targetLang)
        val split = raw.replace("\r\n", "\n").split("\n").map { it.trim() }
        if (split.size == lines.size && split.none { it.isEmpty() }) {
            return split
        }

        // Chia đôi để giữ khớp 1-1 chính xác
        val mid = lines.size / 2
        val left = translateBatch(lines.subList(0, mid), sourceLang, targetLang)
        val right = translateBatch(lines.subList(mid, lines.size), sourceLang, targetLang)
        return left + right
    }

    private suspend fun translateSingle(text: String, sourceLang: String, targetLang: String): String {
        currentCoroutineContext().ensureActive()
        val formBody = FormBody.Builder()
            .add("client", "gtx")
            .add("sl", sourceLang)
            .add("tl", targetLang)
            .add("dt", "t")
            .add("q", text)
            .build()

        val request = Request.Builder()
            .url("https://translate.googleapis.com/translate_a/single")
            .header("User-Agent", SHARED_BROWSER_UA)
            .post(formBody)
            .build()

        val body = executeTrackedString(httpClient, activeCalls, engineId, request)
        return try {
            val root = JSONArray(body)
            val sentences = root.optJSONArray(0)
                ?: throw ApiEngineFailure(engineId, false, "Phản hồi Google GTX không hợp lệ.")
            val sb = StringBuilder()
            for (i in 0 until sentences.length()) {
                sb.append(sentences.optJSONArray(i)?.optString(0, "").orEmpty())
            }
            sb.toString().trim()
        } catch (e: ApiEngineFailure) {
            throw e
        } catch (e: Exception) {
            throw ApiEngineFailure(engineId, false, "Lỗi phân tích JSON Google GTX.", e)
        }
    }
}

/**
 * 2. Google Clients5 (clients5.google.com/translate_a/t) — hỗ trợ gửi nhiều tham số `q` trong 1 POST,
 * trả về mảng khớp 1-1 từng câu không bao giờ lệch dòng và tách luồng giới hạn riêng với GTX.
 */
internal class GoogleClients5ApiClient(
    private val httpClient: OkHttpClient,
) : BatchTranslationApiClient {

    override val engineId: String = "google_clients5"
    override val shortLabel: String = "Google C5"
    override val maxBatchLines: Int = 22
    override val maxBatchChars: Int = 1800

    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()

    override fun cancelActive() {
        activeCalls.forEach { runCatching { it.cancel() } }
        activeCalls.clear()
    }

    override suspend fun translateBatch(
        lines: List<String>,
        sourceLang: String,
        targetLang: String,
    ): List<String> {
        currentCoroutineContext().ensureActive()
        if (lines.isEmpty()) return emptyList()

        val formBuilder = FormBody.Builder()
            .add("client", "dict-chrome-ex")
            .add("sl", sourceLang)
            .add("tl", targetLang)
        for (line in lines) {
            formBuilder.add("q", line)
        }

        val request = Request.Builder()
            .url("https://clients5.google.com/translate_a/t")
            .header("User-Agent", SHARED_BROWSER_UA)
            .post(formBuilder.build())
            .build()

        val body = executeTrackedString(httpClient, activeCalls, engineId, request)
        return try {
            val arr = JSONArray(body)
            if (arr.length() != lines.size) {
                throw ApiEngineFailure(engineId, false, "Số dòng Clients5 trả về (${arr.length()}) không khớp (${lines.size}).")
            }
            val out = ArrayList<String>(lines.size)
            for (i in 0 until arr.length()) {
                val item = arr.opt(i)
                val translated = when (item) {
                    is JSONArray -> item.optString(0, "")
                    is String -> item
                    else -> ""
                }.trim()
                out.add(translated.ifBlank { lines[i] })
            }
            out
        } catch (e: ApiEngineFailure) {
            throw e
        } catch (e: Exception) {
            throw ApiEngineFailure(engineId, false, "Lỗi phân tích JSON Google Clients5.", e)
        }
    }
}

/**
 * 3. Microsoft Edge Translator (miễn phí không cần API key) — lấy JWT miễn phí từ edge.microsoft.com/translate/auth
 * và gửi mảng JSON tới 25 câu trong 1 lần gọi, khớp 1-1 tuyệt đối, tốc độ rất cao.
 */
internal class MicrosoftEdgeApiClient(
    private val httpClient: OkHttpClient,
) : BatchTranslationApiClient {

    override val engineId: String = "microsoft_edge"
    override val shortLabel: String = "Edge"
    override val maxBatchLines: Int = 25
    override val maxBatchChars: Int = 2400

    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
    private val tokenMutex = Mutex()

    @Volatile
    private var cachedToken: String? = null

    @Volatile
    private var tokenFetchedAtMs: Long = 0L

    override fun cancelActive() {
        activeCalls.forEach { runCatching { it.cancel() } }
        activeCalls.clear()
    }

    override suspend fun translateBatch(
        lines: List<String>,
        sourceLang: String,
        targetLang: String,
    ): List<String> {
        currentCoroutineContext().ensureActive()
        if (lines.isEmpty()) return emptyList()

        return try {
            executeBatchWithToken(lines, sourceLang, targetLang, forceRefreshToken = false)
        } catch (e: ApiEngineFailure) {
            if (e.isRateLimitOrBlocked && e.message?.contains("401") == true) {
                executeBatchWithToken(lines, sourceLang, targetLang, forceRefreshToken = true)
            } else {
                throw e
            }
        }
    }

    private suspend fun executeBatchWithToken(
        lines: List<String>,
        sourceLang: String,
        targetLang: String,
        forceRefreshToken: Boolean,
    ): List<String> {
        val token = getAuthToken(forceRefreshToken)
        val urlBuilder = "https://api-edge.cognitive.microsofttranslator.com/translate"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("api-version", "3.0")
            .addQueryParameter("to", mapToEdgeLang(targetLang))

        if (!sourceLang.equals("auto", ignoreCase = true) && sourceLang.isNotBlank()) {
            urlBuilder.addQueryParameter("from", mapToEdgeLang(sourceLang))
        }

        val payload = JSONArray()
        for (line in lines) {
            payload.put(JSONObject().put("Text", line))
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("Authorization", "Bearer $token")
            .header("User-Agent", SHARED_BROWSER_UA)
            .header("Content-Type", "application/json; charset=UTF-8")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val body = executeTrackedString(httpClient, activeCalls, engineId, request)
        return try {
            val arr = JSONArray(body)
            if (arr.length() != lines.size) {
                throw ApiEngineFailure(engineId, false, "Số phần tử Edge trả về (${arr.length()}) không khớp (${lines.size}).")
            }
            val out = ArrayList<String>(lines.size)
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i)
                val trans = item?.optJSONArray("translations")
                    ?.optJSONObject(0)
                    ?.optString("text", "")
                    .orEmpty()
                    .trim()
                out.add(trans.ifBlank { lines[i] })
            }
            out
        } catch (e: ApiEngineFailure) {
            throw e
        } catch (e: Exception) {
            throw ApiEngineFailure(engineId, false, "Lỗi phân tích JSON Microsoft Edge.", e)
        }
    }

    private suspend fun getAuthToken(forceRefresh: Boolean): String = tokenMutex.withLock {
        val now = System.currentTimeMillis()
        val existing = cachedToken
        if (!forceRefresh && !existing.isNullOrBlank() && now - tokenFetchedAtMs < TOKEN_TTL_MS) {
            return existing
        }
        val req = Request.Builder()
            .url("https://edge.microsoft.com/translate/auth")
            .header("User-Agent", SHARED_BROWSER_UA)
            .get()
            .build()
        val token = executeTrackedString(httpClient, activeCalls, engineId, req).trim()
        if (token.length < 20) {
            throw ApiEngineFailure(engineId, true, "Không lấy được phiên dịch miễn phí của Microsoft Edge.")
        }
        cachedToken = token
        tokenFetchedAtMs = now
        token
    }

    private fun mapToEdgeLang(code: String): String {
        return when (code.lowercase()) {
            "zh-cn", "zh" -> "zh-Hans"
            "zh-tw" -> "zh-Hant"
            else -> code.substringBefore("-")
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=UTF-8".toMediaType()
        private const val TOKEN_TTL_MS = 7 * 60 * 1000L
    }
}

/**
 * 4. Lingva Translate — máy chủ công khai độc lập, không cần API key, hỗ trợ `auto`.
 */
internal class LingvaApiClient(
    private val httpClient: OkHttpClient,
) : BatchTranslationApiClient {

    override val engineId: String = "lingva"
    override val shortLabel: String = "Lingva"
    override val maxBatchLines: Int = 14
    override val maxBatchChars: Int = 1000

    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
    private val mirrors = listOf(
        "https://lingva.ml",
        "https://lingva.lunar.icu",
    )

    override fun cancelActive() {
        activeCalls.forEach { runCatching { it.cancel() } }
        activeCalls.clear()
    }

    override suspend fun translateBatch(
        lines: List<String>,
        sourceLang: String,
        targetLang: String,
    ): List<String> {
        currentCoroutineContext().ensureActive()
        if (lines.isEmpty()) return emptyList()
        val joined = lines.joinToString("\n")
        val raw = requestAnyMirror(joined, mapLingvaLang(sourceLang), mapLingvaLang(targetLang))
        if (lines.size == 1) return listOf(raw)
        val split = raw.replace("\r\n", "\n").split("\n").map { it.trim() }
        if (split.size == lines.size && split.none { it.isEmpty() }) {
            return split
        }
        throw ApiEngineFailure(engineId, false, "Lingva trả về số dòng không khớp (${split.size}/${lines.size}).")
    }

    private suspend fun requestAnyMirror(text: String, src: String, tgt: String): String {
        val encoded = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
        var lastError: ApiEngineFailure? = null
        for (base in mirrors) {
            currentCoroutineContext().ensureActive()
            val req = Request.Builder()
                .url("$base/api/v1/$src/$tgt/$encoded")
                .header("User-Agent", SHARED_BROWSER_UA)
                .get()
                .build()
            try {
                val body = executeTrackedString(httpClient, activeCalls, engineId, req)
                val trans = JSONObject(body).optString("translation", "").trim()
                if (trans.isNotEmpty()) return trans
            } catch (e: ApiEngineFailure) {
                lastError = e
            } catch (e: Exception) {
                lastError = ApiEngineFailure(engineId, false, "Lỗi JSON Lingva.", e)
            }
        }
        throw lastError ?: ApiEngineFailure(engineId, true, "Các máy chủ Lingva không phản hồi.")
    }

    private fun mapLingvaLang(code: String): String {
        return when (code.lowercase()) {
            "auto" -> "auto"
            "zh-cn" -> "zh"
            else -> code.substringBefore("-")
        }
    }
}

/**
 * 5. MyMemory Free API — nguồn dịch miễn phí độc lập hoàn toàn (chạy khi xác định ngôn ngữ nguồn != auto).
 */
internal class MyMemoryApiClient(
    private val httpClient: OkHttpClient,
) : BatchTranslationApiClient {

    override val engineId: String = "mymemory"
    override val shortLabel: String = "MyMemory"
    override val maxBatchLines: Int = 6
    override val maxBatchChars: Int = 420

    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()

    override fun supportsLanguagePair(sourceLang: String, targetLang: String): Boolean {
        return sourceLang.isNotBlank() && !sourceLang.equals("auto", ignoreCase = true)
    }

    override fun cancelActive() {
        activeCalls.forEach { runCatching { it.cancel() } }
        activeCalls.clear()
    }

    override suspend fun translateBatch(
        lines: List<String>,
        sourceLang: String,
        targetLang: String,
    ): List<String> {
        currentCoroutineContext().ensureActive()
        if (lines.isEmpty()) return emptyList()
        val joined = lines.joinToString("\n")
        if (joined.length > 480) {
            throw ApiEngineFailure(engineId, false, "Lô vượt giới hạn 500 ký tự của MyMemory.")
        }

        val langPair = "${sourceLang.trim()}|${targetLang.trim()}"
        val url = "https://api.mymemory.translated.net/get"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("q", joined)
            .addQueryParameter("langpair", langPair)
            .build()

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", SHARED_BROWSER_UA)
            .get()
            .build()

        val body = executeTrackedString(httpClient, activeCalls, engineId, req)
        return try {
            val root = JSONObject(body)
            val responseStatus = root.optInt("responseStatus", 200)
            if (responseStatus == 429) {
                throw ApiEngineFailure(engineId, true, "MyMemory hết hạn mức miễn phí tạm thời.")
            }
            val translated = root.optJSONObject("responseData")?.optString("translatedText", "").orEmpty().trim()
            if (translated.isBlank() || translated.contains("MYMEMORY WARNING", ignoreCase = true)) {
                throw ApiEngineFailure(engineId, true, "MyMemory tạm hết lượt miễn phí.")
            }
            if (lines.size == 1) return listOf(translated)
            val split = translated.replace("\r\n", "\n").split("\n").map { it.trim() }
            if (split.size == lines.size && split.none { it.isEmpty() }) {
                split
            } else {
                throw ApiEngineFailure(engineId, false, "MyMemory trả về lệch số dòng.")
            }
        } catch (e: ApiEngineFailure) {
            throw e
        } catch (e: Exception) {
            throw ApiEngineFailure(engineId, false, "Lỗi JSON MyMemory.", e)
        }
    }
}

/**
 * 6. LibreTranslate tự cấu hình (tùy chọn — chỉ chạy khi người dùng tự nhập URL máy chủ riêng trong Cài đặt).
 */
internal class CustomLibreTranslateApiClient(
    private val httpClient: OkHttpClient,
    private val endpointUrlProvider: () -> String,
) : BatchTranslationApiClient {

    override val engineId: String = "custom_libre"
    override val shortLabel: String = "Libre"
    override val maxBatchLines: Int = 20
    override val maxBatchChars: Int = 2000

    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()

    fun isConfigured(): Boolean = parseEndpointAndKey() != null

    override fun cancelActive() {
        activeCalls.forEach { runCatching { it.cancel() } }
        activeCalls.clear()
    }

    override suspend fun translateBatch(
        lines: List<String>,
        sourceLang: String,
        targetLang: String,
    ): List<String> {
        currentCoroutineContext().ensureActive()
        val (url, apiKey) = parseEndpointAndKey()
            ?: throw ApiEngineFailure(engineId, true, "Chưa cấu hình URL LibreTranslate.")

        val qArray = JSONArray()
        lines.forEach { qArray.put(it) }

        val payload = JSONObject().apply {
            put("q", qArray)
            put("source", if (sourceLang.equals("auto", ignoreCase = true)) "auto" else sourceLang.substringBefore("-"))
            put("target", targetLang.substringBefore("-"))
            put("format", "text")
            if (!apiKey.isNullOrBlank()) put("api_key", apiKey)
        }

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", SHARED_BROWSER_UA)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val body = executeTrackedString(httpClient, activeCalls, engineId, req)
        return try {
            val root = JSONObject(body)
            val arr = root.optJSONArray("translatedText")
            if (arr != null && arr.length() == lines.size) {
                (0 until arr.length()).map { i -> arr.optString(i, lines[i]).trim().ifBlank { lines[i] } }
            } else {
                val single = root.optString("translatedText", "").trim()
                if (lines.size == 1 && single.isNotEmpty()) {
                    listOf(single)
                } else {
                    throw ApiEngineFailure(engineId, false, "Phản hồi LibreTranslate không khớp số dòng.")
                }
            }
        } catch (e: ApiEngineFailure) {
            throw e
        } catch (e: Exception) {
            throw ApiEngineFailure(engineId, false, "Lỗi phân tích JSON LibreTranslate.", e)
        }
    }

    private fun parseEndpointAndKey(): Pair<String, String?>? {
        val raw = endpointUrlProvider().trim()
        if (raw.isEmpty()) return null
        val parts = raw.split("|", limit = 2)
        val rawUrl = parts[0].trim()
        if (!rawUrl.startsWith("http://") && !rawUrl.startsWith("https://")) return null
        val normalizedUrl = if (rawUrl.endsWith("/translate")) rawUrl else rawUrl.trimEnd('/') + "/translate"
        val key = parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
        return normalizedUrl to key
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=UTF-8".toMediaType()
    }
}
