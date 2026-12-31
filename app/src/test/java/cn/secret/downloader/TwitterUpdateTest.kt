package cn.secret.downloader

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.URI
import java.nio.file.Files

class TwitterUpdateTest {
    private val post = "https://mobile.twitter.com/i/web/status/12345678"
    private val gif = "https://video.twimg.com/tweet_video/silent.mp4?tag=9"
    private val video = "https://video.twimg.com/ext_tw_video/1/pu/vid/720x1280/v.mp4"
    private val hls = "https://video.twimg.com/ext_tw_video/1/pu/pl/list.m3u8?tag=10"

    @Test fun directAndPostAnimationsRemainGifsEvenWithVideoLabel() {
        val direct = TwitterPosts.directVideo(URI(gif))
        assertTrue(direct.isGif)
        assertEquals("GIF 动图", direct.kind)
        assertFalse(TwitterPosts.directVideo(URI(video)).isGif)
        val data = JSONObject("""{"mediaDetails":[
          {"type":"video","id_str":"12","video_info":{"variants":[{"url":"$gif"}]}},
          {"type":"video","id_str":"13","video_info":{"variants":[{"url":"$hls"},{"url":"$video"}]}}
        ]}""")
        val list = DownloadEngine.parseTwitterMedia(data, post, "best")
        assertEquals(listOf(true, false), list.map { it.isGif })
        assertEquals(video, list[1].urls.single())
        val selected = DownloadEngine.parseTwitterMedia(data, "$post/photo/1", "720").single()
        assertEquals(list[0].selectionKey, selected.selectionKey)
        assertEquals(list.reversed(), selectMedia(list, list.reversed().map { it.selectionKey }))
    }

    @Test fun hlsAndUnsafeCdnEntries() {
        fun resolve(url: String) = DownloadEngine.parseTwitterMedia(JSONObject("""{"mediaDetails":[
          {"type":"video","video_info":{"variants":[{"url":"$url"}]}}]}"""), post, "best").single()
        assertTrue(TwitterPosts.isHls(resolve(hls)))
        for (invalid in listOf("file:///tmp/x.mp4", "https://video.twimg.com.invalid/path.mp4",
            "https://video.twimg.com@evil.test/x.mp4", "https://user@video.twimg.com/x.mp4",
            "http://video.twimg.com/x.mp4", "https://video.twimg.com:99/x.mp4", "https://video.twimg.com/nope")) {
            assertThrows(Exception::class.java) { resolve(invalid) }
        }
    }

    @Test fun cardImagesAndPartialPostsKeepTheOriginalPosition() {
        val card = "https://pbs.twimg.com/card_img/12/Abc123?format=jpg&name=orig"
        assertEquals(card, DownloadEngine.originalImage(card))
        val data = JSONObject("""{"mediaDetails":[
          {"type":"photo","media_url_https":"https://invalid.test/nope.jpg"},
          {"type":"video","video_info":{"variants":[]}},
          {"type":"video","media_url_https":"https://pbs.twimg.com/amplify_video_thumb/12/img/Abc.jpg",
             "video_info":{"variants":[{"url":"$video"}]}}
        ]}""")
        val result = DownloadEngine.parseTwitterMedia(data, post, "best").single()
        assertTrue(result.fileName.endsWith("_3.mp4"))
        assertTrue(result.previewCandidates.single().endsWith("/img/Abc.jpg?name=small"))
        assertThrows(Exception::class.java) { DownloadEngine.parseTwitterMedia(data, "$post/photo/1", "best") }
    }

    @Test fun cacheBindsQualityAndNetworkIsOneShotAndExpires() {
        var time = 100L
        val cache = TwitterPreviews { time }
        val settings = DownloadSettings("720", 4)
        val items = listOf(TwitterPosts.directVideo(URI(gif)))
        cache.put(post, settings, items)
        assertNull(cache.take(post, settings.copy(quality = "best")))
        assertNull(cache.take(post, settings.copy(mediaProxy = "http://localhost:8888")))
        assertSame(items, cache.take(post, settings))
        assertNull(cache.take(post, settings))
        cache.put(post, settings, items)
        time += 120_000
        assertNull(cache.take(post, settings))
    }

    @Test fun downloadedAnimationKeepsDurationWhileEditingStillUsesTheTimeLimit() {
        val plan = GifParameters.parse("{}", 28_000, 220, 124, downloaded = true)
        assertEquals(28_000L, plan.clipMs)
        assertEquals(220, plan.width)
        assertFalse(plan.trimmed)
        val edited = GifParameters.parse("{}", 28_000, 220, 124)
        assertTrue(edited.trimmed)
        assertEquals(15_000L, edited.clipMs)
    }

    @Test fun proxyAndAccountMessages() {
        assertNull(DownloadSettings.normalizeProxy(" "))
        assertEquals("http://localhost:1789", DownloadSettings.normalizeProxy("localhost:1789/"))
        assertEquals("http://[::1]:1789", DownloadSettings.normalizeProxy("http://[::1]:1789"))
        for (bad in listOf("https://host:80", "http://abc@host:78", "localhost", "host:70000",
            "localhost:80/secret", "localhost:80?token=fake", "file:///test")) {
            assertThrows(IllegalArgumentException::class.java) { DownloadSettings.normalizeProxy(bad) }
        }
        for (site in listOf(Platform.YOUTUBE, Platform.BILIBILI)) {
            val error = DownloadEngine.ytDlpFailureMessage("sign in using cookies /tmp/secret.txt", site, true)
            assertFalse(error.contains("secret"))
            assertTrue(error.contains("重新授权"))
        }
    }

    @Test fun upgradeReplacesOldZipOnlyWhenNeededAndRetainsOriginalAfterInterruptedWrite() {
        val root = Files.createTempDirectory("bundled-engine").toFile()
        val file = File(root, "yt-dlp")
        try {
            file.writeText("older")
            val updated = "newer"
            BundledEngine.replaceIfChanged(file) { updated.byteInputStream() }
            assertEquals(updated, file.readText())
            var reads = 0
            BundledEngine.replaceIfChanged(file) { reads++; updated.byteInputStream() }
            assertEquals(1, reads)
            assertThrows(IllegalStateException::class.java) {
                BundledEngine.replaceIfChanged(file) { (if (++reads == 2) "next" else "incomplete").byteInputStream() }
            }
            assertEquals(updated, file.readText())
            assertEquals(1, root.listFiles()!!.size)
        } finally {
            file.delete()
            root.delete()
        }
    }
}
