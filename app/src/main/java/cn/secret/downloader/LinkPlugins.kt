package cn.secret.downloader

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

internal object LinkPlugins {
    private const val CONFIG_LIMIT = 16 * 1024
    private const val RESPONSE_LIMIT = 1024 * 1024
    private val mediaExtensions = mapOf("image" to "image", "gif" to "gif", "video" to "mp4")
    private val domain = Regex("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+")

    data class Rule(
        val name: String,
        val host: String,
        val pathPrefix: String,
        val endpoint: URI?,
        val itemsPath: List<String>,
        val urlField: String,
        val thumbnailField: String,
        val typeField: String,
        val mediaType: String?,
    ) {
        fun matches(uri: URI): Boolean {
            if (!uri.scheme.equals("https", true) || !host.equals(uri.host, true) || uri.rawUserInfo != null ||
                uri.rawFragment != null || uri.toString().length > 4096) return false
            val path = uri.normalize().rawPath.orEmpty().ifEmpty { "/" }
            return pathPrefix == "/" || path == pathPrefix || path.startsWith("$pathPrefix/")
        }

        fun requestUrl(uri: URI): URI {
            require(matches(uri)) { "链接不匹配已导入的插件" }
            return endpoint?.let {
                val separator = if (it.rawQuery.isNullOrEmpty()) "?" else "&"
                val base = if (it.rawQuery == "") it.toASCIIString().dropLast(1) else it.toASCIIString()
                URI("$base${separator}url=${URLEncoder.encode(uri.toASCIIString(), "UTF-8")}")
            } ?: uri
        }
    }

    fun readConfig(input: InputStream): String = readText(input, CONFIG_LIMIT)

    fun decodeConfig(text: String): Rule {
        val json = parseJson(text) as? JSONObject ?: throw IllegalArgumentException("插件文件必须是 JSON 对象")
        require(json.opt("version") == 1) { "插件需要声明 version 为 1" }
        val name = json.text("name").trim()
        require(name.length in 1..60 && name.none { it.isISOControl() }) { "插件名称须为 1–60 个字符" }
        val host = json.text("host").lowercase(Locale.ROOT)
        require(host.length <= 253 && domain.matches(host)) { "host 必须是完整域名" }
        val pathPrefix = json.text("pathPrefix", "/").trimEnd('/').ifEmpty { "/" }
        val path = runCatching { URI(pathPrefix) }.getOrNull()
        require(pathPrefix.length <= 512 && pathPrefix.startsWith('/') && path?.rawPath == pathPrefix &&
            path.normalize().rawPath == pathPrefix) { "pathPrefix 必须是有效的链接路径" }
        val endpoint = json.text("endpoint").takeIf { it.isNotEmpty() }?.let(::httpsUri)
        val items = json.text("itemsPath", "items")
        val keys = if (items.isEmpty()) emptyList() else items.split('.')
        fun field(key: String, fallback: String): String = json.text(key, fallback).also {
            require(it.length in 1..80) { "$key 必须是有效的字段名" }
        }
        require(keys.size <= 12 && keys.all { it.length in 1..80 }) { "itemsPath 格式无效" }
        val type = json.text("mediaType").takeIf { it.isNotEmpty() }
        require(type == null || type in mediaExtensions) { "mediaType 必须是 image、gif 或 video" }
        return Rule(name, host, pathPrefix, endpoint, keys, field("urlField", "url"),
            field("thumbnailField", "thumbnail"), field("typeField", "type"), type)
    }

    private fun preferences(context: Context) = context.getSharedPreferences("link_plugins", Context.MODE_PRIVATE)

    fun save(context: Context, rule: Rule, text: String): Boolean =
        preferences(context).edit().putString(rule.host, text).commit()

    fun parse(context: Context, text: String): ParsedInput = InputParser.parse(text) { find(context, it) != null }

