package com.qirtas.scanner.update

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app update check (v1, user-approved — explicit request overrides
 * the feature freeze).
 *
 * Design, as approved:
 * - Manual "Check for updates" in Settings + an optional auto-check
 *   toggle, default OFF — the app stays provably offline by default.
 * - The check reads ONLY the GitHub Releases endpoint for
 *   mohamdy74/qirtas (fallback qirtas-scanner) and compares the latest
 *   tag with the installed version. It NEVER uploads any document or
 *   data; no account, no analytics, no push notifications, no
 *   background phoning-home (auto-check runs once per cold start, only
 *   when the user enabled it).
 * - When an update exists, the UI shows a dismissible notice with the
 *   version number and a Download button that opens the release page
 *   in the browser (sideload install, same as Downforce).
 * - INTERNET permission exists for this and only this — see the
 *   manifest comment and the in-app privacy note in Settings.
 *
 * This file is deliberately free of Android UI imports (only
 * android.content.Context for the prefs): the check + version compare
 * are pure JVM logic, unit-tested in UpdateCheckTest, and the live
 * GitHub fetch is verified against a real release tag (see the test's
 * live case, gated behind QIRTAS_LIVE_UPDATE_TEST=1).
 */
object UpdateChecker {

    const val OWNER = "mohamdy74"

    /** Primary repo, then the fallback name if the first is taken. */
    val REPOS = listOf("qirtas", "qirtas-scanner")

    data class UpdateInfo(
        /** Raw tag, e.g. "v0.2.0-52". */
        val latestTag: String,
        /** Normalized version, e.g. "0.2.0-52". */
        val latestVersion: String,
        /** Release page URL, e.g. https://github.com/mohamdy74/qirtas/releases/tag/v0.2.0-52 */
        val releaseUrl: String
    )

    sealed interface Result {
        /** A newer release exists. */
        data class Available(val info: UpdateInfo) : Result

        /** Installed version is the latest (or newer than the tag). */
        object UpToDate : Result

        /** No network, no release yet, or the repo does not exist. */
        object Failed : Result
    }

    /**
     * Checks for a newer release. Tries each repo in [repos] in order
     * (a 404 just moves to the next name); [fetcher] performs one GET
     * and returns the response body on HTTP 200, null otherwise.
     * Runs on the caller's thread — call from Dispatchers.IO.
     */
    fun check(
        currentVersion: String,
        repos: List<String> = REPOS,
        fetcher: (String) -> String? = ::fetchUrl
    ): Result {
        for (repo in repos) {
            val body = try {
                fetcher("https://api.github.com/repos/$OWNER/$repo/releases/latest")
            } catch (e: Exception) {
                null
            } ?: continue
            val info = parseLatest(body) ?: continue
            return if (isNewer(info.latestVersion, currentVersion)) Result.Available(info)
            else Result.UpToDate
        }
        return Result.Failed
    }

    /** Plain GET with short timeouts; null on any non-200 / failure. */
    fun fetchUrl(url: String): String? {
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "Qirtas-Update-Check")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            connection.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Parses a `releases/latest` response. Only two fields are read:
     * `tag_name` and the release page `html_url` (the FIRST html_url
     * in the response — the response lists the release's own URL before
     * the author's). Returns null when either is missing.
     */
    fun parseLatest(json: String): UpdateInfo? {
        val tag = Regex("\"tag_name\"\\s*:\\s*\"([^\"]+)\"").find(json)
            ?.groupValues?.get(1) ?: return null
        val url = Regex("\"html_url\"\\s*:\\s*\"([^\"]+)\"").find(json)
            ?.groupValues?.get(1) ?: return null
        return UpdateInfo(tag, tag.trimStart('v', 'V'), url)
    }

    /**
     * True when [latest] is a newer version than [current].
     * Compares dot-separated numeric parts (missing = 0); when the
     * numeric core is equal, a plain release beats a pre-release
     * suffix ("0.1.0" > "0.1.0-mvp"); two suffixed versions compare
     * numerically when both suffixes are numbers ("52" > "9"), else
     * lexically. Anything unparsable is not newer.
     */
    fun isNewer(latest: String, current: String): Boolean {
        val (latestCore, latestSuffix) = splitVersion(latest) ?: return false
        val (currentCore, currentSuffix) = splitVersion(current) ?: return false
        val size = maxOf(latestCore.size, currentCore.size)
        for (i in 0 until size) {
            val a = latestCore.getOrElse(i) { 0 }
            val b = currentCore.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        if (latestSuffix == currentSuffix) return false
        if (latestSuffix == null) return true // plain release > pre-release
        if (currentSuffix == null) return false
        // Build numbers compare numerically ("52" > "9"); anything else
        // compares lexically ("mvp" vs "beta").
        val latestNum = latestSuffix.toIntOrNull()
        val currentNum = currentSuffix.toIntOrNull()
        if (latestNum != null && currentNum != null) return latestNum > currentNum
        return latestSuffix > currentSuffix
    }

    /** "v0.2.0-52" → ([0, 2, 0], "52"); "0.1.0-mvp" → ([0, 1, 0], "mvp"). */
    private fun splitVersion(version: String): Pair<List<Int>, String?>? {
        val clean = version.trim().trimStart('v', 'V')
        if (clean.isEmpty()) return null
        val dash = clean.indexOf('-')
        val core = if (dash >= 0) clean.substring(0, dash) else clean
        val suffix = if (dash >= 0) clean.substring(dash + 1).takeIf { it.isNotEmpty() } else null
        val parts = core.split('.').map { it.toIntOrNull() ?: return null }
        if (parts.isEmpty()) return null
        return parts to suffix
    }
}

/** Auto-check preference (default OFF — offline by default). */
object UpdatePrefs {
    private const val PREFS = "update_check"
    private const val KEY_AUTO = "auto_check"

    fun isAutoCheckEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO, false)

    fun setAutoCheckEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO, enabled).apply()
    }
}
