package cn.secret.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.URI

class LinkPluginsTest {
    private val config = """{"version":1,"name":"示例规则","host":"media.example.org","pathPrefix":"/posts/"}"""

    @Test fun pluginMatchesOnlyExactHostAndPathAfterBuiltIns() {
        val rule = LinkPlugins.decodeConfig(config)
        val text = "分享 https://media.example.org/posts/1"
        assertEquals(Platform.PLUGIN, InputParser.parse(text, rule::matches).platform)
        assertEquals(Platform.YOUTUBE, InputParser.parse("https://youtu.be/abcd") { true }.platform)
        assertThrows(IllegalArgumentException::class.java) { InputParser.parse(text) }
        listOf("http://media.example.org/posts/1", "https://media.example.org.evil.org/posts/1",
            "https://media.example.org/postscript", "https://media.example.org/posts/../private").forEach {
            assertFalse(rule.matches(URI(it)))
        }
    }

    @Test fun resolvesJsonFieldsAndKeepsSelectionBoundToItsMedia() {
        val rule = LinkPlugins.decodeConfig(config.dropLast(1) +
            """, "itemsPath":"data.files","urlField":"src","thumbnailField":"cover","typeField":"kind"}""")
        val page = URI("https://media.example.org/posts/1")
        val text = """{"data":{"files":[
            {"src":"https://cdn.example.org/a.jpg","kind":"image"},
            {"src":"https://cdn.example.org/b.gif","kind":"gif","cover":"https://cdn.example.org/b.png"},
            {"src":"https://cdn.example.org/c.mp4","kind":"video","id":"stable-video"}
        ]}}"""
        assertEquals(page, rule.requestUrl(page))
        val items = LinkPlugins.readMedia(rule, page, text)
        assertEquals(items[0].urls, items[0].previewCandidates)
        assertTrue(items[1].isGif)
        assertEquals(listOf("https://cdn.example.org/b.png"), items[1].previewCandidates)
        assertEquals(listOf(items[1]), selectMedia(items, listOf(items[1].selectionKey)))
        val refreshed = LinkPlugins.readMedia(rule, page, text.replace("c.mp4", "c.mp4?token=new").replace("a.jpg", "d.jpg"))
        assertEquals(items[2].selectionKey, refreshed[2].selectionKey)
        assertThrows(java.io.IOException::class.java) { selectMedia(refreshed, listOf(items[0].selectionKey)) }
        assertThrows(IllegalArgumentException::class.java) { LinkPlugins.readMedia(rule, page, text.replace("https://", "file:///")) }
    }

    @Test fun acceptsPublicJsonWithoutTypeFieldsWhenMediaTypeIsDeclared() {
        val rule = LinkPlugins.decodeConfig(config.dropLast(1) + """, "itemsPath":"", "mediaType":"image"}""")
        val items = LinkPlugins.readMedia(rule, URI("https://media.example.org/posts/1"),
            """[{"id":123,"url":"https://cdn.example.org/file"}]""")
        assertEquals("图片", items.single().kind)
        assertEquals("plugin:123", items.single().selectionId)
    }

    @Test fun validatesConfigAndSendsOriginalUrlAsOneQueryValue() {
        val rule = LinkPlugins.decodeConfig(config.dropLast(1) +
            """, "endpoint":"https://resolver.example.org/parse?mode=public"}""")
        val page = URI("https://media.example.org/posts/1?a=1&b=2")
        assertEquals("mode=public&url=https%3A%2F%2Fmedia.example.org%2Fposts%2F1%3Fa%3D1%26b%3D2", rule.requestUrl(page).rawQuery)
        assertThrows(IllegalArgumentException::class.java) { LinkPlugins.decodeConfig(config.replace("1,", "2,")) }
        assertThrows(IllegalArgumentException::class.java) { LinkPlugins.decodeConfig(config + " {}") }
        assertThrows(IllegalArgumentException::class.java) {
            LinkPlugins.readConfig(ByteArrayInputStream(ByteArray(16 * 1024 + 1)))
        }
    }
}
