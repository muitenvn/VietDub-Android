package com.example.data.media

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.example.data.subtitle.YoutubeDlInitializer
import com.example.domain.model.VietDubException
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.Normalizer
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

class VideoDubbingExporter(
    private val appContext: Context,
) {
    private val activeProcessId = AtomicReference<String?>(null)

    fun cancelActive() {
        activeProcessId.getAndSet(null)?.let { pid ->
            runCatching { YoutubeDL.getInstance().destroyProcessById(pid) }
        }
    }

    fun buildSuggestedMp4FileName(title: String): String {
        val normalized = Normalizer.normalize(title, Normalizer.Form.NFD)
            .replace(Regex("""\p{InCombiningDiacriticalMarks}+"""), "")
            .replace('đ', 'd')
            .replace('Đ', 'D')
            .replace(Regex("""[^A-Za-z0-9]+"""), "_")
            .trim('_')
            .take(42)
            .ifBlank { "vietdub_video" }
        return "${normalized}_vietdub.mp4"
    }

    fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else {
                        null
                    }
                }
        }.getOrNull()
    }

    suspend fun copyLocalVideoToCache(uri: Uri, targetDir: File): File = withContext(Dispatchers.IO) {
        targetDir.mkdirs()
        val dest = File(targetDir, "local_source.mp4")
        appContext.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { output ->
                val buf = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                }
                output.flush()
            }
        } ?: throw VietDubException.FileImportError("Không mở được tệp video đã chọn từ thiết bị.")
        if (!dest.exists() || dest.length() == 0L) {
            throw VietDubException.FileImportError("Tệp video đã chọn bị trống hoặc không hợp lệ.")
        }
        dest
    }

    suspend fun downloadSourceMp4(
        url: String,
        targetDir: File,
        onProgress: (Float, String) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        YoutubeDlInitializer.ensureInitialized(appContext) { msg -> onProgress(0.02f, msg) }
        currentCoroutineContext().ensureActive()

        targetDir.mkdirs()
        val isYouTube = url.contains("youtube.com", ignoreCase = true) ||
            url.contains("youtu.be", ignoreCase = true)

        if (isYouTube) {
            val antiBotAttempt = runCatching {
                executeDownloadMp4(url, targetDir, useAntiBotClients = true, onProgress = onProgress)
            }
            antiBotAttempt.getOrNull()?.let { return@withContext it }
            val err = antiBotAttempt.exceptionOrNull()
            if (err is CancellationException) throw err
        }

        executeDownloadMp4(url, targetDir, useAntiBotClients = false, onProgress = onProgress)
    }

    /**
     * Lấy nhanh liên kết phát MP4 trực tiếp (không tải toàn bộ tệp video về máy)
     * phục vụ chế độ "Xem ngay". Nếu thất bại, tầng gọi có thể fallback về tệp cục bộ hoặc "Xuất MP4".
     */
    suspend fun resolveDirectStreamUrl(
        url: String,
        onStatus: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        YoutubeDlInitializer.ensureInitialized(appContext) { msg -> onStatus(msg) }
        currentCoroutineContext().ensureActive()

        val isYouTube = url.contains("youtube.com", ignoreCase = true) ||
            url.contains("youtu.be", ignoreCase = true)

        if (isYouTube) {
            val antiBotAttempt = runCatching {
                executeResolveStreamUrl(url, useAntiBotClients = true, onStatus = onStatus)
            }
            antiBotAttempt.getOrNull()?.let { return@withContext it }
            val err = antiBotAttempt.exceptionOrNull()
            if (err is CancellationException) throw err
        }

        executeResolveStreamUrl(url, useAntiBotClients = false, onStatus = onStatus)
    }

    private fun executeResolveStreamUrl(
        url: String,
        useAntiBotClients: Boolean,
        onStatus: (String) -> Unit,
    ): String {
        val processId = "vd_stream_${UUID.randomUUID()}"
        activeProcessId.set(processId)
        return try {
            onStatus("Đang lấy luồng video để phát ngay...")
            val request = YoutubeDLRequest(url).apply {
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--socket-timeout", "15")
                addOption("--get-url")
                if (useAntiBotClients) {
                    addOption("--extractor-args", "youtube:player_client=android_vr,tv_embedded,ios")
                }
                addOption("-f", "18/best[ext=mp4][vcodec^=avc1][acodec!=none]/best[ext=mp4][acodec!=none]/best")
            }

            val response = YoutubeDL.getInstance().execute(request, processId)
            val streamUrl = response.out
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }

            streamUrl ?: throw VietDubException.ExtractorFailed(
                "Không lấy được luồng phát trực tiếp từ liên kết này. Bạn có thể chuyển sang \"Xuất MP4\" hoặc chọn video trên máy."
            )
        } catch (e: YoutubeDL.CanceledException) {
            throw CancellationException("Đã hủy lấy luồng phát trực tiếp.", e)
        } catch (e: VietDubException) {
            throw e
        } catch (e: Exception) {
            throw VietDubException.ExtractorFailed(
                "Không phát trực tiếp được liên kết này (${e.message ?: "lỗi mạng/nền tảng"}). Bạn có thể chuyển sang \"Xuất MP4\".",
                e,
            )
        } finally {
            activeProcessId.compareAndSet(processId, null)
        }
    }

    private fun executeDownloadMp4(
        url: String,
        targetDir: File,
        useAntiBotClients: Boolean,
        onProgress: (Float, String) -> Unit,
    ): File {
        val processId = "vd_dl_${UUID.randomUUID()}"
        activeProcessId.set(processId)
        val outTemplate = "${targetDir.absolutePath}/source_video.%(ext)s"

        return try {
            onProgress(0.05f, "Đang tải video MP4 nguồn về máy để ghép lồng tiếng...")
            val request = YoutubeDLRequest(url).apply {
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--socket-timeout", "20")
                addOption("--concurrent-fragments", "4")
                addOption("--retries", "2")
                if (useAntiBotClients) {
                    addOption("--extractor-args", "youtube:player_client=android_vr,tv_embedded,ios")
                }
                addOption("-f", "best[ext=mp4][vcodec^=avc1]/best[ext=mp4]/18/best")
                addOption("-o", outTemplate)
            }

            YoutubeDL.getInstance().execute(request, processId) { progress, _, _ ->
                if (progress >= 0f) {
                    val frac = (progress / 100f).coerceIn(0f, 1f)
                    onProgress(frac, "Đang tải video nguồn: ${progress.toInt()}%...")
                }
            }

            targetDir.listFiles()
                ?.filter { it.isFile && it.length() > 0L }
                ?.maxByOrNull { it.length() }
                ?: throw VietDubException.ExtractorFailed(
                    "Không tải được luồng video MP4 từ liên kết này. Bạn có thể bấm \"Chọn video từ máy (.mp4)\" để ghép trực tiếp."
                )
        } catch (e: YoutubeDL.CanceledException) {
            throw CancellationException("Đã hủy tải video nguồn.", e)
        } catch (e: VietDubException) {
            throw e
        } catch (e: Exception) {
            throw VietDubException.ExtractorFailed(
                "Không tải được video nguồn (${e.message ?: "lỗi mạng/nền tảng"}). Bạn có thể tải video sẵn về máy rồi bấm \"Chọn video từ máy (.mp4)\".",
                e,
            )
        } finally {
            activeProcessId.compareAndSet(processId, null)
        }
    }

    suspend fun saveMp4ToSafUri(sourceMp4: File, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            appContext.contentResolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceMp4).use { input ->
                    val buf = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                    }
                }
                out.flush()
            } ?: throw IOException("Không mở được vị trí lưu tệp MP4 đã chọn.")
            queryDisplayName(uri) ?: sourceMp4.name
        }
    }

    suspend fun saveMp4DirectlyToMovies(sourceMp4: File, title: String): Result<String>? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return@withContext null
        }

        runCatching {
            val fileName = buildSuggestedMp4FileName(title)
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/VietDub")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }

            val resolver = appContext.contentResolver
            val itemUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Không tạo được tệp mới trong Movies/VietDub.")

            try {
                resolver.openOutputStream(itemUri)?.use { out ->
                    FileInputStream(sourceMp4).use { input ->
                        val buf = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                        }
                    }
                    out.flush()
                } ?: throw IOException("Không ghi được dữ liệu vào tệp MP4.")

                val completed = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                resolver.update(itemUri, completed, null, null)
                "Movies/VietDub/$fileName"
            } catch (e: Exception) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw e
            }
        }
    }

    companion object {
        private const val COPY_BUFFER_BYTES = 131_072
    }
}
