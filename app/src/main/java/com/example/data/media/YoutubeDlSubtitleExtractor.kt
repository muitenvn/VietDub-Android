package com.example.data.subtitle

import android.content.Context
import com.example.domain.model.ExtractedSubtitles
import com.example.domain.model.SubtitleCue
import com.example.domain.model.SubtitleTrackInfo
import com.example.domain.model.VideoMetadata
import com.example.domain.model.VietDubException
import com.example.domain.provider.SubtitleExtractor
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Trích xuất phụ đề đa nền tảng (YouTube dự phòng, TikTok, Facebook, Instagram, Vimeo, v.v.)
 * bằng youtubedl-android (yt-dlp chạy trực tiếp trong thiết bị, dùng mạng Wi-Fi/4G của máy).
 */
class YoutubeDlSubtitleExtractor(
    private val appContext: Context,
    private val httpClient: OkHttpClient,
) : SubtitleExtractor {

    override val id: String = "youtubedl_android"
    override val displayName: String = "yt-dlp cục bộ (đa nền tảng)"

    private val initMutex = Mutex()
    @Volatile
    private var isInitialized = false

    private val activeProcessId = AtomicReference<String?>(null)
    private val activeHttpCall = AtomicReference<Call?>(null)

    override fun canHandle(url: String): Boolean {
        val clean = url.trim().lowercase()
        return clean.startsWith("http://") || clean.startsWith("https://")
    }

    override fun cancelActive() {
        activeProcessId.getAndSet(null)?.let { processId ->
            runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        }
        activeHttpCall.getAndSet(null)?.cancel()
    }

    private suspend fun ensureInitialized(onStatus: (String) -> Unit) {
        if (isInitialized) return
        initMutex.withLock {
            if (isInitialized) return
            onStatus("Đang khởi tạo bộ trích xuất yt-dlp cục bộ trên máy (chỉ lần đầu)...")
            try {
                YoutubeDL.getInstance().init(appContext)
                isInitialized = true
            } catch (e: YoutubeDLException) {
                throw VietDubException.ExtractorFailed(
                    "Không khởi tạo được yt-dlp trên thiết bị này. Hãy thử lại hoặc dùng tab Bản chép lời / Tệp .srt.",
                    e
                )
            }
        }
    }

    override suspend fun extract(
        url: String,
        preferredSourceLang: String?,
        onStatus: (String) -> Unit,
    ): ExtractedSubtitles = withContext(Dispatchers.IO) {
        ensureInitialized(onStatus)
        currentCoroutineContext().ensureActive()

        onStatus("Đang đọc thông tin video và danh sách phụ đề qua yt-dlp...")

        val infoJson = fetchInfoJson(url)
        currentCoroutineContext().ensureActive()

        val title = infoJson.optString("title").ifBlank { "Video trực tuyến" }
        val author = infoJson.optString("uploader")
            .ifBlank { infoJson.optString("channel") }
            .takeIf { it.isNotBlank() }
        val durationSec = infoJson.optLong("duration", -1L).takeIf { it > 0L }
        val thumbnail = infoJson.optString("thumbnail").takeIf { it.isNotBlank() }
        val extractorKey = infoJson.optString("extractor_key")
            .ifBlank { YouTubeInnerTubeExtractor.detectPlatformLabel(url).ifBlank { "Mạng xã hội" } }
        val videoId = infoJson.optString("id").takeIf { it.isNotBlank() }
        val httpHeaders = parseHttpHeaders(infoJson.optJSONObject("http_headers"))

        // Đảo thứ tự ưu tiên: automatic_captions (bản chép lời) trước subtitles (phụ đề thủ công)
        val autoTracks = extractTrackCandidates(infoJson.optJSONObject("automatic_captions"), isAuto = true)
        val manualTracks = extractTrackCandidates(infoJson.optJSONObject("subtitles"), isAuto = false)
        val allCandidates = autoTracks + manualTracks

        if (allCandidates.isEmpty()) {
            throw VietDubException.NoSubtitlesAvailable(
                message = "Video \"$title\" ($extractorKey) không có phụ đề sẵn. Tự nhận dạng giọng nói offline sẽ có ở Giai đoạn 4 — bạn có thể dán bản chép lời hoặc mở tệp .srt/.vtt.",
                videoTitle = title,
            )
        }

        val orderedCandidates = orderCandidatesByPriority(allCandidates, preferredSourceLang)
        // Thử rãnh đầu tiên và tối đa 4 rãnh dự phòng nếu rãnh trước trả rỗng
        val candidatesToTry = orderedCandidates.take(1 + MAX_FALLBACK_TRACKS)

        var chosen: TrackCandidate? = null
        var cues: List<SubtitleCue> = emptyList()

        for ((attemptIdx, candidate) in candidatesToTry.withIndex()) {
            currentCoroutineContext().ensureActive()
            val prefix = if (attemptIdx == 0) "Đang tải bản chép lời / phụ đề" else "Đang thử rãnh dự phòng ${attemptIdx}/$MAX_FALLBACK_TRACKS"
            onStatus("$prefix (${candidate.displayName})...")

            var candidateCues = downloadDirectTrack(candidate.url, httpHeaders)
            if (candidateCues.isEmpty()) {
                // Dự phòng để yt-dlp tự ghi tệp phụ đề đúng 1 ngôn ngữ đã chọn vào thư mục tạm
                candidateCues = downloadSingleSubtitleViaProcess(
                    url = url,
                    langCode = candidate.languageCode,
                    isAuto = candidate.isAutoGenerated,
                    onStatus = onStatus,
                )
            }

            if (candidateCues.isNotEmpty()) {
                chosen = candidate
                cues = candidateCues
                break
            }
        }

        if (cues.isEmpty() || chosen == null) {
            throw VietDubException.NoSubtitlesAvailable(
                message = "Không tải được nội dung phụ đề cho \"$title\". Hãy thử dán bản chép lời hoặc chọn tệp .srt/.vtt.",
                videoTitle = title,
            )
        }

        val trackInfos = orderedCandidates
            .distinctBy { "${it.languageCode}_${it.isAutoGenerated}" }
            .take(30)
            .map {
                SubtitleTrackInfo(
                    languageCode = it.languageCode,
                    displayName = it.displayName,
                    isAutoGenerated = it.isAutoGenerated,
                    url = it.url,
                )
            }

        ExtractedSubtitles(
            metadata = VideoMetadata(
                sourceUrl = url,
                videoId = videoId,
                title = title,
                author = author,
                durationSeconds = durationSec,
                thumbnailUrl = thumbnail,
                platform = extractorKey,
                availableTracks = trackInfos,
                selectedTrackLanguage = chosen.languageCode,
                isAutoGenerated = chosen.isAutoGenerated,
            ),
            cues = cues,
            extractorUsed = displayName,
        )
    }

    private fun fetchInfoJson(url: String): JSONObject {
        val isYouTube = YouTubeInnerTubeExtractor.extractVideoId(url) != null
        if (isYouTube) {
            val antiBotResult = runCatching {
                executeInfoJsonRequest(url, useAntiBotClients = true)
            }
            antiBotResult.getOrNull()?.let { return it }
            val err = antiBotResult.exceptionOrNull()
            if (err is CancellationException) throw err
        }
        return executeInfoJsonRequest(url, useAntiBotClients = false)
    }

    private fun executeInfoJsonRequest(url: String, useAntiBotClients: Boolean): JSONObject {
        val processId = "vd_info_${UUID.randomUUID()}"
        activeProcessId.set(processId)
        val request = YoutubeDLRequest(url).apply {
            addOption("--dump-single-json")
            addOption("--skip-download")
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--socket-timeout", "20")
            if (useAntiBotClients) {
                addOption("--extractor-args", YT_ANTIBOT_EXTRACTOR_ARGS)
            }
        }

        return try {
            val response = YoutubeDL.getInstance().execute(request, processId) { _, _, _ -> }
            val rawOut = response.out.trim()
            val jsonStart = rawOut.indexOf('{')
            if (jsonStart < 0) {
                throw VietDubException.ExtractorFailed(
                    "Không lấy được dữ liệu video từ liên kết này. Liên kết có thể riêng tư hoặc chưa được hỗ trợ."
                )
            }
            JSONObject(rawOut.substring(jsonStart))
        } catch (e: YoutubeDL.CanceledException) {
            throw CancellationException("Người dùng đã hủy tiến trình.", e)
        } catch (e: VietDubException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message.orEmpty().lowercase()
            when {
                msg.contains("429") || msg.contains("too many requests") ->
                    throw VietDubException.RateLimited(
                        "Nền tảng đang giới hạn tần suất từ mạng hiện tại. Vui lòng đợi vài phút rồi thử lại."
                    )
                msg.contains("unable to resolve") || msg.contains("network is unreachable") || msg.contains("timed out") ->
                    throw VietDubException.NoNetwork(
                        "Không kết nối được mạng để đọc liên kết video. Hãy kiểm tra Wi-Fi/4G.",
                        e
                    )
                msg.contains("unsupported url") ->
                    throw VietDubException.InvalidUrl(
                        "Liên kết này không phải trang video được hỗ trợ. Hãy kiểm tra lại đường dẫn."
                    )
                else ->
                    throw VietDubException.ExtractorFailed(
                        "Không lấy được thông tin video từ liên kết này. Video có thể yêu cầu đăng nhập, ở chế độ riêng tư hoặc bị chặn vùng.",
                        e
                    )
            }
        } finally {
            activeProcessId.compareAndSet(processId, null)
        }
    }

    private fun downloadDirectTrack(url: String?, headers: Map<String, String>): List<SubtitleCue> {
        if (url.isNullOrBlank()) return emptyList()
        val reqBuilder = Request.Builder().url(url).get()
        headers.forEach { (k, v) ->
            if (!k.equals("Accept-Encoding", ignoreCase = true)) {
                reqBuilder.header(k, v)
            }
        }
        val call = httpClient.newCall(reqBuilder.build())
        activeHttpCall.set(call)
        return try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val text = resp.body?.string().orEmpty()
                if (text.isBlank()) emptyList() else SrtVttParser.parseSubtitleContent(text)
            }
        } catch (e: IOException) {
            if (call.isCanceled()) throw CancellationException("Đã hủy tải phụ đề.", e)
            emptyList()
        } catch (_: Exception) {
            emptyList()
        } finally {
            activeHttpCall.compareAndSet(call, null)
        }
    }

    private fun downloadSingleSubtitleViaProcess(
        url: String,
        langCode: String,
        isAuto: Boolean,
        onStatus: (String) -> Unit,
    ): List<SubtitleCue> {
        val tempDir = File(appContext.cacheDir, "ytdlp_subs/${UUID.randomUUID()}").apply { mkdirs() }
        val processId = "vd_sub_${UUID.randomUUID()}"
        activeProcessId.set(processId)
        val isYouTube = YouTubeInnerTubeExtractor.extractVideoId(url) != null
        return try {
            onStatus("Đang trích xuất tệp phụ đề ($langCode) qua yt-dlp...")
            val request = YoutubeDLRequest(url).apply {
                addOption("--skip-download")
                addOption("--no-playlist")
                if (isYouTube) addOption("--extractor-args", YT_ANTIBOT_EXTRACTOR_ARGS)
                if (isAuto) addOption("--write-auto-subs") else addOption("--write-subs")
                addOption("--sub-langs", langCode)
                addOption("--sub-format", "srt/vtt/json3/best")
                addOption("-o", "${tempDir.absolutePath}/sub.%(ext)s")
            }
            YoutubeDL.getInstance().execute(request, processId) { _, _, _ -> }
            val subFile = tempDir.listFiles()
                ?.firstOrNull { file ->
                    val ext = file.extension.lowercase()
                    ext in setOf("srt", "vtt", "json3", "ttml", "srv3", "xml")
                }
                ?: return emptyList()
            SrtVttParser.parseSubtitleContent(subFile.readText(Charsets.UTF_8))
        } catch (e: YoutubeDL.CanceledException) {
            throw CancellationException("Người dùng đã hủy.", e)
        } catch (_: Exception) {
            emptyList()
        } finally {
            activeProcessId.compareAndSet(processId, null)
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private fun extractTrackCandidates(
        subsObj: JSONObject?,
        isAuto: Boolean,
    ): List<TrackCandidate> {
        if (subsObj == null) return emptyList()
        val result = mutableListOf<TrackCandidate>()
        val keys = subsObj.keys()
        while (keys.hasNext()) {
            val lang = keys.next()
            if (lang.equals("live_chat", ignoreCase = true)) continue
            val formats = subsObj.optJSONArray(lang) ?: continue
            val bestFormat = pickBestFormatEntry(formats) ?: continue
            val trackUrl = bestFormat.optString("url").takeIf { it.isNotBlank() } ?: continue
            val trackName = bestFormat.optString("name").ifBlank { lang.uppercase() }
            result.add(
                TrackCandidate(
                    languageCode = lang,
                    displayName = if (isAuto) "$trackName (Tự động)" else trackName,
                    isAutoGenerated = isAuto,
                    url = trackUrl,
                )
            )
        }
        return result
    }

    private fun pickBestFormatEntry(formats: JSONArray): JSONObject? {
        val preferredOrder = listOf("json3", "srt", "vtt", "srv3", "ttml")
        val items = (0 until formats.length()).mapNotNull { formats.optJSONObject(it) }
        for (ext in preferredOrder) {
            items.firstOrNull { it.optString("ext").equals(ext, ignoreCase = true) }?.let { return it }
        }
        return items.firstOrNull()
    }

    private fun orderCandidatesByPriority(
        candidates: List<TrackCandidate>,
        preferredSourceLang: String?,
    ): List<TrackCandidate> {
        val pref = preferredSourceLang?.lowercase()?.takeIf { it.isNotBlank() && it != "auto" }
        val base = pref?.substringBefore("-")

        // Ưu tiên automatic_captions (bản chép lời) trước subtitles (phụ đề thủ công)
        return candidates
            .distinctBy { "${it.languageCode}_${it.isAutoGenerated}" }
            .sortedWith(
                compareBy<TrackCandidate>(
                    { candidate ->
                        if (pref != null && base != null &&
                            matchesLang(candidate.languageCode, pref, base)
                        ) 0 else 1
                    },
                    { candidate -> if (candidate.isAutoGenerated) 0 else 1 },
                    { candidate -> if (candidate.languageCode.endsWith("-orig", ignoreCase = true)) 0 else 1 },
                    { candidate -> if (candidate.languageCode.startsWith("en", ignoreCase = true)) 0 else 1 },
                )
            )
    }

    private fun matchesLang(code: String, fullPref: String, basePref: String): Boolean {
        val clean = code.lowercase().removeSuffix("-orig")
        return clean == fullPref || clean == basePref || clean.startsWith("$basePref-")
    }

    private fun parseHttpHeaders(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val map = mutableMapOf<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = obj.optString(key)
            if (value.isNotBlank()) map[key] = value
        }
        return map
    }

    private data class TrackCandidate(
        val languageCode: String,
        val displayName: String,
        val isAutoGenerated: Boolean,
        val url: String,
    )

    companion object {
        private const val MAX_FALLBACK_TRACKS = 4
        private const val YT_ANTIBOT_EXTRACTOR_ARGS = "youtube:player_client=android_vr,tv_embedded,ios"
    }
}
