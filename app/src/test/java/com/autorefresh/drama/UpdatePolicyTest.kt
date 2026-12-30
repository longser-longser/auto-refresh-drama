package com.autorefresh.drama

import com.autorefresh.drama.update.AppReleaseInfo
import com.autorefresh.drama.update.UpdatePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {

    @Test
    fun parsesWrappedServerJsonAndHandlesNullLatest() {
        assertNull(UpdatePolicy.parseAnyReleaseJson("""{"latest": null}"""))
        val raw = """
            {
              "latest": {
                "version_code": 3,
                "version_name": "1.2.0",
                "changelog": "优化上滑稳定性",
                "download_url": "https://example.com/app.apk",
                "force_update": false
              }
            }
        """.trimIndent()
        val rel = UpdatePolicy.parseAnyReleaseJson(raw)
        assertNotNull(rel)
        assertEquals(3, rel!!.versionCode)
        assertEquals("1.2.0", rel.versionName)
        assertFalse(rel.forceUpdate)
    }

    @Test
    fun parsesFlatStaticLatestJson() {
        val raw = """
            {
              "version_code": 4,
              "version_name": "v1.3.0",
              "changelog": "新增功能",
              "download_url": "https://example.com/v1.3.0.apk",
              "force_update": true
            }
        """.trimIndent()
        val rel = UpdatePolicy.parseAnyReleaseJson(raw)
        assertNotNull(rel)
        assertEquals(4, rel!!.versionCode)
        assertEquals("1.3.0", rel.versionName)
        assertTrue(rel.forceUpdate)
    }

    @Test
    fun parsesGitHubAndGiteeReleaseJsonWithApkAssetAndHtmlFallback() {
        val withApk = """
            {
              "tag_name": "v1.10.0",
              "body": "修复若干问题\n[FORCE_UPDATE]",
              "html_url": "https://github.com/u/r/releases/tag/v1.10.0",
              "assets": [
                {"name": "notes.txt", "browser_download_url": "https://github.com/u/r/notes.txt"},
                {"name": "app-debug.apk", "browser_download_url": "https://github.com/u/r/app-debug.apk"}
              ]
            }
        """.trimIndent()
        val r1 = UpdatePolicy.parseAnyReleaseJson(withApk)
        assertNotNull(r1)
        assertEquals("1.10.0", r1!!.versionName)
        assertEquals("https://github.com/u/r/app-debug.apk", r1.downloadUrl)
        assertTrue(r1.forceUpdate)
        assertFalse(r1.changelog.contains("FORCE_UPDATE"))

        val htmlOnly = """
            {
              "tag_name": "v1.2.0",
              "body": "Gitee 更新说明",
              "html_url": "https://gitee.com/u/r/releases/tag/v1.2.0",
              "assets": []
            }
        """.trimIndent()
        val r2 = UpdatePolicy.parseAnyReleaseJson(htmlOnly)
        assertNotNull(r2)
        assertEquals("https://gitee.com/u/r/releases/tag/v1.2.0", r2!!.downloadUrl)
    }

    @Test
    fun comparesSemVerAndBuildsOrderedFailoverUrls() {
        assertTrue(UpdatePolicy.compareSemVer("1.10.0", "1.2.0") > 0)
        assertEquals(0, UpdatePolicy.compareSemVer("v1.1.0", "1.1.0"))
        assertTrue(UpdatePolicy.compareSemVer("1.0.9", "1.1.0") < 0)

        val urls = UpdatePolicy.buildCandidateUrls(
            telemetryServerUrl = "https://srv.example.com",
            updateManifestUrl = "https://cdn.example.com/latest.json",
            giteeRepo = "user/repo",
            githubRepo = "user/repo"
        )
        assertEquals(
            listOf(
                "https://srv.example.com/api/v1/app-version/latest",
                "https://cdn.example.com/latest.json",
                "https://gitee.com/api/v5/repos/user/repo/releases/latest",
                "https://api.github.com/repos/user/repo/releases/latest"
            ),
            urls
        )

        val skipSupabase = UpdatePolicy.buildCandidateUrls(
            telemetryServerUrl = "https://demo123.supabase.co",
            updateManifestUrl = "",
            giteeRepo = "",
            githubRepo = "user/repo"
        )
        assertEquals(listOf("https://api.github.com/repos/user/repo/releases/latest"), skipSupabase)
    }

    @Test
    fun evaluatesNotificationRulesCorrectly() {
        val rel = AppReleaseInfo(0, "1.2.0", "new", "https://example.com/app.apk", false)
        assertTrue(UpdatePolicy.shouldNotifyUpdate(2, rel, ignoredVersionKey = "", currentVersionName = "1.1.0"))
        assertFalse(UpdatePolicy.shouldNotifyUpdate(2, rel, ignoredVersionKey = "", currentVersionName = "1.2.0"))
        assertFalse(UpdatePolicy.shouldNotifyUpdate(2, rel, ignoredVersionKey = rel.versionKey, currentVersionName = "1.1.0"))
        assertTrue(UpdatePolicy.shouldNotifyUpdate(2, rel, ignoredVersionKey = rel.versionKey, currentVersionName = "1.1.0", manualCheck = true))
        assertTrue(UpdatePolicy.isSafeDownloadUrl("https://example.com/a.apk"))
        assertFalse(UpdatePolicy.isSafeDownloadUrl("javascript:alert(1)"))
    }
}
