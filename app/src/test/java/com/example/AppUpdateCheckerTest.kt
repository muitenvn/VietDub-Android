package com.example

import com.example.data.update.AppUpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppUpdateCheckerTest {

    @Test
    fun `compare CI build numbers on same versionName`() {
        assertTrue(AppUpdateChecker.isRemoteVersionNewer("1.0", 15, "v1.0-build.16"))
        assertFalse(AppUpdateChecker.isRemoteVersionNewer("1.0", 15, "v1.0-build.15"))
        assertFalse(AppUpdateChecker.isRemoteVersionNewer("1.0", 15, "v1.0-build.14"))
    }

    @Test
    fun `compare semantic versions across minor and major releases`() {
        assertTrue(AppUpdateChecker.isRemoteVersionNewer("1.0", 99, "v1.1.0"))
        assertTrue(AppUpdateChecker.isRemoteVersionNewer("1.9.9", 5, "v2.0"))
        assertFalse(AppUpdateChecker.isRemoteVersionNewer("1.2.0", 0, "v1.1.9-build.40"))
        assertFalse(AppUpdateChecker.isRemoteVersionNewer("1.0", 0, "v1.0.0"))
    }

    @Test
    fun `local build detects published CI release tag`() {
        assertTrue(AppUpdateChecker.isRemoteVersionNewer("1.0", 0, "v1.0-build.8"))
    }

    @Test
    fun `parseReleaseJson picks VietDub apk and validates GitHub HTTPS URLs`() {
        val sampleJson = """
            {
              "tag_name": "v1.0-build.22",
              "name": "VietDub v1.0-build.22",
              "body": "Cải thiện tốc độ lồng tiếng và thêm kiểm tra cập nhật tự động.",
              "published_at": "2026-12-09T10:00:00Z",
              "html_url": "https://github.com/muitenvn/VietDub-Android/releases/tag/v1.0-build.22",
              "assets": [
                {
                  "name": "VietDub-v1.0-build.22.apk.sha256",
                  "size": 120,
                  "browser_download_url": "https://github.com/muitenvn/VietDub-Android/releases/download/v1.0-build.22/VietDub-v1.0-build.22.apk.sha256"
                },
                {
                  "name": "VietDub-v1.0-build.22.apk",
                  "size": 45088768,
                  "browser_download_url": "https://github.com/muitenvn/VietDub-Android/releases/download/v1.0-build.22/VietDub-v1.0-build.22.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdateChecker.parseReleaseJson(sampleJson)
        assertNotNull(parsed)
        assertEquals("v1.0-build.22", parsed!!.tagName)
        assertEquals("VietDub-v1.0-build.22.apk", parsed.apkFileName)
        assertEquals(45_088_768L, parsed.apkSizeBytes)
        assertEquals(
            "https://github.com/muitenvn/VietDub-Android/releases/download/v1.0-build.22/VietDub-v1.0-build.22.apk",
            parsed.apkDownloadUrl,
        )
        assertEquals("43.0 MB", AppUpdateChecker.formatFileSizeMb(parsed.apkSizeBytes))
    }

    @Test
    fun `parseReleaseJson rejects untrusted non-GitHub or non-HTTPS download URLs`() {
        val untrustedJson = """
            {
              "tag_name": "v1.1.0",
              "name": "Untrusted test",
              "html_url": "http://evil.example.com/release",
              "assets": [
                {
                  "name": "VietDub-v1.1.0.apk",
                  "size": 1024,
                  "browser_download_url": "https://evil.example.com/VietDub.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdateChecker.parseReleaseJson(untrustedJson)
        assertNotNull(parsed)
        assertNull(parsed!!.apkDownloadUrl)
        assertEquals(AppUpdateChecker.DEFAULT_RELEASES_PAGE, parsed.releasePageUrl)
        assertFalse(AppUpdateChecker.isTrustedGitHubUrl("http://github.com/muitenvn/VietDub-Android"))
        assertFalse(AppUpdateChecker.isTrustedGitHubUrl("https://evil.com/github.com/file.apk"))
        assertTrue(AppUpdateChecker.isTrustedGitHubUrl("https://objects.githubusercontent.com/some/file.apk"))
    }
}
