package com.example.data.subtitle

import android.util.Base64
import com.example.domain.model.ExtractedSubtitles
import com.example.domain.model.SubtitleCue
import com.example.domain.model.SubtitleTrackInfo
import com.example.domain.model.VideoMetadata
import com.example.domain.model.VietDubException
import com.example.domain.provider.SubtitleExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max

/**
 * Trích xuất phụ đề và bản chép lời YouTube trực tiếp qua InnerTube (đa client + Watch HTML + Transcript API).
 */
class YouTubeInnerTubeExtractor(
    private val httpClient: OkHttpClient,
) : SubtitleExtractor {

    override val id: String = "youtube_innertube"
    override val displayName: String = "YouTube InnerTube trực tiếp"

    private val activeCall = AtomicReference<Call?>(null)

    @Volatile
    private var cachedVisitorData: String? = null
    @Volatile
    private var cachedVisitorTimestampMs: Long = 0L

    override fun canHandle(url: String): Boolean = extractVideoId(url) != null

    override fun cancelActive() {
        activeCall.getAndSet(null)?.cancel()
    }

    override suspend fun extract(
        url: String,
        preferredSourceLang: String?,
        onStatus: (String) -> Unit,
    ): ExtractedSubtitles = withContext(Dispatchers.IO) {
        val videoId = extractVideoId(url)
            ?: throw VietDubException.InvalidUrl("Liên kết không phải video YouTube hợp lệ.")

        onStatus("Đang kết nối nhanh tới YouTube bằng mạng điện thoại...")
        currentCoroutineContext().ensureActive()

        var visitorData = getOrFetchVisitorData(videoId)

        var bestMetadataPlayer: JSONObject? = null
        var firstDiscoveredTrack: SubtitleTrackInfo? = null
        var lastPlayabilityError: String? = null

        // Thử lần lượt từng client và kiểm tra TẢI ĐƯỢC phụ đề thật sự (tránh dừng sớm khi 1 client trả timedtext rỗng 0 byte)
        val profiles = listOf(
            InnerTubeProfile(
                name = "ANDROID",
                clientIdHeader = "3",
                version = "20.10.38",
                userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14; en_US) gzip",
                extraClientFields = mapOf(
                    "osName" to "Android",
                    "osVersion" to "14",
                    "androidSdkVersion" to 34,
                    "hl" to "en",
                    "gl" to "US",
                ),
            ),
            InnerTubeProfile(
                name = "IOS",
                clientIdHeader = "5",
                version = "20.10.4",
                userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_1 like Mac OS X)",
                extraClientFields = mapOf(
                    "deviceMake" to "Apple",
                    "deviceModel" to "iPhone16,2",
                    "osName" to "iPhone",
                    "osVersion" to "18.1.0.22B83",
                    "hl" to "en",
                    "gl" to "US",
                ),
            ),
            InnerTubeProfile(
                name = "ANDROID_VR",
                clientIdHeader = "28",
                version = "1.60.19",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                extraClientFields = mapOf(
                    "deviceMake" to "Oculus",
                    "deviceModel" to "Quest 3",
                    "osName" to "Android",
                    "osVersion" to "12L",
                    "androidSdkVersion" to 32,
                    "hl" to "en",
                    "gl" to "US",
                ),
            ),
            InnerTubeProfile(
                name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                clientIdHeader = "85",
                version = "2.0",
                userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
                extraClientFields = mapOf(
                    "hl" to "en",
                    "gl" to "US",
                ),
                embedUrl = "https://www.youtube.com/watch?v=$videoId",
            ),
        )

        for (profile in profiles) {
            currentCoroutineContext().ensureActive()
            val candidate = fetchInnerTubePlayer(videoId, profile, visitorData) ?: continue
            val playability = candidate.optJSONObject("playabilityStatus")
            val status = playability?.optString("status").orEmpty()

            if (bestMetadataPlayer == null && (status.equals("OK", ignoreCase = true) || candidate.optJSONObject("videoDetails") != null)) {
                bestMetadataPlayer = candidate
            }
            if (!status.equals("OK", ignoreCase = true) && status.isNotBlank()) {
                lastPlayabilityError = playability?.optString("reason")
                    ?.takeIf { it.isNotBlank() }
                    ?: status
            }

            val tracks = parseCaptionTracks(candidate)
            if (tracks.isEmpty()) continue

            val orderedTracks = orderTracksByPriority(tracks, preferredSourceLang)
            if (firstDiscoveredTrack == null) {
                firstDiscoveredTrack = orderedTracks.firstOrNull()
            }

            for (track in orderedTracks.take(3)) {
                currentCoroutineContext().ensureActive()
                val captionBaseUrl = track.url ?: continue
                onStatus("Đang tải phụ đề (${track.displayName})...")
                val parsed = downloadAndParseTrack(captionBaseUrl, profile.userAgent)
                if (parsed.isNotEmpty()) {
                    val videoDetails = candidate.optJSONObject("videoDetails")
                        ?: bestMetadataPlayer?.optJSONObject("videoDetails")
                    return@withContext buildSuccessResult(
                        videoId = videoId,
                        videoDetails = videoDetails,
                        oembed = null,
                        orderedTracks = orderedTracks,
                        selectedTrack = track,
                        cues = SubtitleCueMerger.mergeFragmentedCues(parsed, isAutoGenerated = track.isAutoGenerated),
                        extractorLabel = displayName,
                    )
                }
            }
        }

        // Bước 2: Lấy trang watch Desktop (1 lượt HTML lấy đồng thời playerResponse + ytInitialData + clientVersion + visitorData)
        currentCoroutineContext().ensureActive()
        onStatus("Đang kiểm tra phụ đề và bản chép lời từ trang YouTube...")
        val watchData = fetchWatchPageBundle(videoId)
        if (!watchData?.visitorData.isNullOrBlank()) {
            visitorData = watchData?.visitorData
            cachedVisitorData = visitorData
            cachedVisitorTimestampMs = System.currentTimeMillis()
        }
        val activeWebClientVersion = watchData?.clientVersion ?: WEB_CLIENT_VERSION

        val watchPlayer = watchData?.playerResponse
        if (watchPlayer != null) {
            if (bestMetadataPlayer == null) {
                bestMetadataPlayer = watchPlayer
            }
            val webTracks = orderTracksByPriority(parseCaptionTracks(watchPlayer), preferredSourceLang)
            if (firstDiscoveredTrack == null) {
                firstDiscoveredTrack = webTracks.firstOrNull()
            }
            for (track in webTracks.take(3)) {
                currentCoroutineContext().ensureActive()
                val baseUrl = track.url ?: continue
                onStatus("Đang tải phụ đề (${track.displayName})...")
                val parsed = downloadAndParseTrack(baseUrl, DESKTOP_WEB_USER_AGENT)
                if (parsed.isNotEmpty()) {
                    return@withContext buildSuccessResult(
                        videoId = videoId,
                        videoDetails = watchPlayer.optJSONObject("videoDetails")
                            ?: bestMetadataPlayer?.optJSONObject("videoDetails"),
                        oembed = null,
                        orderedTracks = webTracks,
                        selectedTrack = track,
                        cues = SubtitleCueMerger.mergeFragmentedCues(parsed, isAutoGenerated = track.isAutoGenerated),
                        extractorLabel = displayName,
                    )
                }
            }
        }

        // Bước 3: Lấy trực tiếp qua YouTube Transcript API (không bị chặn timedtext 0 byte!),
        // thử bằng params thật từ ytInitialData -> /next (WEB) -> /next (ANDROID) -> protobuf fallback
        onStatus("Đang thử lấy bản chép lời trực tiếp qua YouTube Transcript API...")
        currentCoroutineContext().ensureActive()
        val transcriptResult = runCatching {
            fetchTranscriptViaApi(
                videoId = videoId,
                preferredSourceLang = preferredSourceLang,
                visitorData = visitorData,
                webClientVersion = activeWebClientVersion,
                watchTranscriptParams = watchData?.transcriptParams,
                trackHint = firstDiscoveredTrack,
            )
        }.getOrElse { err ->
            if (err is VietDubException.RateLimited) throw err
            null
        }

        if (transcriptResult != null && transcriptResult.cues.isNotEmpty()) {
            val videoDetails = bestMetadataPlayer?.optJSONObject("videoDetails")
            val oembed = if (videoDetails == null) {
                runCatching { fetchOEmbedMetadata(videoId) }.getOrNull()
            } else {
                null
            }
            val transcriptTrack = SubtitleTrackInfo(
                languageCode = transcriptResult.languageCode,
                displayName = transcriptResult.displayName,
                isAutoGenerated = true,
                url = null,
            )
            return@withContext buildSuccessResult(
                videoId = videoId,
                videoDetails = videoDetails,
                oembed = oembed,
                orderedTracks = listOf(transcriptTrack),
                selectedTrack = transcriptTrack,
                cues = SubtitleCueMerger.mergeFragmentedCues(transcriptResult.cues, isAutoGenerated = true),
                extractorLabel = "$displayName (Transcript API)",
            )
        }

        val resolvedPlayer = bestMetadataPlayer ?: throw VietDubException.ExtractorFailed(
            lastPlayabilityError?.let { "YouTube từ chối phát video này: $it" }
                ?: "Không đọc được thông tin video từ YouTube. Hãy kiểm tra lại liên kết hoặc thử chế độ dự phòng."
        )

        val playabilityStatus = resolvedPlayer.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
        if (playabilityStatus.equals("ERROR", ignoreCase = true) ||
            playabilityStatus.equals("UNPLAYABLE", ignoreCase = true)
        ) {
            val reason = resolvedPlayer.optJSONObject("playabilityStatus")?.optString("reason").orEmpty()
            throw VietDubException.ExtractorFailed(
                if (reason.isNotBlank()) "Video không khả dụng trên YouTube: $reason"
                else "Video này ở chế độ riêng tư hoặc đã bị gỡ trên YouTube."
            )
        }

        val finalTitle = resolvedPlayer.optJSONObject("videoDetails")
            ?.optString("title")
            ?.takeIf { it.isNotBlank() }
            ?: "Video YouTube ($videoId)"

        throw VietDubException.NoSubtitlesAvailable(
            message = "Video \"$finalTitle\" không có phụ đề sẵn hoặc YouTube đang chặn tải phụ đề trực tiếp. Hệ thống sẽ thử dự phòng yt-dlp, hoặc bạn có thể dán bản chép lời / chọn tệp .srt.",
            videoTitle = finalTitle,
        )
    }

    private fun buildSuccessResult(
        videoId: String,
        videoDetails: JSONObject?,
        oembed: JSONObject?,
        orderedTracks: List<SubtitleTrackInfo>,
        selectedTrack: SubtitleTrackInfo,
        cues: List<SubtitleCue>,
        extractorLabel: String,
    ): ExtractedSubtitles {
        val title = videoDetails?.optString("title")?.takeIf { it.isNotBlank() }
            ?: oembed?.optString("title")?.takeIf { it.isNotBlank() }
            ?: "Video YouTube ($videoId)"
        val author = videoDetails?.optString("author")?.takeIf { it.isNotBlank() }
            ?: oembed?.optString("author_name")?.takeIf { it.isNotBlank() }
        val durationSec = videoDetails?.optString("lengthSeconds")?.toLongOrNull()
        val thumbUrl = extractBestThumbnail(videoDetails)
            ?: oembed?.optString("thumbnail_url")?.takeIf { it.isNotBlank() }
            ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        val metadata = VideoMetadata(
            sourceUrl = "https://www.youtube.com/watch?v=$videoId",
            videoId = videoId,
            title = title,
            author = author,
            durationSeconds = durationSec,
            thumbnailUrl = thumbUrl,
            platform = "YouTube",
            availableTracks = orderedTracks,
            selectedTrackLanguage = selectedTrack.languageCode,
            isAutoGenerated = selectedTrack.isAutoGenerated,
        )
        return ExtractedSubtitles(
            metadata = metadata,
            cues = cues,
            extractorUsed = extractorLabel,
        )
    }

    private fun getOrFetchVisitorData(videoId: String): String? {
        val now = System.currentTimeMillis()
        val cached = cachedVisitorData
        if (!cached.isNullOrBlank() && now - cachedVisitorTimestampMs < VISITOR_CACHE_TTL_MS) {
            return cached
        }
        val fetched = runCatching { fetchVisitorData(videoId) }.getOrNull()
        if (!fetched.isNullOrBlank()) {
            cachedVisitorData = fetched
            cachedVisitorTimestampMs = now
        }
        return fetched
    }

    private fun fetchVisitorData(videoId: String): String? {
        val payload = JSONObject().apply {
            put("context", JSONObject().put("client", buildWebClientJson(null, WEB_CLIENT_VERSION)))
        }
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false")
            .header("User-Agent", DESKTOP_WEB_USER_AGENT)
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", WEB_CLIENT_VERSION)
            .header("Content-Type", "application/json")
            .header("Origin", "https://www.youtube.com")
            .header("Referer", "https://www.youtube.com/watch?v=$videoId")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val json = runCatching { executeJsonRequest(req) }.getOrNull()
        val fromApi = json?.optJSONObject("responseContext")
            ?.optString("visitorData")
            ?.takeIf { it.isNotBlank() }
        if (fromApi != null) return fromApi

        val html = executeTextGet("https://www.youtube.com/embed/$videoId", DESKTOP_WEB_USER_AGENT) ?: return null
        return Regex(""""visitorData"\s*:\s*"([^"]+)"""")
            .find(html)
            ?.groupValues
            ?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }
    }

    private fun fetchOEmbedMetadata(videoId: String): JSONObject? {
        val text = executeTextGet(
            url = "https://www.youtube.com/oembed?url=https://www.youtube.com/watch?v=$videoId&format=json",
            userAgent = DESKTOP_WEB_USER_AGENT,
        ) ?: return null
        return runCatching { JSONObject(text) }.getOrNull()
    }

    private fun fetchTranscriptViaApi(
        videoId: String,
        preferredSourceLang: String?,
        visitorData: String?,
        webClientVersion: String,
        watchTranscriptParams: String?,
        trackHint: SubtitleTrackInfo?,
    ): TranscriptApiResult? {
        val candidateParams = LinkedHashSet<String>()
        if (!watchTranscriptParams.isNullOrBlank()) {
            candidateParams.add(watchTranscriptParams)
        }

        // Lấy params từ /next bằng Desktop WEB
        runCatching { fetchTranscriptParamsFromNextWeb(videoId, visitorData, webClientVersion) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let { candidateParams.add(it) }

        // Dự phòng lấy params từ /next bằng ANDROID client
        if (candidateParams.isEmpty()) {
            runCatching { fetchTranscriptParamsFromNextAndroid(videoId, visitorData) }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { candidateParams.add(it) }
        }

        // Dự phòng mã hóa protobuf chuẩn theo ngôn ngữ track phát hiện được + dạng cơ bản
        if (trackHint != null) {
            candidateParams.add(
                encodeTranscriptParamsWithTrack(
                    videoId = videoId,
                    languageCode = trackHint.languageCode,
                    isAuto = trackHint.isAutoGenerated,
                )
            )
        }
        candidateParams.add(encodeTranscriptParamsFallback(videoId))

        // Thử gọi get_transcript bằng Desktop WEB trước, nếu chưa ra thử tiếp ANDROID
        for (useAndroidClient in listOf(false, true)) {
            for (params in candidateParams) {
                val initialJson = if (useAndroidClient) {
                    fetchGetTranscriptAndroid(videoId, params, visitorData)
                } else {
                    fetchGetTranscriptWeb(videoId, params, visitorData, webClientVersion)
                } ?: continue

                val chosenJson = if (!useAndroidClient) {
                    maybeSwitchTranscriptLanguage(videoId, initialJson, preferredSourceLang, visitorData, webClientVersion)
                        ?: initialJson
                } else {
                    initialJson
                }

                val cues = parseGetTranscriptCues(chosenJson)
                if (cues.isNotEmpty()) {
                    val langLabel = extractSelectedTranscriptLanguage(chosenJson)
                    val langCode = preferredSourceLang
                        ?.takeIf { it.isNotBlank() && !it.equals("auto", ignoreCase = true) }
                        ?: trackHint?.languageCode
                        ?: "auto"
                    return TranscriptApiResult(
                        cues = cues,
                        languageCode = langCode,
                        displayName = langLabel ?: "Bản chép lời YouTube",
                    )
                }
            }
        }
        return null
    }

    private fun fetchTranscriptParamsFromNextWeb(
        videoId: String,
        visitorData: String?,
        webClientVersion: String,
    ): String? {
        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("context", JSONObject().put("client", buildWebClientJson(visitorData, webClientVersion)))
        }
        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/next?prettyPrint=false")
            .header("User-Agent", DESKTOP_WEB_USER_AGENT)
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", webClientVersion)
            .header("Accept-Language", "en-US,en;q=0.9,vi;q=0.8")
            .header("Content-Type", "application/json")
            .header("Origin", "https://www.youtube.com")
            .header("Referer", "https://www.youtube.com/watch?v=$videoId")
            .apply { if (!visitorData.isNullOrBlank()) header("X-Goog-Visitor-Id", visitorData) }
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val json = executeJsonRequest(request) ?: return null
        return findGetTranscriptParams(json)
    }

    private fun fetchTranscriptParamsFromNextAndroid(videoId: String, visitorData: String?): String? {
        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("context", JSONObject().put("client", buildAndroidClientJson(visitorData)))
        }
        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/next?prettyPrint=false")
            .header("User-Agent", ANDROID_USER_AGENT)
            .header("X-YouTube-Client-Name", "3")
            .header("X-YouTube-Client-Version", ANDROID_CLIENT_VERSION)
            .header("Accept-Language", "en-US,en;q=0.9,vi;q=0.8")
            .header("Content-Type", "application/json")
            .apply { if (!visitorData.isNullOrBlank()) header("X-Goog-Visitor-Id", visitorData) }
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val json = executeJsonRequest(request) ?: return null
        return findGetTranscriptParams(json)
    }

    private fun fetchGetTranscriptWeb(
        videoId: String,
        params: String,
        visitorData: String?,
        webClientVersion: String,
    ): JSONObject? {
        val payload = JSONObject().apply {
            put("params", params)
            put("context", JSONObject().put("client", buildWebClientJson(visitorData, webClientVersion)))
        }
        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/get_transcript?prettyPrint=false")
            .header("User-Agent", DESKTOP_WEB_USER_AGENT)
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", webClientVersion)
            .header("Accept-Language", "en-US,en;q=0.9,vi;q=0.8")
            .header("Content-Type", "application/json")
            .header("Origin", "https://www.youtube.com")
            .header("Referer", "https://www.youtube.com/watch?v=$videoId")
            .apply { if (!visitorData.isNullOrBlank()) header("X-Goog-Visitor-Id", visitorData) }
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return executeJsonRequest(request)
    }

    private fun fetchGetTranscriptAndroid(
        videoId: String,
        params: String,
        visitorData: String?,
    ): JSONObject? {
        val payload = JSONObject().apply {
            put("params", params)
            put("context", JSONObject().put("client", buildAndroidClientJson(visitorData)))
        }
        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/get_transcript?prettyPrint=false")
            .header("User-Agent", ANDROID_USER_AGENT)
            .header("X-YouTube-Client-Name", "3")
            .header("X-YouTube-Client-Version", ANDROID_CLIENT_VERSION)
            .header("Accept-Language", "en-US,en;q=0.9,vi;q=0.8")
            .header("Content-Type", "application/json")
            .apply { if (!visitorData.isNullOrBlank()) header("X-Goog-Visitor-Id", visitorData) }
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return executeJsonRequest(request)
    }

    private fun maybeSwitchTranscriptLanguage(
        videoId: String,
        transcriptJson: JSONObject,
        preferredSourceLang: String?,
        visitorData: String?,
        webClientVersion: String,
    ): JSONObject? {
        val pref = preferredSourceLang?.trim()?.lowercase()?.takeIf { it.isNotBlank() && it != "auto" }
            ?: return null
        val menuItems = findTranscriptLanguageMenuItems(transcriptJson)
        if (menuItems.isEmpty()) return null

        val currentSelected = menuItems.firstOrNull { it.optBoolean("selected", false) }
        val currentTitle = currentSelected?.optString("title").orEmpty()
        if (matchesLanguageTitle(currentTitle, pref)) return null

        val targetItem = menuItems.firstOrNull { item ->
            matchesLanguageTitle(item.optString("title"), pref)
        } ?: return null

        val continuation = targetItem
            .optJSONObject("continuation")
            ?.optJSONObject("reloadContinuationData")
            ?.optString("continuation")
            ?.takeIf { it.isNotBlank() }
            ?: return null

        return fetchGetTranscriptWeb(videoId, continuation, visitorData, webClientVersion)
    }

    private fun parseGetTranscriptCues(transcriptJson: JSONObject): List<SubtitleCue> {
        val segments = mutableListOf<JSONObject>()
        collectTranscriptSegments(transcriptJson, segments)
        if (segments.isEmpty()) return emptyList()

        val rawCues = mutableListOf<SubtitleCue>()
        for (seg in segments) {
            val startMs = seg.optString("startMs").toLongOrNull()
                ?: seg.optLong("startMs", -1L).takeIf { it >= 0L }
                ?: parseFormattedTimeToMs(
                    seg.optJSONObject("startTimeText")?.optString("simpleText")
                        ?: seg.optJSONObject("startTimeText")?.optString("content")
                        ?: seg.optString("startTimeText")
                )
                ?: continue
            val endMsRaw = seg.optString("endMs").toLongOrNull()
                ?: seg.optLong("endMs", -1L).takeIf { it > startMs }

            val snippetObj = seg.optJSONObject("snippet")
            val text = extractTextFromSnippet(snippetObj)
                .replace(Regex("""\s+"""), " ")
                .trim()
            if (text.isBlank()) continue

            val safeEndMs = if (endMsRaw != null && endMsRaw > startMs) {
                endMsRaw
            } else {
                startMs + 2500L
            }
            rawCues.add(
                SubtitleCue(
                    index = rawCues.size + 1,
                    startMs = startMs,
                    endMs = max(startMs + 250L, safeEndMs),
                    originalText = text,
                )
            )
        }
        return rawCues
    }

    private fun extractTextFromSnippet(snippetObj: JSONObject?): String {
        if (snippetObj == null) return ""
        val runs = snippetObj.optJSONArray("runs")
        if (runs != null && runs.length() > 0) {
            val sb = StringBuilder()
            for (i in 0 until runs.length()) {
                val run = runs.optJSONObject(i) ?: continue
                sb.append(run.optString("text", ""))
            }
            if (sb.isNotBlank()) return sb.toString()
        }
        snippetObj.optString("content").takeIf { it.isNotBlank() }?.let { return it }
        snippetObj.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
        return ""
    }

    private fun parseFormattedTimeToMs(raw: String?): Long? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parts = text.split(":").mapNotNull { it.trim().toLongOrNull() }
        return when (parts.size) {
            2 -> (parts[0] * 60L + parts[1]) * 1000L
            3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
            else -> null
        }
    }

    private fun collectTranscriptSegments(node: Any?, out: MutableList<JSONObject>) {
        when (node) {
            is JSONObject -> {
                val renderer = node.optJSONObject("transcriptSegmentRenderer")
                    ?: node.optJSONObject("transcriptSegmentViewModel")
                if (renderer != null) {
                    out.add(renderer)
                    return
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    collectTranscriptSegments(node.opt(key), out)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    collectTranscriptSegments(node.opt(i), out)
                }
            }
        }
    }

    private fun findGetTranscriptParams(node: Any?): String? {
        when (node) {
            is JSONObject -> {
                val endpoint = node.optJSONObject("getTranscriptEndpoint")
                val params = endpoint?.optString("params")?.takeIf { it.isNotBlank() }
                if (params != null) return params
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    findGetTranscriptParams(node.opt(key))?.let { return it }
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    findGetTranscriptParams(node.opt(i))?.let { return it }
                }
            }
        }
        return null
    }

    private fun findTranscriptLanguageMenuItems(node: Any?): List<JSONObject> {
        when (node) {
            is JSONObject -> {
                val menu = node.optJSONObject("sortFilterSubMenuRenderer")
                val items = menu?.optJSONArray("subMenuItems")
                if (items != null && items.length() > 0) {
                    return (0 until items.length()).mapNotNull { items.optJSONObject(it) }
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val found = findTranscriptLanguageMenuItems(node.opt(key))
                    if (found.isNotEmpty()) return found
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val found = findTranscriptLanguageMenuItems(node.opt(i))
                    if (found.isNotEmpty()) return found
                }
            }
        }
        return emptyList()
    }

    private fun extractSelectedTranscriptLanguage(transcriptJson: JSONObject): String? {
        val items = findTranscriptLanguageMenuItems(transcriptJson)
        return items.firstOrNull { it.optBoolean("selected", false) }
            ?.optString("title")
            ?.takeIf { it.isNotBlank() }
    }

    private fun matchesLanguageTitle(title: String, prefCode: String): Boolean {
        if (title.isBlank()) return false
        val lower = title.lowercase()
        val base = prefCode.substringBefore("-")
        val keywords = when (base) {
            "en" -> listOf("english", "tiếng anh")
            "vi" -> listOf("vietnamese", "tiếng việt")
            "zh" -> listOf("chinese", "tiếng trung", "mandarin")
            "ja" -> listOf("japanese", "tiếng nhật")
            "ko" -> listOf("korean", "tiếng hàn")
            "fr" -> listOf("french", "tiếng pháp")
            "es" -> listOf("spanish", "tiếng tây ban nha")
            "de" -> listOf("german", "tiếng đức")
            "ru" -> listOf("russian", "tiếng nga")
            "th" -> listOf("thai", "tiếng thái")
            "id" -> listOf("indonesian", "tiếng indonesia")
            else -> listOf(prefCode, base)
        }
        return keywords.any { lower.contains(it) }
    }

    private fun encodeTranscriptParamsFallback(videoId: String): String {
        val out = ByteArrayOutputStream()
        writeProtobufString(out, 1, videoId)
        return Base64.encodeToString(
            out.toByteArray(),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }

    private fun encodeTranscriptParamsWithTrack(
        videoId: String,
        languageCode: String,
        isAuto: Boolean,
    ): String {
        val inner = ByteArrayOutputStream()
        if (isAuto) {
            writeProtobufString(inner, 1, "asr")
        }
        writeProtobufString(inner, 2, languageCode)
        val innerBase64 = Base64.encodeToString(
            inner.toByteArray(),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val outer = ByteArrayOutputStream()
        writeProtobufString(outer, 1, videoId)
        writeProtobufString(outer, 2, innerBase64)
        outer.write(0x18) // field 3, varint
        outer.write(0x01)
        return Base64.encodeToString(
            outer.toByteArray(),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }

    private fun writeProtobufString(out: ByteArrayOutputStream, fieldNumber: Int, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        out.write((fieldNumber shl 3) or 2)
        var len = bytes.size
        while (len > 0x7F) {
            out.write((len and 0x7F) or 0x80)
            len = len ushr 7
        }
        out.write(len)
        out.write(bytes)
    }

    private fun buildWebClientJson(visitorData: String?, clientVersion: String): JSONObject {
        return JSONObject().apply {
            put("clientName", "WEB")
            put("clientVersion", clientVersion)
            put("hl", "en")
            put("gl", "US")
            if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
        }
    }

    private fun buildAndroidClientJson(visitorData: String?): JSONObject {
        return JSONObject().apply {
            put("clientName", "ANDROID")
            put("clientVersion", ANDROID_CLIENT_VERSION)
            put("osName", "Android")
            put("osVersion", "14")
            put("androidSdkVersion", 34)
            put("hl", "en")
            put("gl", "US")
            if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
        }
    }

    private fun fetchInnerTubePlayer(
        videoId: String,
        profile: InnerTubeProfile,
        visitorData: String?,
    ): JSONObject? {
        val clientJson = JSONObject().apply {
            put("clientName", profile.name)
            put("clientVersion", profile.version)
            profile.extraClientFields.forEach { (k, v) -> put(k, v) }
            if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
        }
        val contextJson = JSONObject().put("client", clientJson)
        if (!profile.embedUrl.isNullOrBlank()) {
            contextJson.put("thirdParty", JSONObject().put("embedUrl", profile.embedUrl))
        }
        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("context", contextJson)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }

        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .header("User-Agent", profile.userAgent)
            .header("X-YouTube-Client-Name", profile.clientIdHeader)
            .header("X-YouTube-Client-Version", profile.version)
            .header("Accept-Language", "en-US,en;q=0.9,vi;q=0.8")
            .header("Content-Type", "application/json")
            .apply { if (!visitorData.isNullOrBlank()) header("X-Goog-Visitor-Id", visitorData) }
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return executeJsonRequest(request)
    }

    private data class WatchPageBundle(
        val playerResponse: JSONObject?,
        val transcriptParams: String?,
        val clientVersion: String?,
        val visitorData: String?,
    )

    private fun fetchWatchPageBundle(videoId: String): WatchPageBundle? {
        val request = Request.Builder()
            .url("https://www.youtube.com/watch?v=$videoId&hl=en&bpctr=9999999999")
            .header("User-Agent", DESKTOP_WEB_USER_AGENT)
            .header("Accept-Language", "en-US,en;q=0.9,vi;q=0.8")
            .header("Cookie", "CONSENT=YES+cb.20210328-17-p0.en+FX+667")
            .get()
            .build()

        val call = httpClient.newCall(request)
        activeCall.set(call)
        return try {
            call.execute().use { response ->
                if (!response.isSuccessful) return null
                val html = response.body?.string().orEmpty()
                if (html.isBlank()) return null

                val playerJson = extractJsonByMarkers(
                    html,
                    listOf("var ytInitialPlayerResponse = ", "window[\"ytInitialPlayerResponse\"] = "),
                )
                val initialDataJson = extractJsonByMarkers(
                    html,
                    listOf("var ytInitialData = ", "window[\"ytInitialData\"] = "),
                )
                val transcriptParams = initialDataJson?.let { findGetTranscriptParams(it) }
                val clientVer = Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"([^"]+)"""")
                    .find(html)?.groupValues?.getOrNull(1)
                val visitor = Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""")
                    .find(html)?.groupValues?.getOrNull(1)
                    ?: Regex(""""visitorData"\s*:\s*"([^"]+)"""")
                        .find(html)?.groupValues?.getOrNull(1)

                WatchPageBundle(
                    playerResponse = playerJson,
                    transcriptParams = transcriptParams,
                    clientVersion = clientVer,
                    visitorData = visitor,
                )
            }
        } catch (e: IOException) {
            if (call.isCanceled()) throw e
            null
        } catch (_: Exception) {
            null
        } finally {
            activeCall.compareAndSet(call, null)
        }
    }

    private fun extractJsonByMarkers(html: String, markers: List<String>): JSONObject? {
        for (marker in markers) {
            val startIdx = html.indexOf(marker)
            if (startIdx >= 0) {
                val jsonText = extractBalancedJsonObject(html, startIdx + marker.length)
                if (jsonText != null) {
                    runCatching { JSONObject(jsonText) }.getOrNull()?.let { return it }
                }
            }
        }
        return null
    }

    private fun downloadAndParseTrack(baseUrl: String, userAgent: String): List<SubtitleCue> {
        val normalizedBase = baseUrl.replace("\\u0026", "&")

        // Thử nguyên bản baseUrl trước (giữ nguyên chữ ký/fmt gốc của client) rồi mới thử json3, vtt, srv3
        val candidateUrls = linkedSetOf(
            normalizedBase,
            replaceOrAppendFmt(normalizedBase, "json3"),
            replaceOrAppendFmt(normalizedBase, "vtt"),
            replaceOrAppendFmt(normalizedBase, "srv3"),
        )

        for (candidateUrl in candidateUrls) {
            val body = executeTextGet(candidateUrl, userAgent)
            if (!body.isNullOrBlank()) {
                val parsed = runCatching { SrtVttParser.parseSubtitleContent(body) }.getOrDefault(emptyList())
                if (parsed.isNotEmpty()) return parsed
            }
        }

        return emptyList()
    }

    private fun replaceOrAppendFmt(baseUrl: String, fmt: String): String {
        return if (baseUrl.contains("fmt=")) {
            baseUrl.replace(Regex("""fmt=[^&]+"""), "fmt=$fmt")
        } else {
            val sep = if (baseUrl.contains("?")) "&" else "?"
            "$baseUrl${sep}fmt=$fmt"
        }
    }

    private fun executeJsonRequest(request: Request): JSONObject? {
        val call = httpClient.newCall(request)
        activeCall.set(call)
        return try {
            call.execute().use { response ->
                if (response.code == 429) {
                    throw VietDubException.RateLimited(
                        "YouTube đang tạm giới hạn tần suất từ mạng hiện tại. Hãy đợi ít phút rồi thử lại."
                    )
                }
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                JSONObject(body)
            }
        } catch (e: VietDubException) {
            throw e
        } catch (e: IOException) {
            if (call.isCanceled()) throw e
            throw VietDubException.NoNetwork(
                "Không kết nối được tới YouTube. Vui lòng kiểm tra Wi-Fi hoặc 4G của điện thoại.",
                e
            )
        } catch (_: Exception) {
            null
        } finally {
            activeCall.compareAndSet(call, null)
        }
    }

    private fun executeTextGet(url: String, userAgent: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept-Language", "en-US,en;q=0.9,vi;q=0.8")
            .get()
            .build()

        val call = httpClient.newCall(request)
        activeCall.set(call)
        return try {
            call.execute().use { response ->
                if (response.code == 429) {
                    throw VietDubException.RateLimited(
                        "YouTube đang giới hạn tần suất tải phụ đề. Vui lòng thử lại sau vài phút."
                    )
                }
                if (!response.isSuccessful) null else response.body?.string()
            }
        } catch (e: VietDubException) {
            throw e
        } catch (e: IOException) {
            if (call.isCanceled()) throw e
            throw VietDubException.NoNetwork("Mất kết nối mạng khi tải tệp phụ đề từ YouTube.", e)
        } finally {
            activeCall.compareAndSet(call, null)
        }
    }

    private fun parseCaptionTracks(playerJson: JSONObject): List<SubtitleTrackInfo> {
        val arr = playerJson
            .optJSONObject("captions")
            ?.optJSONObject("playerCaptionsTracklistRenderer")
            ?.optJSONArray("captionTracks")
            ?: return emptyList()

        val list = mutableListOf<SubtitleTrackInfo>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val baseUrl = item.optString("baseUrl").takeIf { it.isNotBlank() } ?: continue
            val langCode = item.optString("languageCode").ifBlank { "und" }
            val kind = item.optString("kind")
            val isAuto = kind.equals("asr", ignoreCase = true)
            val nameObj = item.optJSONObject("name")
            val nameText = nameObj?.optString("simpleText")?.takeIf { it.isNotBlank() }
                ?: nameObj?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")?.takeIf { it.isNotBlank() }
                ?: langCode.uppercase()

            list.add(
                SubtitleTrackInfo(
                    languageCode = langCode,
                    displayName = if (isAuto) "$nameText (Tự động)" else nameText,
                    isAutoGenerated = isAuto,
                    url = baseUrl,
                )
            )
        }
        return list
    }

    private fun orderTracksByPriority(
        tracks: List<SubtitleTrackInfo>,
        preferredSourceLang: String?,
    ): List<SubtitleTrackInfo> {
        val normalizedPref = preferredSourceLang?.lowercase()?.takeIf { it.isNotBlank() && it != "auto" }
        val prefBase = normalizedPref?.substringBefore("-")

        // Ưu tiên phụ đề thủ công (có dấu câu chuẩn, ngắt câu rõ) trước phụ đề tự động ASR
        return tracks
            .distinctBy { "${it.languageCode}_${it.isAutoGenerated}_${it.url}" }
            .sortedWith(
                compareBy<SubtitleTrackInfo>(
                    { track ->
                        if (normalizedPref != null && prefBase != null &&
                            matchesLang(track.languageCode, normalizedPref, prefBase)
                        ) 0 else 1
                    },
                    { track -> if (!track.isAutoGenerated) 0 else 1 },
                    { track -> if (track.languageCode.startsWith("en", ignoreCase = true)) 0 else 1 },
                )
            )
    }

    private fun matchesLang(trackCode: String, fullPref: String, basePref: String): Boolean {
        val lower = trackCode.lowercase()
        return lower == fullPref || lower == basePref || lower.startsWith("$basePref-")
    }

    private fun extractBestThumbnail(videoDetails: JSONObject?): String? {
        val thumbs = videoDetails?.optJSONObject("thumbnail")?.optJSONArray("thumbnails") ?: return null
        if (thumbs.length() == 0) return null
        return thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")?.takeIf { it.isNotBlank() }
    }

    private fun extractBalancedJsonObject(source: String, startIndex: Int): String? {
        val openIdx = source.indexOf('{', startIndex)
        if (openIdx < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in openIdx until source.length) {
            val ch = source[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return source.substring(openIdx, i + 1)
                        }
                    }
                }
            }
        }
        return null
    }

    private data class InnerTubeProfile(
        val name: String,
        val clientIdHeader: String,
        val version: String,
        val userAgent: String,
        val extraClientFields: Map<String, Any>,
        val embedUrl: String? = null,
    )

    private data class TranscriptApiResult(
        val cues: List<SubtitleCue>,
        val languageCode: String,
        val displayName: String,
    )

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val VISITOR_CACHE_TTL_MS = 30L * 60L * 1000L
        private const val WEB_CLIENT_VERSION = "2.20260301.00.00"
        private const val ANDROID_CLIENT_VERSION = "20.10.38"
        private const val DESKTOP_WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"
        private const val ANDROID_USER_AGENT =
            "com.google.android.youtube/20.10.38 (Linux; U; Android 14; en_US) gzip"

        private val urlExtractRegex = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
        private val ytPatterns = listOf(
            Regex("""(?:youtube\.com/watch\?[^#\s]*v=|youtu\.be/|youtube\.com/shorts/|youtube\.com/embed/|youtube\.com/live/)([A-Za-z0-9_-]{11})"""),
            Regex("""[?&]v=([A-Za-z0-9_-]{11})"""),
        )

        fun extractFirstUrl(rawText: String): String? {
            val match = urlExtractRegex.find(rawText.trim()) ?: return null
            return match.value.trimEnd('.', ',', ';', ')', ']', '"', '\'')
        }

        fun extractVideoId(rawInput: String): String? {
            val candidate = extractFirstUrl(rawInput) ?: rawInput.trim()
            for (pattern in ytPatterns) {
                val id = pattern.find(candidate)?.groupValues?.getOrNull(1)
                if (!id.isNullOrBlank()) return id
            }
            return null
        }

        fun detectPlatformLabel(rawInput: String): String {
            val lower = rawInput.lowercase()
            return when {
                extractVideoId(rawInput) != null -> "YouTube"
                lower.contains("tiktok.com") -> "TikTok"
                lower.contains("facebook.com") || lower.contains("fb.watch") -> "Facebook"
                lower.contains("instagram.com") -> "Instagram"
                lower.contains("vimeo.com") -> "Vimeo"
                lower.contains("bilibili.com") -> "Bilibili"
                lower.startsWith("http://") || lower.startsWith("https://") -> "Liên kết web"
                else -> ""
            }
        }
    }
}
