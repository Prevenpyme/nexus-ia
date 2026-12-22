package com.nexusia.mobile

import com.nexusia.mobile.data.network.GithubReleaseUpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GithubReleaseUpdateCheckerTest {

    @Test
    fun ignoresReleaseWhenApkAssetMatchesCurrentVersionEvenIfTagIsNewer() {
        val json = """
            {
              "tag_name": "v1.4.0",
              "html_url": "https://github.com/Prevenpyme/nexus-ia/releases/tag/v1.4.0",
              "body": "Windows update only",
              "assets": [
                {
                  "name": "nexus-ia-mobile-v1.3.2-release.apk",
                  "browser_download_url": "https://github.com/Prevenpyme/nexus-ia/releases/download/v1.4.0/nexus-ia-mobile-v1.3.2-release.apk"
                },
                {
                  "name": "NexusIA-Setup-v1.4.0-Windows.exe",
                  "browser_download_url": "https://github.com/Prevenpyme/nexus-ia/releases/download/v1.4.0/NexusIA-Setup-v1.4.0-Windows.exe"
                }
              ]
            }
        """.trimIndent()

        val result = GithubReleaseUpdateChecker.resolveUpdateFromReleaseJson(json, "1.3.2")
        assertNull(result)
    }

    @Test
    fun returnsUpdateWhenApkAssetIsNewerThanCurrentVersion() {
        val json = """
            {
              "tag_name": "v1.4.0",
              "html_url": "https://github.com/Prevenpyme/nexus-ia/releases/tag/v1.4.0",
              "body": "Android + Windows v1.4.0",
              "assets": [
                {
                  "name": "nexus-ia-mobile-v1.4.0-release.apk",
                  "browser_download_url": "https://github.com/Prevenpyme/nexus-ia/releases/download/v1.4.0/nexus-ia-mobile-v1.4.0-release.apk"
                }
              ]
            }
        """.trimIndent()

        val result = GithubReleaseUpdateChecker.resolveUpdateFromReleaseJson(json, "1.3.2")
        assertEquals("1.4.0", result?.latestVersion)
        assertEquals(
            "https://github.com/Prevenpyme/nexus-ia/releases/download/v1.4.0/nexus-ia-mobile-v1.4.0-release.apk",
            result?.downloadUrl,
        )
    }

    @Test
    fun returnsNullWhenReleaseHasNoApkAsset() {
        val json = """
            {
              "tag_name": "v1.5.0",
              "html_url": "https://github.com/Prevenpyme/nexus-ia/releases/tag/v1.5.0",
              "body": "Windows only",
              "assets": [
                {
                  "name": "NexusIA-Setup-v1.5.0-Windows.exe",
                  "browser_download_url": "https://github.com/Prevenpyme/nexus-ia/releases/download/v1.5.0/NexusIA-Setup-v1.5.0-Windows.exe"
                }
              ]
            }
        """.trimIndent()

        val result = GithubReleaseUpdateChecker.resolveUpdateFromReleaseJson(json, "1.4.0")
        assertNull(result)
    }
}
