package com.example.data.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.Locale

data class AppUpdateInfo(
    val tagName: String,
    val releaseTitle: String,
    val releaseNotes: String,
    val publishedAt: String,
    val releasePageUrl: String,
    val apkDownloadUrl: String?,
    val apkFileName: String?,
    val apkSizeBytes: Long,
) {
    val preferredOpenUrl: String
        get() = apkDownloadUrl ?: releasePageUrl
}

sealed class UpdateCheckResult {
    data class UpdateAvailable(val info: AppUpdateInfo) : UpdateCheckResult()
    data class UpToDate(val latestTag: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

internal data class ParsedAppVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val buildNumber: Int,
)

class AppUpdateChecker(
    private val httpClient: OkHttpClient,
    private val repoOwner: String = DEFAULT_REPO_OWNER,
    private val repoName: String = DEFAULT_REPO_NAME,
) {

    suspend fun checkLatestRelease(
        currentVersionName: String,
        currentBuildNumber: Int,
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val apiUrl = "https://api.github.com/repos/$repoOwner/$repoName/releases/latest"
        val request = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "VietDub-Android/$currentVersionName")
            .get()
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                val bodyString = response.body?.string().orEmpty()
                when (response.code) {
                    200 -> {
                        val info = parseReleaseJson(bodyString)
                            ?: return@withContext UpdateCheckResult.Error(
                                "Không đọc được thông tin bản phát hành từ GitHub."
                            )

                        if (isRemoteVersionNewer(currentVersionName, currentBuildNumber, info.tagName)) {
                            UpdateCheckResult.UpdateAvailable(info)
                        } else {
                            UpdateCheckResult.UpToDate(info.tagName)
                        }
                    }

                    404 -> UpdateCheckResult.Error(
                        "Kho GitHub chưa có bản phát hành (Release) công khai nào."
                    )

                    403, 429 -> UpdateCheckResult.Error(
                        "GitHub đang tạm giới hạn lượt kiểm tra. Vui lòng thử lại sau vài phút."
                    )

                    else -> UpdateCheckResult.Error(
                        "Không kiểm tra được cập nhật (mã HTTP ${response.code})."
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            UpdateCheckResult.Error(
                "Không kết nối được GitHub. Hãy kiểm tra mạng Wi-Fi/4G rồi thử lại."
            )
        } catch (_: Exception) {
            UpdateCheckResult.Error(
                "Có lỗi khi kiểm tra bản cập nhật mới."
            )
        }
    }

    companion object {
        const val DEFAULT_REPO_OWNER = "muitenvn"
        const val DEFAULT_REPO_NAME = "VietDub-Android"
        const val DEFAULT_RELEASES_PAGE = "https://github.com/muitenvn/VietDub-Android/releases/latest"

        private val TRUSTED_GITHUB_HOSTS = setOf(
            "github.com",
            "www.github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "github-releases.githubusercontent.com",
        )

        private val SEMVER_REGEX = Regex("""v?(\d+)(?:\.(\d+))?(?:\.(\d+))?""", RegexOption.IGNORE_CASE)
        private val BUILD_REGEX = Regex("""(?:build|b)[._-]?(\d+)""", RegexOption.IGNORE_CASE)

        internal fun parseVersionTag(rawTag: String): ParsedAppVersion? {
            val trimmed = rawTag.trim()
            if (trimmed.isEmpty()) return null
            val semMatch = SEMVER_REGEX.find(trimmed) ?: return null
            val major = semMatch.groupValues[1].toIntOrNull() ?: return null
            val minor = semMatch.groupValues[2].toIntOrNull() ?: 0
            val patch = semMatch.groupValues[3].toIntOrNull() ?: 0
            val build = BUILD_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            return ParsedAppVersion(major = major, minor = minor, patch = patch, buildNumber = build)
        }

        internal fun isRemoteVersionNewer(
            currentVersionName: String,
            currentBuildNumber: Int,
            remoteTagName: String,
        ): Boolean {
            val localParsed = parseVersionTag(currentVersionName) ?: ParsedAppVersion(1, 0, 0, 0)
            val effectiveLocalBuild = if (currentBuildNumber > 0) currentBuildNumber else localParsed.buildNumber
            val remoteParsed = parseVersionTag(remoteTagName) ?: return false

            if (remoteParsed.major != localParsed.major) return remoteParsed.major > localParsed.major
            if (remoteParsed.minor != localParsed.minor) return remoteParsed.minor > localParsed.minor
            if (remoteParsed.patch != localParsed.patch) return remoteParsed.patch > localParsed.patch

            if (remoteParsed.buildNumber <= 0) return false
            if (effectiveLocalBuild <= 0) {
                // Bản cài cục bộ chưa gắn số build từ GitHub Actions: báo có bản phát hành chính thức
                return true
            }
            return remoteParsed.buildNumber > effectiveLocalBuild
        }

        internal fun isTrustedGitHubUrl(rawUrl: String?): Boolean {
            val url = rawUrl?.trim().orEmpty()
            if (url.isEmpty()) return false
            return runCatching {
                val uri = URI(url)
                val scheme = uri.scheme?.lowercase(Locale.US)
                val host = uri.host?.lowercase(Locale.US)
                scheme == "https" && host != null && host in TRUSTED_GITHUB_HOSTS
            }.getOrDefault(false)
        }

        internal fun parseReleaseJson(jsonText: String): AppUpdateInfo? {
            if (jsonText.isBlank()) return null
            return runCatching {
                val root = JSONObject(jsonText)
                val tagName = root.optString("tag_name").trim()
                if (tagName.isEmpty()) return null

                val releaseTitle = root.optString("name").trim().ifEmpty { tagName }
                val releaseNotes = root.optString("body").trim()
                val publishedAt = root.optString("published_at").trim()

                val rawHtmlUrl = root.optString("html_url").trim()
                val safeReleasePageUrl = if (isTrustedGitHubUrl(rawHtmlUrl)) {
                    rawHtmlUrl
                } else {
                    DEFAULT_RELEASES_PAGE
                }

                var chosenApkUrl: String? = null
                var chosenApkName: String? = null
                var chosenApkSize = 0L

                val assets = root.optJSONArray("assets")
                if (assets != null) {
                    var fallbackApkUrl: String? = null
                    var fallbackApkName: String? = null
                    var fallbackApkSize = 0L

                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name").trim()
                        val downloadUrl = asset.optString("browser_download_url").trim()
                        val size = asset.optLong("size", 0L).coerceAtLeast(0L)
                        if (!name.endsWith(".apk", ignoreCase = true)) continue
                        if (!isTrustedGitHubUrl(downloadUrl)) continue

                        if (name.startsWith("VietDub", ignoreCase = true)) {
                            chosenApkUrl = downloadUrl
                            chosenApkName = name
                            chosenApkSize = size
                            break
                        } else if (fallbackApkUrl == null) {
                            fallbackApkUrl = downloadUrl
                            fallbackApkName = name
                            fallbackApkSize = size
                        }
                    }

                    if (chosenApkUrl == null && fallbackApkUrl != null) {
                        chosenApkUrl = fallbackApkUrl
                        chosenApkName = fallbackApkName
                        chosenApkSize = fallbackApkSize
                    }
                }

                AppUpdateInfo(
                    tagName = tagName,
                    releaseTitle = releaseTitle,
                    releaseNotes = releaseNotes,
                    publishedAt = publishedAt,
                    releasePageUrl = safeReleasePageUrl,
                    apkDownloadUrl = chosenApkUrl,
                    apkFileName = chosenApkName,
                    apkSizeBytes = chosenApkSize,
                )
            }.getOrNull()
        }

        fun formatFileSizeMb(sizeBytes: Long): String {
            if (sizeBytes <= 0L) return ""
            val mb = sizeBytes.toDouble() / (1024.0 * 1024.0)
            return String.format(Locale.US, "%.1f MB", mb)
        }

        fun formatCurrentVersionLabel(versionName: String, buildNumber: Int): String {
            return if (buildNumber > 0) {
                "v$versionName (build #$buildNumber)"
            } else {
                "v$versionName (bản cục bộ)"
            }
        }
    }
}