    private fun find(context: Context, uri: URI): Rule? {
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val saved = preferences(context).getString(host, null) ?: return null
        return decodeConfig(saved).takeIf { it.matches(uri) }
    }

    fun resolve(context: Context, url: String, job: DownloadJob): List<MediaSource> {
        val uri = URI(url)
        val rule = find(context, uri) ?: throw IOException("未找到适用的解析插件，请重新导入")
        val connection = rule.requestUrl(uri).toURL().openConnection() as HttpURLConnection
        try {
            job.add(connection)
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("插件解析接口返回 HTTP $status")
            val deadline = System.nanoTime() + 20_000_000_000L
            val text = connection.inputStream.use { input ->
                readText(input, RESPONSE_LIMIT) {
                    job.check()
                    if (System.nanoTime() > deadline) throw IOException("插件解析响应超时")
                }
            }
            return readMedia(rule, uri, text)
        } finally {
            connection.disconnect()
            job.remove(connection)
        }
    }

    internal fun readMedia(rule: Rule, page: URI, text: String): List<MediaSource> {
        var value: Any? = parseJson(text)
        for (key in rule.itemsPath) value = (value as? JSONObject)?.opt(key)
        val items = value as? JSONArray ?: throw IllegalArgumentException("插件未返回媒体列表，请检查 itemsPath")
        require(items.length() in 1..50) { "插件媒体列表必须包含 1–50 项" }
        val stem = "plugin_" + MessageDigest.getInstance("SHA-256").digest(page.toASCIIString().toByteArray())
            .take(8).joinToString("") { "%02x".format(it.toInt() and 255) }
        return (0 until items.length()).map { index ->
            val item = items.optJSONObject(index) ?: throw IllegalArgumentException("第 ${index + 1} 项媒体必须是对象")
            val url = httpsUri(item.text(rule.urlField))
            val type = rule.mediaType ?: item.text(rule.typeField).lowercase(Locale.ROOT)
            val extension = mediaExtensions[type]
                ?: throw IllegalArgumentException("第 ${index + 1} 项的类型必须是 image、gif 或 video")
            val preview = item.text(rule.thumbnailField).takeIf { it.isNotEmpty() }?.let { httpsUri(it).toASCIIString() }
            val suppliedId = item.opt("id")
            val stableId = when (suppliedId) {
                is String, is Number -> suppliedId.toString().takeIf { it.length in 1..160 }
                else -> null
            } ?: url.toASCIIString()
            MediaSource(listOf(url.toASCIIString()), "${stem}_${index + 1}.$extension", isGif = type == "gif",
                selectionId = "plugin:$stableId", previewUrls = listOfNotNull(preview))
        }
    }

    private fun httpsUri(text: String): URI {
        val uri = runCatching { URI(text) }.getOrNull()
        require(text.length <= 4096 && uri?.scheme.equals("https", true) && uri?.host != null &&
            uri.rawUserInfo == null && uri.rawFragment == null) { "插件地址必须是完整的 HTTPS 链接" }
        return uri
    }

    private fun JSONObject.text(key: String, fallback: String = ""): String {
        if (isNull(key)) return fallback
        return opt(key) as? String ?: throw IllegalArgumentException("$key 必须是字符串")
    }

    private fun parseJson(text: String): Any = try {
        val parser = JSONTokener(text.removePrefix("\uFEFF"))
        val value = parser.nextValue()
        require(parser.nextClean() == '\u0000') { "无效的 JSON 内容" }
        value
    } catch (error: org.json.JSONException) {
        throw IllegalArgumentException("无效的 JSON 内容", error)
    } catch (_: StackOverflowError) {
        throw IllegalArgumentException("JSON 嵌套层级过多")
    }

    private fun readText(input: InputStream, limit: Int, check: () -> Unit = {}): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            check()
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= limit) { "插件文件或解析响应超出大小限制" }
            output.write(buffer, 0, count)
        }
        return output.toString("UTF-8")
    }
}
