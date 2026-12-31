package cn.secret.downloader

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import java.util.Locale

internal object InstagramMedia {
    private val hosts = setOf("instagram.com", "www.instagram.com", "m.instagram.com")
    private val post = Regex("/(p|reel|reels|tv)/([A-Za-z0-9_-]{1,80})/?")
    private val share = Regex("/share/(?:(?:p|reel|reels|tv)/)?[A-Za-z0-9_-]{1,80}/?")
    private const val HOME = "https://www.instagram.com/"

    enum class Reason(val message: String) {
        DNS("无法解析 Instagram 或代理的域名。请检查手机网络、代理 DNS 及此应用的代理设置后重试。"),
        TIMEOUT("连接 Instagram 或下载媒体超时。请检查手机网络或代理连接后重试。"),
        CONNECTION("无法连接 Instagram 或代理。请检查手机网络，并确认此应用已使用可访问 Instagram 的代理或 VPN。"),
        TLS("无法建立到 Instagram 的安全连接。请检查手机时间及代理的证书设置后重试。"),
        RATE_LIMIT("Instagram 请求过于频繁（429）。请稍后再试。"),
        ACCESS("Instagram 要求登录或限制了匿名访问。请打开原帖，确认作品是否公开可见。"),
        FORBIDDEN("Instagram 拒绝了请求（HTTP 403）。请打开原帖确认可访问，再检查手机网络或代理后重试。"),
        EXPIRED("Instagram 媒体地址已失效。请重试以重新获取地址。"),
        EMPTY("Instagram 没有返回可用的媒体。请打开原帖，确认作品是否公开可见。"),
        OTHER("Instagram 解析失败。请检查手机网络和原帖权限后重试。"),
        TRANSFER("Instagram 媒体下载失败。请检查手机网络和原帖是否可访问后重试。"),
    }

    class Failure(val reason: Reason, message: String = reason.message) : IOException(message)

    private val httpStatus = Regex("""(?i)\b(?:HTTP(?:/\d(?:\.\d)?)?(?: error)?|status(?: code)?)\s*[:=]?\s*(\d{3})\b""")
    private val curlStatus = Regex("""(?i)\bcurl(?: error)?\s*:?\s*(?:\((\d+)\)|code[:\s]+(\d+))""")
    private val access = Regex("""(?i)login (?:page|required)|log[ -]?in to (?:access|view)|/accounts/login(?:/|\b)|\b(?:private post|private account|restricted video|registered users|not granting access|access restricted)\b""")
    private val signatureExpired = Regex("""(?i)\b(?:(?:url |media )?signature (?:has )?expired|expired (?:url |media )?signature)\b""")

    private fun reason(detail: String, media: Boolean): Reason? {
        val status = httpStatus.findAll(detail).map { it.groupValues[1] }.toSet() + detail.trim()
        val curl = curlStatus.findAll(detail).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toSet()
        return when {
            "429" in status || detail.contains("too many requests", true) -> Reason.RATE_LIMIT
            "401" in status || access.containsMatchIn(detail) -> Reason.ACCESS
            media && ("410" in status || signatureExpired.containsMatchIn(detail)) -> Reason.EXPIRED
            "403" in status || detail.trim().equals("403 Forbidden", true) -> Reason.FORBIDDEN
            curl.any { it == "5" || it == "6" } || listOf("no address associated with hostname", "name resolution", "getaddrinfo",
                "name or service not known", "unable to resolve host", "could not resolve host", "could not resolve proxy")
                .any { detail.contains(it, true) } -> Reason.DNS
            "28" in curl || detail.contains("timed out", true) || detail.contains("timeout", true) -> Reason.TIMEOUT
            curl.any { it in setOf("35", "51", "60", "77") } || detail.contains("CERTIFICATE_VERIFY_FAILED", true) -> Reason.TLS
            "7" in curl || listOf("failed to connect", "connection refused", "network is unreachable", "proxyerror", "proxy error")
                .any { detail.contains(it, true) } -> Reason.CONNECTION
            detail.contains("empty media response", true) -> Reason.EMPTY
            else -> null
        }
    }

    fun failure(error: Exception, media: Boolean = false, diagnostics: String = ""): Failure {
        if (error is InterruptedException || error is DownloadCanceledException) throw error
        if (error is Failure) return error
        val chain = generateSequence<Throwable>(error) { it.cause }.take(6).toList()
        val typed = chain.firstNotNullOfOrNull {
            when (it) {
                is Failure -> return it
                is UnknownHostException -> Reason.DNS
                is SocketTimeoutException -> Reason.TIMEOUT
                is SSLException -> Reason.TLS
                is ConnectException -> Reason.CONNECTION
                else -> null
            }
        }
        val messages = chain.mapNotNull { it.message }.joinToString("\n")
        return Failure(typed ?: reason(messages, media) ?: reason(diagnostics, media)
            ?: if (media) Reason.TRANSFER else Reason.OTHER)
    }

