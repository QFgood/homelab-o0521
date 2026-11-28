package com.homelab.app.data.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import com.homelab.app.BuildConfig
import com.homelab.app.R
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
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
import okio.ByteString.Companion.toByteString

@Serializable
internal data class RepositoryUpdateManifest(
    val version: String,
    val versionCode: Long,
    val size: Long,
    val sha256: String
) {
    fun evaluate(installedVersionCode: Long): GitHubUpdate {
        if (!VALID_VERSION.matches(version) || versionCode !in 1..Int.MAX_VALUE.toLong() ||
            size !in 1..MAX_APK_BYTES || !SHA256.matches(sha256)
        ) return GitHubUpdate.NoRelease
        if (versionCode <= installedVersionCode) return GitHubUpdate.UpToDate
        return GitHubUpdate.Available("v$version", versionCode, size, sha256)
    }
}

sealed interface GitHubUpdate {
    data object NoRelease : GitHubUpdate
    data object UpToDate : GitHubUpdate
    data class Available(val tag: String, val versionCode: Long, val size: Long, val sha256: String) : GitHubUpdate
}

class GitHubUpdateException(val messageRes: Int) : IOException()

@Singleton
class GitHubUpdates @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val client: OkHttpClient,
    private val json: Json
) {
    private val repositoryUrl = "https://raw.githubusercontent.com".toHttpUrl().newBuilder()
        .addPathSegments(BuildConfig.GITHUB_UPDATE_REPOSITORY)
        .addPathSegment("homelab-apks")
        .build()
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
            json.decodeFromString<RepositoryUpdateManifest>(source.readUtf8()).evaluate(BuildConfig.VERSION_CODE.toLong())
        }
    }

    suspend fun download(update: GitHubUpdate.Available): File = withContext(Dispatchers.IO) {
        check(BuildConfig.ENABLE_UPDATE_CHECK)
        check(update.size in 1..MAX_APK_BYTES && SHA256.matches(update.sha256))
        val url = repositoryUrl.newBuilder()
            .addPathSegment("apk").addPathSegment(update.sha256).addPathSegment(APK_NAME)
            .build()
        val directory = File(context.cacheDir, "updates")
        directory.mkdirs()
        val temporary = File.createTempFile("homelab-", ".apk", directory)
        try {
            downloadTo(url, update, temporary)
            verifyArchive(temporary, update)
            val verified = File(directory, APK_NAME)
            if (!temporary.renameTo(verified)) throw IOException("Could not save APK")
            verified
        } finally {
            temporary.delete()
        }
    }

    private fun downloadTo(url: HttpUrl, update: GitHubUpdate.Available, file: File) {
        val digest = MessageDigest.getInstance("SHA-256")
        val request = Request.Builder().url(url).build()
        updateClient.newCall(request).execute().use { response ->
            val body = response.body ?: throw IOException("Empty APK")
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            body.byteStream().use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var written = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        written += count
                        if (written > update.size) throw IOException("Unexpected APK size")
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                    if (written != update.size) throw IOException("Incomplete APK")
                }
            }
        }
        if (digest.digest().toByteString().hex() != update.sha256) throw IOException("APK checksum mismatch")
    }

    @Suppress("DEPRECATION")
    private fun verifyArchive(file: File, update: GitHubUpdate.Available) {
        val manager = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = manager.getPackageArchiveInfo(file.path, flags)
            ?: throw GitHubUpdateException(R.string.github_update_incompatible)
        val installed = manager.getPackageInfo(context.packageName, flags)
        val currentSigners = installed.apkSigners
        if (archive.packageName != context.packageName ||
            archive.apkVersion != update.versionCode ||
            archive.versionName != update.tag.removePrefix("v") ||
            archive.apkVersion <= installed.apkVersion ||
            currentSigners.isEmpty() ||
            currentSigners != archive.apkSigners
        ) {
            throw GitHubUpdateException(R.string.github_update_incompatible)
        }
    }

    @Suppress("DEPRECATION")
    private val PackageInfo.apkSigners: Set<Signature>
        get() = (if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures)
            ?.toSet().orEmpty()

    @Suppress("DEPRECATION")
    private val PackageInfo.apkVersion: Long
        get() = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
}

private const val APK_NAME = "Homelab.apk"
private const val MAX_APK_BYTES = 100L * 1024 * 1024
private const val MAX_MANIFEST_BYTES = 8L * 1024
private val VALID_VERSION = Regex("[0-9]+[.][0-9]+[.][0-9]+")
private val SHA256 = Regex("[0-9a-f]{64}")
