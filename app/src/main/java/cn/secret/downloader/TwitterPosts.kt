package cn.secret.downloader

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.Timer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.schedule

/** Public X metadata only. MP4 bytes still go through the native resumable download path. */
internal object TwitterPosts {
    private val hosts = setOf("x.com", "twitter.com").flatMap { host ->
        listOf("", "www.", "mobile.", "m.").map { it + host }
    }.toSet()
    private val previews = TwitterPreviews()

    fun resolve(context: Context, url: String, settings: DownloadSettings, job: DownloadJob, initialize: () -> Unit): List<MediaSource> {
        val quality = settings.quality
        val uri = URI(url)
        require(uri.scheme.lowercase(Locale.ROOT) in setOf("https", "http") &&
            uri.rawUserInfo == null && uri.port in setOf(-1, 80, 443)) { "推特链接无效" }
        when (uri.host?.lowercase(Locale.ROOT)) {
            "pbs.twimg.com" -> return listOf(MediaSource(listOf(DownloadEngine.originalImage(url)), "twitter_image.image", mediaProxy = settings.mediaProxy))
            "video.twimg.com" -> return listOf(directVideo(uri).copy(mediaProxy = settings.mediaProxy))
            in hosts -> Unit
            else -> throw IllegalArgumentException("请使用 x.com 或 twitter.com 推文链接")
        }
        val id = DownloadEngine.tweetPath.matchEntire(uri.path)?.groupValues?.get(1)
            ?: throw IllegalArgumentException("请复制单条推文的完整链接")
        val preview = job.id.startsWith("preview-")
        if (!preview) previews.take(url, settings)?.let { return it }
        initialize()
        job.check()
        val request = YoutubeDLRequest("secret-x:$id").apply {
            addOption("--ignore-config")
            addCommands(listOf("--no-plugin-dirs", "--plugin-dirs", BundledEngine.pluginRoot(context).absolutePath))
            addOption("--dump-single-json")
            addOption("--flat-playlist")
            addOption("--skip-download")
            addOption("--socket-timeout", 12)
            addOption("--retries", 0)
            (settings.mediaProxy ?: DownloadEngine.systemProxyFor(url))?.let { addOption("--proxy", it) }
        }
        // A socket timeout applies per address. Cap the entire metadata lookup too.
        val timedOut = AtomicBoolean()
        val timer = Timer("x-lookup-timeout", true)
        timer.schedule(35_000L) {
            timedOut.set(true)
            YoutubeDL.getInstance().destroyProcessById(job.id)
        }
        val json = try {
            val response = YoutubeDL.getInstance().execute(request = request, processId = job.id, redirectErrorStream = false)
            JSONObject(response.out)
        } catch (error: Exception) {
            job.check()
            throw IOException(failure(if (timedOut.get()) "timeout" else error.message), error)
        } finally {
            timer.cancel()
        }
        job.check()
        check(json.optString("id") == id && json.optString("extractor_key") == "SecretX") { "未能解析这条推文，请更新下载引擎" }
        val sources = DownloadEngine.parseTwitterMedia(json, url, quality).map { it.copy(mediaProxy = settings.mediaProxy) }
        if (preview) previews.put(url, settings, sources)
        return sources
    }

    internal fun directVideo(uri: URI): MediaSource {
        require(uri.host.equals("video.twimg.com", true) && uri.path.endsWith(".mp4", true)) {
            "视频直链需以 .mp4 结尾，请改用推文链接"
        }
        return MediaSource(listOf(uri.toASCIIString()), "twitter_video.mp4", isGif = uri.path.startsWith("/tweet_video/", true))
    }

    internal fun isHls(source: MediaSource) = URI(source.urls.first()).path.endsWith(".m3u8", true)

    internal fun variant(url: String): URI? = runCatching { URI(url) }.getOrNull()?.takeIf {
        it.scheme.equals("https", true) && it.host.equals("video.twimg.com", true) &&
            it.rawUserInfo == null && it.port in setOf(-1, 443) &&
            (it.path.endsWith(".mp4", true) || it.path.endsWith(".m3u8", true))
    }

    private fun failure(message: String?): String {
        val detail = message.orEmpty().lowercase(Locale.ROOT)
        return when {
            "429" in detail || "rate-limit" in detail -> "X 请求过于频繁，请稍后再试"
            "protected" in detail || "authentication" in detail || "login" in detail -> "该推文需要登录或查看权限，无法作为公开内容下载"
            "403" in detail -> "X 拒绝了访问，请检查手机网络及这条推文能否公开查看"
            "timed out" in detail || "timeout" in detail -> "连接 X 超时，请检查手机网络或在设置中填写可用的 HTTP 代理后重试"
            "unavailable" in detail || "tombstone" in detail -> "推文已被删除或无法公开查看"
            else -> "暂时无法解析 X 推文，请检查链接与手机网络后重试"
        }
    }
}

internal class TwitterPreviews(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val values = linkedMapOf<Pair<String, DownloadSettings>, Pair<Long, List<MediaSource>>>()

    @Synchronized fun put(url: String, settings: DownloadSettings, sources: List<MediaSource>) {
        val time = now()
        values.entries.removeAll { it.value.first <= time }
        if (values.size >= 8) values.remove(values.keys.first())
        values[url to settings] = (time + 120_000L) to sources
    }

    @Synchronized fun take(url: String, settings: DownloadSettings) =
        values.remove(url to settings)?.takeIf { it.first > now() }?.second
}
