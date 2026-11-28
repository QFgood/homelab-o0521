package com.homelab.app.data.update

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubUpdatesTest {
    private val digest = "a".repeat(64)
    private val manifest = RepositoryUpdateManifest("1.6.10", 47, 12000, digest)

    @Test
    fun `selects an APK with a higher Android version code`() {
        val parsed = Json.decodeFromString<RepositoryUpdateManifest>(
            """{"version":"1.6.10","versionCode":47,"size":12000,"sha256":"$digest"}"""
        )
        assertEquals(GitHubUpdate.Available("v1.6.10", 47, 12000, digest), parsed.evaluate(46))
        assertEquals(GitHubUpdate.UpToDate, parsed.evaluate(47))
        assertEquals(GitHubUpdate.UpToDate, parsed.evaluate(48))
    }

    @Test
    fun `rejects invalid versions and APK metadata`() {
        assertEquals(GitHubUpdate.NoRelease, manifest.copy(version = "../1.6.10").evaluate(46))
        assertEquals(GitHubUpdate.NoRelease, manifest.copy(versionCode = Long.MAX_VALUE).evaluate(46))
        assertEquals(GitHubUpdate.NoRelease, manifest.copy(size = Long.MAX_VALUE).evaluate(46))
        assertEquals(GitHubUpdate.NoRelease, manifest.copy(sha256 = "../Homelab.apk").evaluate(46))
    }
}
