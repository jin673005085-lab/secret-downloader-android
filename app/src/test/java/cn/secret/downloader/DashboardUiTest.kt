package cn.secret.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DashboardUiTest {
    @Test fun identifiesSourcesInSharedTextWithoutARequest() {
        val cases = mapOf(
            "https://x.com/wuyi_ai/status/2136383194429640867" to "X",
            "https://pbs.twimg.com/media/example.jpg" to "X",
            "https://youtu.be/short" to "YouTube",
            "https://b23.tv/video" to "哔哩哔哩",
            "https://v.douyin.com/video" to "抖音",
            "https://www.tiktok.com/video/123" to "TikTok",
            "https://www.instagram.com/reel/example/" to "Instagram"
        )
        for ((url, label) in cases) {
            assertEquals(label, linkSource("分享文字，$url。"))
        }
    }

    @Test fun doesntGuessFromUntrustedOrIncompleteInput() {
        for (text in listOf("", "正在粘贴", "https://x.com.invalid/stuff", "https://x.com@other.example/",
            "https://other.example/abc", "https://x.com/" + "a".repeat(9000))) {
            assertNull(linkSource(text))
        }
    }
}
