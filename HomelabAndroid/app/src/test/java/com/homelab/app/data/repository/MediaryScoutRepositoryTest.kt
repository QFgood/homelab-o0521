package com.homelab.app.data.repository

import com.homelab.app.data.remote.TlsClientSelector
import com.homelab.app.data.remote.NO_FALLBACK_REPLAY_HEADER
import com.homelab.app.data.remote.api.MediaryScoutApi
import com.homelab.app.data.remote.api.MediaryScoutAcquireRequest
import com.homelab.app.data.security.ServiceUrlNormalizer
import com.homelab.app.data.security.isMediaryLanAddress
import com.homelab.app.domain.model.ServiceInstance
import com.homelab.app.util.ServiceType
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class MediaryScoutRepositoryTest {
    private val instance = ServiceInstance(
        id = "test-instance",
        type = ServiceType.MEDIARY_SCOUT,
        label = "Scout",
        url = "https://scout.example.test/mediary",
        apiKey = "test-token"
    )

    @Test
    fun `dashboard decodes library progress, running tasks and notifications`() = runTest {
        val requests = ConcurrentLinkedQueue<Request>()
        val repository = repository { request ->
            requests.add(request)
            assertEquals("GET", request.method)
            assertEquals(instance.id, request.header("X-Homelab-Instance-Id"))
            when (request.url.encodedPath) {
                "/api/agent/library" -> 200 to LIBRARY_RESPONSE
                "/api/agent/activity" -> {
                    assertEquals("20", request.url.queryParameter("limit"))
                    200 to ACTIVITY_RESPONSE
                }
                else -> error("Unexpected request URL")
            }
        }

        val dashboard = repository.getDashboard(instance.id)

        assertEquals(2, requests.size)
        assertEquals(3, dashboard.entries.single().obtainedCount)
        assertEquals(listOf("S02E04"), dashboard.entries.single().missingAired)
        assertEquals("running", dashboard.activity.active.single().status)
        assertEquals("找到新资源", dashboard.activity.recent.single().title)
    }

    @Test
    fun `authentication uses bearer token and preserves the deployment prefix`() = runTest {
        val repository = repository { request ->
            assertEquals("scout.example.test", request.url.host)
            assertEquals("/mediary/api/agent/library", request.url.encodedPath)
            assertEquals("Bearer test-token", request.header("Authorization"))
            200 to """{"count":0,"items":[]}"""
        }

        repository.authenticate(instance)
    }

    @Test
    fun `LAN binding can authenticate without a bearer token`() = runTest {
        val lanInstance = instance.copy(url = "http://192.168.9.202:3004", apiKey = null, allowHttp = true)
        val repository = repository { request ->
            assertEquals("http://192.168.9.202:3004/api/agent/library", request.url.toString())
            assertEquals(null, request.header("Authorization"))
            200 to """{"items":[]}"""
        }
        repository.authenticate(lanInstance)
    }

    @Test
    fun `only a bare private IPv4 authority may use the LAN shortcut`() {
        for (url in listOf("192.168.9.202:3004", "http://10.0.0.2:3004", "https://172.31.0.1:3004/")) {
            assertEquals(url, true, isMediaryLanAddress(url))
        }
        for (url in listOf("172.32.0.1:3004", "example.test:3004", "192.168.9.202:3004/app", "https://name@192.168.9.202/")) {
            assertEquals(url, false, isMediaryLanAddress(url))
        }
    }

    @Test
    fun `disabled agent API and invalid tokens reject connection`() {
        val disabled = repository { 404 to """{"error":"not found"}""" }
        val invalid = repository { 401 to """{"error":"unauthorized"}""" }

        assertThrows(MediaryScoutApiUnavailable::class.java) {
            runTest { disabled.authenticate(instance) }
        }
        val unauthorized = assertThrows(HttpException::class.java) {
            runTest { invalid.authenticate(instance) }
        }
        assertEquals(401, unauthorized.code())
    }

    @Test
    fun `normalizes API URLs without dropping a custom reverse proxy prefix`() {
        assertEquals(
            instance.url,
            ServiceUrlNormalizer.normalizeUrl(
                "${instance.url}/api/agent/activity?limit=5",
                ServiceType.MEDIARY_SCOUT
            )
        )
    }

    @Test
    fun `single result stays read only until selected ID is submitted`() = runTest {
        val json = Json { ignoreUnknownKeys = true }
        val requests = ConcurrentLinkedQueue<Request>()
        val repository = repository { request ->
            requests.add(request)
            assertEquals(instance.id, request.header("X-Homelab-Instance-Id"))
            if (request.method == "GET") {
                assertEquals("/api/agent/search", request.url.encodedPath)
                assertEquals("同名剧集", request.url.queryParameter("query"))
                assertEquals("tv", request.url.queryParameter("type"))
                200 to """{"items":[{"tmdbId":12,"title":"同名剧集","type":"tv","year":2026,
                    "originalTitle":"Example","seasonNumbers":[1,2]}]}"""
            } else {
                assertEquals("POST", request.method)
                assertEquals("/api/agent/acquire", request.url.encodedPath)
                val buffer = Buffer()
                requireNotNull(request.body).writeTo(buffer)
                val body = buffer.readUtf8()
                val input = json.decodeFromString<MediaryScoutAcquireRequest>(body)
                assertEquals(MediaryScoutAcquireRequest(12, "tv", 2), input)
                assertEquals(false, body.contains("query"))
                200 to """{"status":"requested","message":"Queued"}"""
            }
        }
        val selected = repository.search(instance.id, "同名剧集", "tv").items.single()
        assertEquals(listOf("GET"), requests.map { it.method })
        assertEquals(listOf(1, 2), selected.seasonNumbers)
        val result = repository.acquire(
            instance.id, MediaryScoutAcquireRequest(selected.tmdbId, selected.type, 2)
        )
        assertEquals("requested", result.status)
        assertEquals(listOf("GET", "POST"), requests.map { it.method })
    }

    @Test
    fun `AniList uses its own search source and reserves by AniList identity`() = runTest {
        val requests = ConcurrentLinkedQueue<Request>()
        val repository = repository { request ->
            requests.add(request)
            if (request.method == "GET") {
                assertEquals("anilist", request.url.queryParameter("source"))
                assertEquals(null, request.url.queryParameter("type"))
                200 to """{"source":"anilist","items":[{"anilistId":42,"title":"Anime","type":"anime",
                    "posterUrl":"https://example.test/poster.jpg","episodeCount":12,"reserve":true}]}"""
            } else {
                val buffer = Buffer()
                requireNotNull(request.body).writeTo(buffer)
                assertEquals("""{"anilistId":42,"reserve":true}""", buffer.readUtf8())
                200 to """{"status":"reserved","message":"Reserved"}"""
            }
        }
        val title = repository.search(instance.id, "Anime", null, "anilist").items.single()
        assertEquals(listOf("GET"), requests.map { it.method })
        assertEquals("anilist:42", title.selectionKey)
        assertEquals(12, title.episodeCount)
        assertEquals("reserved", repository.acquire(instance.id,
            MediaryScoutAcquireRequest(anilistId = title.anilistId, reserve = title.reserve)).status)
        assertEquals(listOf("GET", "POST"), requests.map { it.method })
    }

    @Test
    fun `server ignoring AniList source is reported as outdated`() = runTest {
        val oldServer = repository { 200 to """{"items":[{"tmdbId":42,"title":"Wrong source","type":"tv"}]}""" }
        val error = runCatching { oldServer.search(instance.id, "Anime", null, "anilist") }.exceptionOrNull()
        assertEquals(MediaryScoutSearchUnavailable::class.java, error?.javaClass)
    }

    @Test
    fun `older server missing search returns update error without submitting a task`() = runTest {
        val requests = ConcurrentLinkedQueue<Request>()
        val oldServer = repository { request ->
            requests.add(request)
            404 to """{"error":"not found"}"""
        }
        val failure = runCatching { oldServer.search(instance.id, "Example", null) }.exceptionOrNull()
        assertEquals(MediaryScoutSearchUnavailable::class.java, failure?.javaClass)
        assertEquals(listOf("GET"), requests.map { it.method })
    }

    @Test
    fun `patrol posts to the selected instance without fallback replay`() = runTest {
        val requests = ConcurrentLinkedQueue<Request>()
        val repository = repository { request ->
            requests.add(request)
            assertEquals("POST", request.method)
            assertEquals(instance.id, request.header("X-Homelab-Instance-Id"))
            assertEquals("/api/agent/patrol", request.url.encodedPath)
            assertEquals("true", request.header(NO_FALLBACK_REPLAY_HEADER))
            200 to """{"status":"queued"}"""
        }

        repository.runPatrol(instance.id)
        assertEquals(1, requests.size)
    }

    private fun repository(respond: (Request) -> Pair<Int, String>): MediaryScoutRepository {
        val jsonType = "application/json".toMediaType()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (code, body) = respond(request)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Test response")
                .body(body.toResponseBody(jsonType))
                .build()
        }.build()
        val json = Json { ignoreUnknownKeys = true }
        val retrofit = Retrofit.Builder()
            .baseUrl("https://placeholder.local/")
            .client(client)
            .addConverterFactory(json.asConverterFactory(jsonType))
            .build()
        val tlsClientSelector = mockk<TlsClientSelector>()
        every { tlsClientSelector.clientForInstance(any()) } returns client

        return MediaryScoutRepository(retrofit.create(MediaryScoutApi::class.java), retrofit, tlsClientSelector)
    }

    private companion object {
        val LIBRARY_RESPONSE = """
            {"count":1,"items":[{"title":"Example","tmdbId":null,"source":"anilist","anilistId":123,
             "type":"anime","year":2026,"seasonNumber":2,"status":"active","totalEpisodes":12,
             "obtainedCount":3,"missingAired":["S02E04"],"connectedStorageId":null}]}
        """.trimIndent()
        val ACTIVITY_RESPONSE = """
            {"active":[{"workflowRunId":"run","title":"Example","kind":"type3_monitor","status":"running",
             "seasonNumber":2,"startedAt":"2026-11-25T01:00:00.000Z","connectedStorageId":null}],
             "recent":[{"id":"notice","kind":"resource_found","title":"找到新资源","body":"S02E03",
             "createdAt":"2026-11-25T01:01:00.000Z"}]}
        """.trimIndent()
    }
}
