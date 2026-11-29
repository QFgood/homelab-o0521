package com.homelab.app.data.update

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubUpdatesTest {
    private val repo = repositoryUpdateBaseUrl("QFgood/homelab-o0521")
    private val digest = "a".repeat(64)
    private val manifest = RepositoryUpdateManifest("1.6.10", 47, 12000, digest)

    @Test
    fun `selects an APK with a higher Android version code`() {
        val parsed = Json.decodeFromString<RepositoryUpdateManifest>(
            """{"version":"1.6.10","versionCode":47,"size":12000,"sha256":"$digest"}"""
        )
        val update = parsed.evaluate(46, repo) as GitHubUpdate.Available
        assertEquals("v1.6.10", update.tag)
        assertEquals(
            "https://raw.githubusercontent.com/QFgood/homelab-o0521/homelab-apks/apk/$digest/Homelab.apk",
            update.downloadUrl.toString()
        )
        assertEquals(GitHubUpdate.UpToDate, parsed.evaluate(47, repo))
        assertEquals(GitHubUpdate.UpToDate, parsed.evaluate(48, repo))
    }

    @Test
    fun `rejects invalid versions and APK metadata`() {
        assertEquals(GitHubUpdate.NoRelease, manifest.copy(version = "../1.6.10").evaluate(46, repo))
        assertEquals(GitHubUpdate.NoRelease, manifest.copy(versionCode = Long.MAX_VALUE).evaluate(46, repo))
        assertEquals(GitHubUpdate.NoRelease, manifest.copy(size = Long.MAX_VALUE).evaluate(46, repo))
        assertEquals(GitHubUpdate.NoRelease, manifest.copy(sha256 = "../Homelab.apk").evaluate(46, repo))
    }
}
