package com.example.data.subtitle

import android.content.Context
import com.example.domain.model.VietDubException
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Khởi tạo youtubedl-android đúng 1 lần duy nhất cho toàn ứng dụng,
 * tránh giải nén lặp lại giữa luồng lấy phụ đề và luồng tải video MP4.
 */
object YoutubeDlInitializer {
    private val initMutex = Mutex()

    @Volatile
    private var initialized = false

    suspend fun ensureInitialized(
        appContext: Context,
        onStatus: (String) -> Unit = {},
    ) {
        if (initialized) return
        initMutex.withLock {
            if (initialized) return
            onStatus("Đang khởi tạo yt-dlp cục bộ trên máy (chỉ lần đầu)...")
            try {
                YoutubeDL.getInstance().init(appContext.applicationContext)
                initialized = true
            } catch (e: YoutubeDLException) {
                throw VietDubException.ExtractorFailed(
                    "Không khởi tạo được yt-dlp trên thiết bị này. Hãy thử lại hoặc dùng tệp cục bộ.",
                    e,
                )
            }
        }
    }
}
