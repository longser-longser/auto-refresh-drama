package com.autorefresh.drama.update

import org.json.JSONObject

data class AppReleaseInfo(
    val versionCode: Int,
    val versionName: String,
    val changelog: String,
    val downloadUrl: String,
    val forceUpdate: Boolean
) {
    /** Stable key used for "Ignore this version" across both versionCode and tag-based releases. */
    val versionKey: String
        get() = "$versionCode:${versionName.trim().removePrefix("v").removePrefix("V")}"
}

/**
 * Pure Kotlin update policy helpers (100% JVM unit-testable).
 * Supports 4 release formats seamlessly:
 * 1. Wrapped self-hosted server JSON: {"latest": {"version_code": ..., "version_name": ..., ...}}
 * 2. Flat static manifest latest.json: {"version_code": ..., "version_name": ..., ...}
 * 3. GitHub Releases API JSON: {"tag_name": "v1.2.0", "body": "...", "assets": [{"browser_download_url": "..."}]}
 * 4. Gitee Releases API JSON:  {"tag_name": "v1.2.0", "body": "...", "assets": [{"browser_download_url": "..."}]}
 */
object UpdatePolicy {

    fun parseReleaseResponse(rawJson: String): AppReleaseInfo? = parseAnyReleaseJson(rawJson)

    fun parseAnyReleaseJson(rawJson: String): AppReleaseInfo? {
        return runCatching {
            val root = JSONObject(rawJson)
            // Case 1: Wrapped server format {"latest": {...}}
            if (root.has("latest")) {
                if (root.isNull("latest")) return null
                return parseManifestObject(root.getJSONObject("latest"))
            }
            // Case 2: Flat static latest.json
            if (root.has("version_name") && root.has("download_url")) {
                return parseManifestObject(root)
            }
            // Case 3 & 4: GitHub / Gitee Releases API format
            if (root.has("tag_name")) {
                return parseGitReleaseObject(root)
            }
            null
        }.getOrNull()
    }

    private fun parseManifestObject(obj: JSONObject): AppReleaseInfo? {
        val code = obj.optInt("version_code", 0)
        val name = obj.optString("version_name").trim().removePrefix("v").removePrefix("V")
        val url = obj.optString("download_url").trim()
        if (name.isEmpty() || url.isEmpty()) return null
        return AppReleaseInfo(
            versionCode = code.coerceAtLeast(0),
            versionName = name,
            changelog = obj.optString("changelog").trim(),
            downloadUrl = url,
            forceUpdate = obj.optBoolean("force_update", false)
        )
    }

    private fun parseGitReleaseObject(obj: JSONObject): AppReleaseInfo? {
        val rawTag = obj.optString("tag_name").trim()
        val name = rawTag.removePrefix("v").removePrefix("V").trim()
        if (name.isEmpty()) return null

        var apkUrl = ""
        val assets = obj.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val dl = a.optString("browser_download_url").trim()
                val fileName = a.optString("name").trim().lowercase()
                if (dl.isNotEmpty() && (dl.lowercase().endsWith(".apk") || fileName.endsWith(".apk"))) {
                    apkUrl = dl
                    break
                }
            }
        }
        val finalUrl = apkUrl.ifBlank { obj.optString("html_url").trim() }
        if (finalUrl.isEmpty()) return null

        val body = obj.optString("body").trim()
        val force = body.contains("[FORCE_UPDATE]", ignoreCase = true)
        val cleanBody = body.replace("[FORCE_UPDATE]", "", ignoreCase = true).trim()

        return AppReleaseInfo(
            versionCode = 0,
            versionName = name,
            changelog = cleanBody,
            downloadUrl = finalUrl,
            forceUpdate = force
        )
    }

    /** Compares semantic versions like "1.10.0" vs "v1.2.0-beta". Returns >0 if a > b. */
    fun compareSemVer(a: String, b: String): Int {
        val pa = extractVersionParts(a)
        val pb = extractVersionParts(b)
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = if (i < pa.size) pa[i] else 0
            val vb = if (i < pb.size) pb[i] else 0
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    private fun extractVersionParts(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")
        return cleaned.split(".").mapNotNull { seg ->
            Regex("""^\d+""").find(seg.trim())?.value?.toIntOrNull()
        }
    }

    fun shouldNotifyUpdate(
        currentVersionCode: Int,
        release: AppReleaseInfo,
        ignoredVersionKey: String,
        currentVersionName: String = "",
        manualCheck: Boolean = false
    ): Boolean {
        val isNewerByCode = release.versionCode > 0 && release.versionCode > currentVersionCode
        val isNewerByName = currentVersionName.isNotBlank() && compareSemVer(release.versionName, currentVersionName) > 0
        if (!isNewerByCode && !isNewerByName) return false
        if (manualCheck || release.forceUpdate) return true
        return release.versionKey != ignoredVersionKey
    }

    /** Builds ordered deduplicated failover URL list for zero-server or self-hosted update checks. */
    fun buildCandidateUrls(
        telemetryServerUrl: String,
        updateManifestUrl: String,
        giteeRepo: String,
        githubRepo: String
    ): List<String> {
        val urls = linkedSetOf<String>()
        val srv = telemetryServerUrl.trim().trimEnd('/')
        val srvLower = srv.lowercase()
        val isSupabase = srvLower.contains(".supabase.co") || srvLower.endsWith("/rest/v1")
        if (srv.isNotEmpty() && !isSupabase) {
            urls.add(if (srv.endsWith("/api/v1/app-version/latest")) srv else "$srv/api/v1/app-version/latest")
        }
        val manifest = updateManifestUrl.trim()
        if (manifest.isNotEmpty()) {
            urls.add(manifest)
        }
        val gitee = giteeRepo.trim().trim('/')
        if (gitee.contains("/")) {
            urls.add("https://gitee.com/api/v5/repos/$gitee/releases/latest")
        }
        val github = githubRepo.trim().trim('/')
        if (github.contains("/")) {
            urls.add("https://api.github.com/repos/$github/releases/latest")
        }
        return urls.toList()
    }

    fun isSafeDownloadUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.startsWith("https://") || lower.startsWith("http://")
    }
}
