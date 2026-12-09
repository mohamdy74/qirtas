package com.qirtas.scanner.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.Authenticator
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URI
import java.net.URL

class UpdateCheckTest {

    @Test
    fun `newer major-minor-patch wins`() {
        assertTrue(UpdateChecker.isNewer("v0.2.0-52", "0.1.0-mvp"))
        assertTrue(UpdateChecker.isNewer("v1.0.0", "0.9.9"))
        assertFalse(UpdateChecker.isNewer("0.1.0", "0.2.0"))
        assertFalse(UpdateChecker.isNewer("0.1.0-mvp", "0.1.0-mvp"))
    }

    @Test
    fun `plain release beats same pre-release`() {
        assertTrue(UpdateChecker.isNewer("0.1.0", "0.1.0-mvp"))
        assertFalse(UpdateChecker.isNewer("0.1.0-mvp", "0.1.0"))
    }

    @Test
    fun `build numbers compare numerically`() {
        assertTrue(UpdateChecker.isNewer("0.2.0-52", "0.2.0-51"))
        assertFalse(UpdateChecker.isNewer("0.2.0-9", "0.2.0-51"))
        assertTrue(UpdateChecker.isNewer("0.2.0", "0.2.0-52"))
    }

    @Test
    fun `same release tag is not an update when the build matches`() {
        // The tag embeds the versionCode ("v0.1.0-mvp-3") while the
        // installed versionName is only "0.1.0-mvp": without the build
        // the same release was reported as an update forever.
        assertFalse(UpdateChecker.isNewer("0.1.0-mvp-3", "0.1.0-mvp", 3))
        assertTrue(UpdateChecker.isNewer("0.1.0-mvp-4", "0.1.0-mvp", 3))
        assertTrue(UpdateChecker.isNewer("0.1.0-mvp-3", "0.1.0-mvp", 2))
    }

    @Test
    fun `unparsable versions are never newer`() {
        assertFalse(UpdateChecker.isNewer("", "0.1.0-mvp"))
        assertFalse(UpdateChecker.isNewer("banana", "0.1.0-mvp"))
        assertFalse(UpdateChecker.isNewer("v0.2.0", "banana"))
    }

    @Test
    fun `parseLatest reads tag and release url`() {
        val json = """{"url":"https://api.github.com/repos/mohamdy74/qirtas/releases/1","html_url":"https://github.com/mohamdy74/qirtas/releases/tag/v0.2.0","tag_name":"v0.2.0","author":{"html_url":"https://github.com/mohamdy74"}}"""
        val info = UpdateChecker.parseLatest(json)
        assertEquals("v0.2.0", info?.latestTag)
        assertEquals("0.2.0", info?.latestVersion)
        assertEquals("https://github.com/mohamdy74/qirtas/releases/tag/v0.2.0", info?.releaseUrl)
    }

    @Test
    fun `parseLatest returns null when fields are missing`() {
        assertEquals(null, UpdateChecker.parseLatest("""{"tag_name":"v0.2.0"}"""))
        assertEquals(null, UpdateChecker.parseLatest("""{}"""))
    }

    @Test
    fun `check uses fallback repo after 404 and reports up to date`() {
        val calls = mutableListOf<String>()
        val result = UpdateChecker.check(
            currentVersion = "0.2.0",
            repos = listOf("qirtas", "qirtas-scanner"),
            fetcher = { url ->
                calls += url
                if (url.contains("/qirtas/")) null // 404 on the primary name
                else """{"tag_name":"v0.2.0","html_url":"https://github.com/mohamdy74/qirtas-scanner/releases/tag/v0.2.0"}"""
            }
        )
        assertEquals(UpdateChecker.Result.UpToDate, result)
        assertEquals(2, calls.size)
    }

    @Test
    fun `check reports available when the tag is newer`() {
        val result = UpdateChecker.check(
            currentVersion = "0.1.0-mvp",
            repos = listOf("qirtas"),
            fetcher = {
                """{"tag_name":"v0.2.0","html_url":"https://github.com/mohamdy74/qirtas/releases/tag/v0.2.0"}"""
            }
        )
        val available = result as UpdateChecker.Result.Available
        assertEquals("v0.2.0", available.info.latestTag)
    }

    @Test
    fun `check reports failed when every repo misses`() {
        val result = UpdateChecker.check(
            currentVersion = "0.1.0-mvp",
            repos = listOf("qirtas", "qirtas-scanner"),
            fetcher = { null }
        )
        assertEquals(UpdateChecker.Result.Failed, result)
    }

    /**
     * LIVE verification (gated): runs the real fetch against GitHub.
     * Run with QIRTAS_LIVE_UPDATE_TEST=1. Proves the mechanism
     * end-to-end — real `releases/latest` JSON → parse → compare.
     * Uses the Downforce repo because mohamdy74/qirtas does not exist
     * yet (that case is covered by the second live test below, which
     * expects Failed until the repo + first release are created).
     */
    @Test
    fun `live check against a real release tag`() {
        assumeTrue(System.getenv("QIRTAS_LIVE_UPDATE_TEST") == "1")
        val result = UpdateChecker.check(
            currentVersion = "0.1.0-mvp",
            repos = listOf("downforce-f1-fantasy-app"),
            fetcher = ::liveFetch
        )
        val available = result as UpdateChecker.Result.Available
        assertTrue(available.info.latestTag.startsWith("v0.2"))
        assertTrue(
            available.info.releaseUrl.startsWith(
                "https://github.com/mohamdy74/downforce-f1-fantasy-app/releases/tag/"
            )
        )
    }

    @Test
    fun `live qirtas repos do not exist yet`() {
        assumeTrue(System.getenv("QIRTAS_LIVE_UPDATE_TEST") == "1")
        val result = UpdateChecker.check(
            currentVersion = "0.1.0-mvp",
            fetcher = ::liveFetch
        )
        // Honest current state: neither mohamdy74/qirtas nor
        // mohamdy74/qirtas-scanner exists yet. When the repo + first
        // release are created, this test must be updated to expect
        // Available/UpToDate instead of Failed.
        assertEquals(UpdateChecker.Result.Failed, result)
    }

    /** Real GET through the sandbox egress proxy (test-only fetcher). */
    private fun liveFetch(url: String): String? {
        val proxyEnv = System.getenv("https_proxy") ?: return null
        val uri = URI(proxyEnv)
        val userInfo = uri.userInfo?.split(":", limit = 2) ?: return null
        val proxy = Proxy(
            Proxy.Type.HTTP,
            InetSocketAddress(uri.host, uri.port)
        )
        Authenticator.setDefault(object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication =
                PasswordAuthentication(userInfo[0], userInfo[1].toCharArray())
        })
        val connection = URL(url).openConnection(proxy) as HttpURLConnection
        return try {
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "Qirtas-Update-Check-Test")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) null
            else connection.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }
}