    fun <T> retryRateLimit(check: () -> Unit, wait: () -> Unit, action: () -> T): T {
        repeat(2) { attempt ->
            check()
            try {
                return action()
            } catch (error: Exception) {
                check()
                val safe = failure(error)
                if (attempt == 0 && safe.reason == Reason.RATE_LIMIT) wait() else throw safe
            }
        }
        error("unreachable")
    }

    // An explicit expiry response can be surfaced even by a transport without signed URL details.
    fun mediaHttpFailure(status: Int, body: String): Failure =
        Failure(reason("HTTP $status\n$body", media = true) ?: Reason.TRANSFER)

    fun signaturesExpired(source: MediaSource, nowSeconds: Long = System.currentTimeMillis() / 1000): Boolean {
        val video = source.videoInfo
        val urls = if (video == null) source.urls else objects(video.optJSONArray("formats"))
            .map { it.optString("url") }.ifEmpty { listOf(video.optString("url")) }
        // Meta CDN links can carry a hex Unix expiry together with their signature.
        return urls.isNotEmpty() && urls.all { url ->
            if (cdnUrl(url) == null) return@all false
            val query = URI(url).rawQuery.orEmpty().split('&')
            val expiry = query.singleOrNull { it.startsWith("oe=") }?.substringAfter('=')
                ?.takeIf { it.length == 8 }?.toLongOrNull(16)
            expiry != null && expiry in 1..nowSeconds && query.any { it.startsWith("oh=") && it.length > 3 }
        }
    }

    private fun stripCredentials(value: Any?) {
        when (value) {
            is JSONObject -> {
                val keys = value.keys().asSequence().toList()
                keys.forEach { key ->
                    if (key.equals("http_headers", true) || key.equals("cookies", true) ||
                        key.equals("cookie", true) || key.equals("authorization", true) || key.equals("proxy-authorization", true)) value.remove(key)
                    else stripCredentials(value.opt(key))
                }
            }
            is JSONArray -> for (index in 0 until value.length()) stripCredentials(value.opt(index))
        }
    }

    fun isHost(uri: URI) = uri.host?.lowercase(Locale.ROOT) in hosts

    fun valid(uri: URI) = isHost(uri) && uri.rawUserInfo == null &&
        (uri.scheme.equals("https", true) && uri.port in setOf(-1, 443) ||
            uri.scheme.equals("http", true) && uri.port in setOf(-1, 80)) &&
        (post.matches(uri.rawPath.orEmpty()) || share.matches(uri.rawPath.orEmpty()))

