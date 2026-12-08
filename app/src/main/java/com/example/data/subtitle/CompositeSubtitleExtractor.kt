package com.example.data.subtitle

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.domain.model.ExtractedSubtitles
import com.example.domain.model.VietDubException
import com.example.domain.provider.SubtitleExtractor
import kotlinx.coroutines.CancellationException

/**
 * Bộ điều phối trích xuất phụ đề:
 * - Kiểm tra kết nối mạng thiết bị và chuẩn hóa đường dẫn
 * - YouTube: ưu tiên InnerTube trực tiếp (nhanh, nhẹ), tự động dự phòng sang yt-dlp cục bộ
 * - Mạng xã hội khác (TikTok, Facebook, Instagram, Vimeo, ...): dùng yt-dlp cục bộ
 */
class CompositeSubtitleExtractor(
    private val appContext: Context,
    private val innerTubeExtractor: YouTubeInnerTubeExtractor,
    private val youtubeDlExtractor: YoutubeDlSubtitleExtractor,
    private val preferYoutubeDlForYouTubeProvider: () -> Boolean = { false },
) : SubtitleExtractor {

    override val id: String = "composite_on_device"
    override val displayName: String = "YouTube InnerTube + yt-dlp cục bộ"

    override fun canHandle(url: String): Boolean {
        val extracted = YouTubeInnerTubeExtractor.extractFirstUrl(url) ?: return false
        return extracted.startsWith("http://", ignoreCase = true) ||
            extracted.startsWith("https://", ignoreCase = true)
    }

    override fun cancelActive() {
        innerTubeExtractor.cancelActive()
        youtubeDlExtractor.cancelActive()
    }

    override suspend fun extract(
        url: String,
        preferredSourceLang: String?,
        onStatus: (String) -> Unit,
    ): ExtractedSubtitles {
        val cleanUrl = YouTubeInnerTubeExtractor.extractFirstUrl(url)
            ?: throw VietDubException.InvalidUrl(
                "Liên kết chưa hợp lệ. Hãy dán đường dẫn bắt đầu bằng https:// từ YouTube, TikTok hoặc mạng xã hội."
            )

        if (!isNetworkConnected()) {
            throw VietDubException.NoNetwork(
                "Điện thoại chưa có kết nối mạng. Hãy bật Wi-Fi hoặc 4G rồi thử lại."
            )
        }

        val isYouTube = innerTubeExtractor.canHandle(cleanUrl)
        val preferYtDlp = preferYoutubeDlForYouTubeProvider()

        if (isYouTube && !preferYtDlp) {
            return try {
                innerTubeExtractor.extract(cleanUrl, preferredSourceLang, onStatus)
            } catch (e: CancellationException) {
                throw e
            } catch (e: VietDubException.NoNetwork) {
                throw e
            } catch (primaryError: VietDubException) {
                onStatus("InnerTube chưa lấy được phụ đề/bản chép lời, đang thử dự phòng bằng yt-dlp cục bộ...")
                try {
                    youtubeDlExtractor.extract(cleanUrl, preferredSourceLang, onStatus)
                } catch (e: CancellationException) {
                    throw e
                } catch (fallbackError: VietDubException.NoSubtitlesAvailable) {
                    throw fallbackError
                } catch (_: Exception) {
                    throw primaryError
                }
            }
        }

        return youtubeDlExtractor.extract(cleanUrl, preferredSourceLang, onStatus)
    }

    private fun isNetworkConnected(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
