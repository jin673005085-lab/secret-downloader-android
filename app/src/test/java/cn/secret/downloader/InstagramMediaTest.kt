package cn.secret.downloader

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

class InstagramMediaTest {
    private val url = "https://www.instagram.com/p/Abc_123/"
    private val photo = JSONObject("""{"id":"11","formats":[],"thumbnails":[
        {"width":50,"height":50,"url":"https://a.cdninstagram.com/small.jpg"},
        {"width":100,"height":100,"url":"https://a.cdninstagram.com/full.jpg"}]}""")
    private val video = JSONObject("""{"id":"22","webpage_url":"https://www.instagram.com/p/Abc_123/",
        "thumbnail":"https://a.cdninstagram.com/poster.jpg","formats":[{"url":"https://a.fbcdn.net/clip.mp4"}]}""")

    @Test fun retriesRateLimitOnceAndNeverEchoesDetails() {
        var attempts = 0
        var waits = 0
        val result = InstagramMedia.retryRateLimit({}, { waits++ }) {
            attempts++
            if (attempts == 1) throw IOException("HTTP Error 429: fixture-secret")
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(2, attempts)
        assertEquals(1, waits)
        attempts = 0
        val error = assertThrows(InstagramMedia.Failure::class.java) {
            InstagramMedia.retryRateLimit({}, {}) { attempts++; throw IOException("HTTP Error 429: fixture-secret") }
        }
        assertEquals(2, attempts)
        assertEquals(InstagramMedia.Reason.RATE_LIMIT, error.reason)
        assertFalse(error.message!!.contains("fixture-secret"))
        assertNull(error.cause)
        attempts = 0
        assertThrows(InstagramMedia.Failure::class.java) {
            InstagramMedia.retryRateLimit({}, {}) { attempts++; throw IOException("redirected to the login page") }
        }
        assertEquals(1, attempts)
    }

    @Test fun classifiesFailuresWithoutExposingDetailsOrEquating403WithLogin() {
        val reasons = listOf(
            UnknownHostException("fixture-secret") to InstagramMedia.Reason.DNS,
            IOException("No address associated with hostname") to InstagramMedia.Reason.DNS,
            IOException("Failed to perform, curl: (6) fixture-secret") to InstagramMedia.Reason.DNS,
            IOException("curl: (5) fixture-secret") to InstagramMedia.Reason.DNS,
            IOException("curl: (7) fixture-secret") to InstagramMedia.Reason.CONNECTION,
            IOException("curl: (28) fixture-secret") to InstagramMedia.Reason.TIMEOUT,
            IOException("curl: (60) fixture-secret") to InstagramMedia.Reason.TLS,
            IOException("nested", SocketTimeoutException("fixture-secret")) to InstagramMedia.Reason.TIMEOUT,
            IOException("redirected to the login page. You have exceeded the rate-limit for accessing posts anonymously") to InstagramMedia.Reason.ACCESS,
            IOException("HTTP Error 403") to InstagramMedia.Reason.FORBIDDEN,
            IOException("403") to InstagramMedia.Reason.FORBIDDEN,
            IOException("Instagram sent an empty media response") to InstagramMedia.Reason.EMPTY,
            IOException("unexpected https://www.instagram.com/p/id403/?q=fixture-secret") to InstagramMedia.Reason.OTHER,
        )
        for ((error, reason) in reasons) {
            val safe = InstagramMedia.failure(error)
            assertEquals(error.message, reason, safe.reason)
            assertFalse(safe.message!!.contains("fixture-secret"))
            assertFalse(safe.message!!.contains("Cookie"))
            assertNull(safe.cause)
        }
        val aria = InstagramMedia.failure(IOException("aria2c exited with code 22"), media = true,
            diagnostics = "status=403 URI=https://a.fbcdn.net/clip.mp4?oh=fixture-secret")
        assertEquals(InstagramMedia.Reason.FORBIDDEN, aria.reason)
        assertFalse(aria.message!!.contains("fixture-secret"))
        assertEquals(InstagramMedia.Reason.EXPIRED, InstagramMedia.mediaHttpFailure(403, "URL signature expired").reason)
        assertEquals(InstagramMedia.Reason.EXPIRED, InstagramMedia.mediaHttpFailure(410, "").reason)
        assertEquals(InstagramMedia.Reason.FORBIDDEN, InstagramMedia.mediaHttpFailure(403, "Forbidden").reason)
    }

    @Test fun distinguishesEmptyExtractionFromAnAccessGateAndKeepsImageOnlyPosts() {
        val gate = "WARNING: Main webpage is locked behind the login page."
        val error = assertThrows(InstagramMedia.Failure::class.java) { InstagramMedia.readSources("", gate, url) }
        assertEquals(InstagramMedia.Reason.ACCESS, error.reason)
        assertEquals("图片", InstagramMedia.readSources(photo.toString(), "There is no video in this post", url).single().kind)
    }

    @Test fun stripsCredentialsFromNestedVideoMetadata() {
        val item = JSONObject(video.toString()).put("http_headers", JSONObject().put("Cookie", "secret"))
            .put("cookies", "secret")
        item.getJSONArray("formats").getJSONObject(0).put("http_headers", JSONObject().put("Cookie", "secret"))
            .put("fragments", JSONArray().put(JSONObject().put("Authorization", "secret")))
        val sanitized = InstagramMedia.sources(item, url).single().videoInfo.toString()
        assertFalse(sanitized.contains("secret"))
        assertFalse(sanitized.contains("http_headers"))
    }

    @Test fun validatesPostAndShortShareLinks() {
        listOf(url, "https://instagram.com/reel/Ab33/?igsh=a", "https://www.instagram.com/share/reel/BAb3/").forEach {
            val expected = ParsedInput(it, Platform.INSTAGRAM)
            assertEquals(expected, InputParser.parse(it))
            assertEquals(expected, InputParser.parse("分享：$it"))
        }
        listOf("https://instagram.com/profile/", "https://instagram.com/stories/person/123/",
            "https://instagram.com.evil.test/p/Abc/", "https://www.instagram.com:9876/p/Abc/").forEach {
            assertThrows(IllegalArgumentException::class.java) { InputParser.parse(it) }
        }
    }

    @Test fun resolvesOfficialShortLinkAndStopsAtLoginOrForeignRedirects() {
        val short = "https://www.instagram.com/share/reel/BAb3/?igsh=fixture"
        val original = "https://www.instagram.com/reel/Abc_123/"
        assertEquals(original, InstagramMedia.originalUrl("http://m.instagram.com/reels/Abc_123/?igsh=fixture#fragment"))
        assertEquals(short, InstagramMedia.originalUrl(short))
        assertNull(InstagramMedia.originalUrl("https://www.instagram.com.example.test/p/Abc_123/"))
        assertNull(InstagramMedia.originalUrl("https://user@www.instagram.com/p/Abc_123/"))
        assertEquals(original, InstagramMedia.resolve(original, DownloadJob("canonical")) { error("unexpected request") })

        fun resolve(location: String, status: Int = 302): String {
            var calls = 0
            return InstagramMedia.resolve(short, DownloadJob("short")) { requested ->
                assertEquals(short, requested.toExternalForm())
                assertEquals(1, ++calls)
                object : HttpURLConnection(URL(short)) {
                    override fun connect() = Unit
                    override fun disconnect() = Unit
                    override fun usingProxy() = false
                    override fun getHeaderField(name: String?) = if (name == "Location") location else null
                    override fun getResponseCode(): Int {
                        assertFalse(instanceFollowRedirects)
                        assertEquals("SecretDownloader/1.0", getRequestProperty("User-Agent"))
                        return status
                    }
                }
            }
        }
        assertEquals(original, resolve("/reel/Abc_123/?igsh=fixture"))
        assertEquals(InstagramMedia.Reason.ACCESS, assertThrows(InstagramMedia.Failure::class.java) {
            resolve("/accounts/login/?next=/reel/Abc_123/")
        }.reason)
        assertEquals(InstagramMedia.Reason.OTHER, assertThrows(InstagramMedia.Failure::class.java) {
            resolve("https://example.test/reel/Abc_123/")
        }.reason)
        assertEquals(InstagramMedia.Reason.FORBIDDEN, assertThrows(InstagramMedia.Failure::class.java) { resolve("", 403) }.reason)
    }

    @Test fun carouselKeepsOrderAndOnlySelectedItems() {
        val rows = JSONObject().put("_type", "playlist").put("entries", JSONArray(listOf(photo, video)))
        val items = InstagramMedia.sources(rows, url)
        assertEquals(listOf("图片", "视频"), items.map { it.kind })
        assertEquals("https://a.cdninstagram.com/full.jpg", items[0].urls.first())
        assertEquals("https://a.cdninstagram.com/small.jpg", items[0].previewCandidates.first())
        assertEquals(listOf("https://a.cdninstagram.com/poster.jpg"), items[1].previewCandidates)
        assertFalse(items[1].videoInfo!!.has("webpage_url"))
        assertEquals(listOf(items[1]), selectMedia(items, listOf(items[1].selectionKey)))
        assertEquals(items, selectMedia(items, null))
        assertThrows(java.io.IOException::class.java) { selectMedia(items, listOf("stale")) }
        val reordered = InstagramMedia.sources(rows.put("entries", JSONArray(listOf(video, photo))), url)
        assertEquals(items.map { it.fileName }, selectMedia(reordered, items.map { it.selectionKey }).map { it.fileName })
        assertEquals("视频", InstagramMedia.sources(video, "https://www.instagram.com/reel/Abc_123/").single().kind)
        assertEquals("图片", InstagramMedia.sources(photo, url).single().kind)
    }

    @Test fun refusesEmptyAndMisleadingMetadata() {
        assertThrows(InstagramMedia.Failure::class.java) { InstagramMedia.sources(JSONObject("""{"_type":"playlist","entries":[]}"""), url) }
        val missingVideo = JSONObject("""{"id":"22","duration":8,"thumbnail":"https://a.cdninstagram.com/poster.jpg"}""")
        assertThrows(InstagramMedia.Failure::class.java) { InstagramMedia.sources(missingVideo, url) }
        assertThrows(IllegalArgumentException::class.java) { selectMedia(InstagramMedia.sources(photo, url), emptyList()) }
        assertThrows(InstagramMedia.Failure::class.java) { album(photo, video, photo) }
        assertThrows(InstagramMedia.Failure::class.java) {
            InstagramMedia.sources(JSONObject().put("_type", "playlist").put("entries", JSONArray(listOf(photo, JSONObject.NULL))), url)
        }
    }

    private fun album(vararg items: JSONObject) = InstagramMedia.sources(
        JSONObject().put("_type", "playlist").put("entries", JSONArray(items.toList())), url,
    )

    @Test fun freshSelectionUsesPreviewAndOnlyTransfersSelectedItems() {
        val unused = JSONObject(photo.toString()).put("id", "33")
        val preview = album(photo, unused, video)
        val selected = listOf(preview.first(), preview.last())
        val downloads = InstagramDownloads().apply { remember("task", selected) }
        val saved = downloads.download("task", selected.map { it.selectionKey }, {}, { error("duplicate resolve") }) { it.kind }
        assertEquals(listOf("图片", "视频"), saved)
    }

    @Test fun restartResolvesAgainAndPreservesOrderAndPathsAcrossCarouselChanges() {
        val unused = JSONObject(photo.toString()).put("id", "33")
        val selected = album(photo, unused, video).let { listOf(it.first(), it.last()) }
        val params = JSONObject().put("mediaSelection", JSONArray(selected.map { it.selectionKey })).toString()
        val task = Task("task", TaskType.DOWNLOAD, "Instagram", sourceUrl = url, params = params)
        val restored = TaskTransitions.interruptedOnRestart(TaskCodec.decode(TaskCodec.encode(task)))
        assertEquals(TaskStatus.INTERRUPTED, restored.status)
        val persisted = JSONObject(TaskTransitions.resume(restored).params).getJSONArray("mediaSelection")
        val keys = List(persisted.length()) { persisted.getString(it) }
        var resolutions = 0
        val saved = InstagramDownloads().download(restored.id, keys, {}, { resolutions++; album(video, photo) }) { it.fileName }
        assertEquals(1, resolutions)
        assertEquals(selected.map { it.fileName }, saved)
        val missing = assertThrows(IOException::class.java) {
            InstagramDownloads().download("task", keys, {}, { album(video, unused) }) { error("must not choose a replacement") }
        }
        assertTrue(missing.message!!.contains("重新解析并选择"))
    }

    @Test fun oldSelectionKeepsItsScratchPathAndNeverMatchesAnotherSlot() {
        val sources = album(photo, video)
        val legacy = sources.map { it.copy(fileName = checkNotNull(it.legacyFileName)) }
        val keys = legacy.map { it.selectionKey }
        val saved = InstagramDownloads().download("old-task", keys, {}, { sources }) { it.fileName }
        assertEquals(listOf("instagram_Abc_123_01.image", "instagram_Abc_123_02.mp4"), saved)
        assertThrows(IOException::class.java) {
            InstagramDownloads().download("old-task", keys, {}, { album(video, photo) }) { error("unsafe legacy slot") }
        }
    }

    @Test fun expiredMediaRefreshesOnceWithoutRetransferringCompletedAttachments() {
        val preview = album(photo, video)
        val updated = JSONObject(video.toString()).put("formats", JSONArray(listOf(JSONObject().put("url", "https://a.fbcdn.net/fresh.mp4"))))
        val downloads = InstagramDownloads().apply { remember("task", preview) }
        val tried = mutableListOf<String>()
        var resolutions = 0
        val saved = downloads.download("task", preview.map { it.selectionKey }, {}, { resolutions++; album(updated, photo) }) { source ->
            tried += source.fileName
            if (source.videoInfo.toString().contains("clip.mp4")) throw InstagramMedia.mediaHttpFailure(403, "URL signature expired")
            source.fileName
        }
        assertEquals(1, resolutions)
        assertEquals(preview.map { it.fileName }, saved)
        assertEquals(listOf(saved[0], saved[1], saved[1]), tried)
    }

    @Test fun expiredSignatureCanBeRetriedButBare403DoesNotRefresh() {
        val expiredLink = "https://a.cdninstagram.com/full.jpg?oh=fixture&oe=00000001"
        val signed = InstagramMedia.sources(JSONObject("""{"id":"12","thumbnail":"$expiredLink"}"""), url)
        assertTrue(InstagramMedia.signaturesExpired(signed.single(), nowSeconds = 2))
        assertFalse(InstagramMedia.signaturesExpired(signed.single(), nowSeconds = 0))
        assertFalse(InstagramMedia.signaturesExpired(signed.single().copy(urls = listOf(expiredLink, "https://a.cdninstagram.com/small.jpg"))))
        var resolves = 0
        var attempts = 0
        val downloads = InstagramDownloads().apply { remember("task", signed) }
        val error = assertThrows(InstagramMedia.Failure::class.java) {
            downloads.download("task", signed.map { it.selectionKey }, {}, { resolves++; signed }) {
                attempts++
                throw InstagramMedia.mediaHttpFailure(403, "Forbidden")
            }
        }
        assertEquals(InstagramMedia.Reason.EXPIRED, error.reason)
        assertEquals(1, resolves)
        assertEquals(2, attempts)

        val unsigned = album(photo)
        downloads.remember("task", unsigned)
        val forbidden = assertThrows(InstagramMedia.Failure::class.java) {
            downloads.download("task", unsigned.map { it.selectionKey }, {}, { error("bare 403 must not refresh") }) {
                throw InstagramMedia.mediaHttpFailure(403, "Forbidden")
            }
        }
        assertEquals(InstagramMedia.Reason.FORBIDDEN, forbidden.reason)
    }
}
