package com.homelab.app.data.update

import com.homelab.app.BuildConfig
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
internal data class RepositoryUpdateManifest(
    val version: String,
    val versionCode: Long,
    val size: Long,
    val sha256: String
) {
    fun evaluate(installedVersionCode: Long, repositoryUrl: HttpUrl): GitHubUpdate {
        if (!VALID_VERSION.matches(version) || versionCode !in 1..Int.MAX_VALUE.toLong() ||
            size !in 1..MAX_APK_BYTES || !SHA256.matches(sha256)
        ) return GitHubUpdate.NoRelease
        if (versionCode <= installedVersionCode) return GitHubUpdate.UpToDate
        val downloadUrl = repositoryUrl.newBuilder()
            .addPathSegment("apk").addPathSegment(sha256).addPathSegment(APK_NAME)
            .build()
        return GitHubUpdate.Available("v$version", downloadUrl)
    }
}

sealed interface GitHubUpdate {
    data object NoRelease : GitHubUpdate
    data object UpToDate : GitHubUpdate
    data class Available(val tag: String, val downloadUrl: HttpUrl) : GitHubUpdate
}

internal fun repositoryUpdateBaseUrl(repository: String): HttpUrl =
    "https://raw.githubusercontent.com".toHttpUrl().newBuilder()
        .addPathSegments(repository)
        .addPathSegment("homelab-apks")
        .build()

@Singleton
class GitHubUpdates @Inject constructor(
    private val client: OkHttpClient,
    private val json: Json
) {
    private val repositoryUrl = repositoryUpdateBaseUrl(BuildConfig.GITHUB_UPDATE_REPOSITORY)
    private val updateClient = client.newBuilder().followRedirects(false).build()

    suspend fun check(): GitHubUpdate = withContext(Dispatchers.IO) {
        check(BuildConfig.ENABLE_UPDATE_CHECK)
        val manifestUrl = repositoryUrl.newBuilder().addPathSegment("update.json").build()
        val request = Request.Builder().url(manifestUrl)
            .header("Cache-Control", "no-cache")
            .header("User-Agent", "Homelab-Android")
            .build()
        updateClient.newCall(request).execute().use { response ->
            if (response.code == 404) return@withContext GitHubUpdate.NoRelease
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("Empty update manifest")
            val source = body.source()
            if (source.request(MAX_MANIFEST_BYTES + 1)) throw IOException("Update manifest is too large")
            json.decodeFromString<RepositoryUpdateManifest>(source.readUtf8()).evaluate(BuildConfig.VERSION_CODE.toLong(), repositoryUrl)
        }
    }
}

private const val APK_NAME = "Homelab.apk"
private const val MAX_APK_BYTES = 100L * 1024 * 1024
private const val MAX_MANIFEST_BYTES = 8L * 1024
private val VALID_VERSION = Regex("[0-9]+[.][0-9]+[.][0-9]+")
private val SHA256 = Regex("[0-9a-f]{64}")