    fun originalUrl(url: String?): String? {
        val uri = url?.let { runCatching { URI(it) }.getOrNull() }?.takeIf(::valid) ?: return null
        return canonicalPost(uri) ?: HOME.trimEnd('/') + uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: "")
    }

    private fun canonicalPost(uri: URI): String? = post.matchEntire(uri.rawPath.orEmpty())?.let { match ->
        val kind = if (match.groupValues[1] == "reels") "reel" else match.groupValues[1]
        "$HOME$kind/${match.groupValues[2]}/"
    }

    fun resolve(url: String, job: DownloadJob, open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }): String {
        var uri = URI(originalUrl(url) ?: throw IllegalArgumentException("请粘贴 Instagram 单条帖子或 Reel 的分享链接"))
        val unavailable = "Instagram 分享短链没有指向公开帖子，请尝试复制帖子原链接。"
        repeat(6) {
            job.check()
            canonicalPost(uri)?.let { return it }
            val connection = open(uri.toURL())
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 12_000
            // Instagram can serve HTML instead of a share redirect to browser agents.
            connection.setRequestProperty("User-Agent", "SecretDownloader/1.0")
            job.add(connection)
            try {
                when (connection.responseCode) {
                    429 -> throw Failure(Reason.RATE_LIMIT)
                    401 -> throw Failure(Reason.ACCESS)
                    403 -> throw Failure(Reason.FORBIDDEN)
                    301, 302, 303, 307, 308 -> Unit
                    else -> throw Failure(Reason.OTHER, unavailable)
                }
                val location = connection.getHeaderField("Location")?.takeIf { it.isNotBlank() }
                    ?: throw Failure(Reason.OTHER, unavailable)
                uri = uri.resolve(location)
                if (isHost(uri) && uri.rawPath.orEmpty().startsWith("/accounts/login")) throw Failure(Reason.ACCESS)
                if (!uri.scheme.equals("https", true) || !valid(uri)) throw Failure(Reason.OTHER, unavailable)
            } finally {
                job.remove(connection)
                connection.disconnect()
            }
        }
        return canonicalPost(uri) ?: throw Failure(Reason.OTHER, "Instagram 分享短链跳转次数过多，请尝试复制帖子原链接。")
    }

    fun readSources(output: String, diagnostics: String, canonical: String): List<MediaSource> {
        val info = try { JSONObject(output) } catch (_: Exception) {
            throw Failure(reason(diagnostics, media = false) ?: if (output.isBlank()) Reason.EMPTY else Reason.OTHER)
        }
        try {
            return sources(info, canonical)
        } catch (error: Failure) {
            val extracted = reason(diagnostics, media = false)
            if (error.reason == Reason.EMPTY && extracted != null) throw Failure(extracted)
            throw error
        }
    }

    fun isCdn(url: String): Boolean = cdnUrl(url) != null

    private fun cdnUrl(value: String): String? = runCatching {
        val uri = URI(value)
        val host = uri.host.orEmpty().lowercase(Locale.ROOT)
        value.takeIf { uri.scheme.equals("https", true) && uri.rawUserInfo == null && uri.port in setOf(-1, 443) &&
            listOf("cdninstagram.com", "fbcdn.net").any { host == it || host.endsWith(".$it") } }
    }.getOrNull()

    private fun objects(array: JSONArray?) = (0 until (array?.length() ?: 0)).mapNotNull { array?.optJSONObject(it) }

    fun sources(info: JSONObject, canonical: String): List<MediaSource> {
        val shortcode = post.matchEntire(URI(canonical).rawPath)?.groupValues?.get(2)
            ?: throw IOException("Instagram 帖子链接无效")
        val entries = info.optJSONArray("entries")
        val items = if (entries == null && info.optString("_type") !in setOf("playlist", "multi_video")) listOf(info)
            else objects(entries).also {
                if (it.size != entries?.length() && entries != null) throw Failure(Reason.EMPTY, "Instagram 未返回完整媒体清单，请重新解析。")
            }
        if (items.isEmpty()) throw Failure(Reason.EMPTY)
        val sources = items.mapIndexed { index, item ->
            val id = item.optString("id").takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,100}")) }
                ?: throw Failure(Reason.EMPTY, "Instagram 第 ${index + 1} 项缺少有效媒体编号，请重新解析。")
            val name = "instagram_${shortcode}_id-$id"
            val legacyName = "instagram_${shortcode}_${(index + 1).toString().padStart(2, '0')}"
            val photos = objects(item.optJSONArray("thumbnails")).sortedByDescending {
                it.optInt("width").toLong() * it.optInt("height")
            }.mapNotNull { cdnUrl(it.optString("url")) }
            val poster = cdnUrl(item.optString("thumbnail"))
            val previews = (photos.asReversed() + listOfNotNull(poster)).distinct()
            val formats = objects(item.optJSONArray("formats"))
            val direct = cdnUrl(item.optString("url"))
            val hasVideo = formats.isNotEmpty() || (direct != null && item.optString("ext") in setOf("mp4", "webm", "mov", "m4v"))
            if (hasVideo) {
                val safeFormats = formats.filter { cdnUrl(it.optString("url")) != null }
                if (safeFormats.isEmpty() && formats.isNotEmpty()) {
                    throw Failure(Reason.EMPTY, "Instagram 第 ${index + 1} 项没有可用的视频地址。")
                }
                val videoInfo = JSONObject(item.toString()).apply {
                    // yt-dlp can retry the entire post if an info-file download fails.
                    remove("webpage_url")
                    remove("original_url")
                    if (formats.isNotEmpty()) put("formats", JSONArray(safeFormats))
                    stripCredentials(this)
                }
                MediaSource(emptyList(), "$name.mp4", headers = mapOf("Referer" to HOME),
                    selectionId = "instagram:$id:video", videoInfo = videoInfo, previewUrls = previews, legacyFileName = "$legacyName.mp4")
            } else {
                // A missing video format is not a promise that its poster is a photo.
                if (item.optDouble("duration", 0.0) > 0 || (!item.isNull("vcodec") && item.optString("vcodec") !in setOf("", "none"))) {
                    throw Failure(Reason.EMPTY, "Instagram 第 ${index + 1} 项没有可用的视频地址。")
                }
                val urls = (photos + listOfNotNull(poster)).distinct()
                if (urls.isEmpty()) throw Failure(Reason.EMPTY, "Instagram 第 ${index + 1} 项没有可用的图片地址。")
                MediaSource(urls, "$name.image", mapOf("Referer" to HOME),
                    selectionId = "instagram:$id:image", previewUrls = previews, legacyFileName = "$legacyName.image")
            }
        }
        if (sources.map { it.selectionId }.distinct().size != sources.size) {
            throw Failure(Reason.EMPTY, "Instagram 返回了重复的媒体编号，请重新解析。")
        }
        return sources
    }
}
