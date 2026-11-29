package com.example.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppUpdaterTest {
  @Test
  fun versionComparator_handlesStandardAndPreReleaseTags() {
    assertTrue(AppVersionComparator.isNewerVersion("1.4.16", "v1.4.17"))
    assertTrue(AppVersionComparator.isNewerVersion("1.4.16", "1.5.0"))
    assertTrue(AppVersionComparator.isNewerVersion("1.4.16", "2.0.0"))
    assertFalse(AppVersionComparator.isNewerVersion("1.4.16", "v1.4.16"))
    assertFalse(AppVersionComparator.isNewerVersion("1.4.16", "v1.4.15"))
    assertFalse(AppVersionComparator.isNewerVersion("1.4.16", "v1.4.16-rc1"))
    assertTrue(AppVersionComparator.isNewerVersion("1.4.16-rc1", "v1.4.16"))
  }

  @Test
  fun allowlist_rejectsHttpAndUntrustedHosts() {
    assertTrue(isAllowedGitHubHttpsUrl("https://api.github.com/repos/rajibulislam1928/food-expenses-ai-studio-v146/releases/latest"))
    assertTrue(isAllowedGitHubHttpsUrl("https://github.com/rajibulislam1928/food-expenses-ai-studio-v146/releases/download/v1.4.17/app.apk"))
    assertTrue(isAllowedGitHubHttpsUrl("https://objects.githubusercontent.com/github-production-release-asset/app.apk"))
    assertFalse(isAllowedGitHubHttpsUrl("http://github.com/evil.apk"))
    assertFalse(isAllowedGitHubHttpsUrl("https://evil.example.com/app.apk"))
    assertFalse(isAllowedGitHubHttpsUrl("file:///sdcard/app.apk"))
  }

  @Test
  fun parseGitHubReleaseJson_extractsApkAndRejectsDraftOrBadUrl() {
    val json =
      """
      {
        "tag_name": "v1.4.17",
        "draft": false,
        "html_url": "https://github.com/rajibulislam1928/food-expenses-ai-studio-v146/releases/tag/v1.4.17",
        "body": "Liquid glass UI and profile page",
        "published_at": "2026-11-29T12:00:00Z",
        "assets": [
          {
            "name": "mess-expense-v1.4.17-release.apk",
            "size": 18245000,
            "browser_download_url": "https://github.com/rajibulislam1928/food-expenses-ai-studio-v146/releases/download/v1.4.17/mess-expense-v1.4.17-release.apk"
          }
        ]
      }
      """.trimIndent()

    val parsed = parseGitHubReleaseJson(json)
    assertNotNull(parsed)
    assertEquals("v1.4.17", parsed?.tagName)
    assertEquals("1.4.17", parsed?.versionName)
    assertEquals("mess-expense-v1.4.17-release.apk", parsed?.apkAssetName)
    assertEquals(18245000L, parsed?.apkSizeBytes)

    val draftJson = """{"tag_name":"v1.4.17","draft":true,"assets":[]}"""
    assertNull(parseGitHubReleaseJson(draftJson))

    val maliciousAssetJson =
      """
      {
        "tag_name": "v1.4.17",
        "draft": false,
        "html_url": "https://evil.example.com/phish",
        "assets": [
          {
            "name": "evil.apk",
            "size": 1000,
            "browser_download_url": "https://evil.example.com/evil.apk"
          }
        ]
      }
      """.trimIndent()
    val safeParsed = parseGitHubReleaseJson(maliciousAssetJson)
    assertNotNull(safeParsed)
    assertEquals(GITHUB_LATEST_RELEASE_PAGE, safeParsed?.htmlUrl)
    assertNull(safeParsed?.apkDownloadUrl)
  }

  @Test
  fun sanitizeApkFileName_preventsPathTraversal() {
    assertEquals(".._.._app.apk", sanitizeApkFileName("../../app.apk", "v1.4.17"))
    assertEquals("app-update-v1.4.17.apk", sanitizeApkFileName(null, "v1.4.17"))
  }
}
