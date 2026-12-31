package cn.secret.downloader

import android.app.Instrumentation
import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.net.URI

/** Only the disposable QA package may exercise engine replacement and test accounts. */
internal object UpdateSmokeTest {
    fun run(instrumentation: Instrumentation, mode: String, proxy: String?): String {
        val context = instrumentation.targetContext.applicationContext
        check(context.packageName == "cn.secret.downloader.qa013")
        return when (mode) {
            "engine" -> engine(context)
            "accounts" -> accounts(context)
            "sync-updated", "sync-fallback", "sync-stopped" -> syncedFile(context, mode)
            "gif" -> gif(context)
            "public-gif" -> publicGif(context, proxy)
            else -> {
                require(mode.matches(Regex("[0-9]{1,22}")))
                val input = InputParser.parse("https://x.com/i/status/$mode")
                val settings = DownloadSettings(mediaProxy = DownloadSettings.normalizeProxy(proxy))
                val first = DownloadEngine.resolveMedia(context, input, settings, DownloadJob("preview-x-smoke"))
                val reused = DownloadEngine.resolveMedia(context, input, settings, DownloadJob("x-smoke"))
                check(first === reused)
                check(first.isNotEmpty() && first.map { it.selectionKey }.distinct().size == first.size)
                "Public X metadata and one-shot preview reuse, attachments " + first.joinToString { it.kind }
            }
        }
    }

    private fun publicGif(context: Context, proxy: String?): String {
        // Anonymous 0.3 s animated_gif regression fixture. No MediaStore or gallery writes.
        val input = InputParser.parse("https://x.com/i/status/2135034284188864958")
        val settings = DownloadSettings(mediaProxy = DownloadSettings.normalizeProxy(proxy))
        val source = DownloadEngine.resolveMedia(context, input, settings, DownloadJob("preview-gif-smoke")).single()
        check(source.isGif && URI(source.urls.single()).path.startsWith("/tweet_video/"))
        val folder = File(context.cacheDir, "test-public-animation")
        check(folder.mkdirs())
        try {
            var actual: EngineOutput? = null
            val file = DownloadEngine.downloadJob(context, input.url, folder, settings, "qa-anon-animation",
                onProgress = {}, onOutput = { actual = it }, selection = listOf(source.selectionKey)).single()
            check(actual?.isGif == true && actual?.file == file)
            val gif = GifConverter.convert(context, file, File(folder, "result.gif"),
                """{"fps":15,"width":720}""", {}, downloaded = true)
            val metadata = JSONObject(MotionPhotoConverter.run(context, "libffprobe.so",
                listOf("-v", "error", "-show_entries", "format=duration:stream=codec_name,nb_frames", "-of", "json", gif.absolutePath)))
            val stream = metadata.getJSONArray("streams").getJSONObject(0)
            val frames = stream.getInt("nb_frames")
            check(stream.getString("codec_name") == "gif" && frames > 1)
            return "Public animation selection, CDN transfer and GIF encoding, $frames frames"
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun engine(context: Context): String {
        val yt = YoutubeDL.getInstance()
        yt.init(context)
        val exe = File(context.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")
        val original = context.resources.openRawResource(R.raw.ytdlp).use { it.readBytes() }
        check(exe.isFile)
        exe.writeText("stale-qa-engine")
        BundledEngine.install(context)
        check(exe.readBytes().contentEquals(original))
        val req = YoutubeDLRequest(emptyList()).apply {
            addOption("--ignore-config")
            addOption("--version")
        }
        val version = yt.execute(req, "version-test", false).out.trim()
        check(version == "2026.12.12") { "Unexpected bundled yt-dlp version" }
        val list = YoutubeDLRequest("secret-x:111").apply {
            addOption("--ignore-config")
            addCommands(listOf("--no-plugin-dirs", "--plugin-dirs", BundledEngine.pluginRoot(context).absolutePath))
            addOption("--list-extractors")
        }
        val output = yt.execute(list, "plugin-test", false).out
        check(output.contains("secret-x:111"))
        return "Upgraded stale engine, yt-dlp $version and X plugin are runnable"
    }

    // Run only in the disposable QA app after selecting a synthetic export in DocumentsUI.
    private fun syncedFile(context: Context, mode: String): String {
        val site = AccountSite.YOUTUBE
        val expected = AccountCookies.parse(site, listOf("LOGIN_INFO", "SAPISID").joinToString("\n") {
            ".youtube.com\tTRUE\t/\tTRUE\t0\t$it\tqa-sync-updated"
        })
        val file = AccountStore.withCookieFile(context, site.platform) { temporary ->
            checkNotNull(temporary)
            check(temporary.readText() == expected.document)
            temporary
        }
        check(!file.exists())
        val status = when (mode) {
            "sync-updated" -> AccountStatus.LINKED
            "sync-fallback" -> AccountStatus.FALLBACK
            else -> AccountStatus.SAVED
        }
        check(AccountStore.status(context, site) == status)
        return "Scoped document sync, $mode and temporary file cleanup"
    }

    private fun accounts(context: Context): String {
        for (site in AccountSite.entries) {
            val records = if (site == AccountSite.BILI) listOf("SESSDATA") else listOf("LOGIN_INFO", "SAPISID")
            val domain = site.domain
            val synthetic = records.joinToString("\n") { ".$domain\tTRUE\t/\tTRUE\t0\t$it\tqa-test" }
            val cookies = AccountCookies.parse(site, synthetic)
            try {
                AccountStore.save(context, cookies)
                check(AccountStore.status(context, site) == AccountStatus.SAVED)
                val temporary = AccountStore.withCookieFile(context, site.platform) { file ->
                    checkNotNull(file)
                    check(file.readText() == cookies.document)
                    file
                }
                check(!temporary.exists())
                AccountStore.withCookieFile(context, Platform.TWITTER) { check(it == null) }
            } finally {
                AccountStore.remove(context, site)
            }
            check(AccountStore.status(context, site) == AccountStatus.ABSENT)
        }
        return "Android Keystore save, site isolation, temporary file cleanup, removal"
    }

    private fun gif(context: Context): String {
        YoutubeDL.getInstance().init(context)
        FFmpeg.getInstance().init(context)
        val video = File(context.cacheDir, "test-x-clip.mp4")
        val gif = File(context.cacheDir, "test-x-clip.gif")
        try {
            MotionPhotoConverter.run(context, "libffmpeg.so", listOf(
                "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc2=s=112x64:r=15:d=17",
                "-c:v", "mpeg4", "-an", video.absolutePath))
            GifConverter.convert(context, video, gif, """{"fps":15,"width":720}""", {}, downloaded = true)
            val detail = JSONObject(MotionPhotoConverter.run(context, "libffprobe.so",
                listOf("-v", "error", "-show_entries", "format=duration:stream=codec_name,width", "-of", "json", gif.absolutePath)))
            val duration = detail.getJSONObject("format").getDouble("duration")
            val stream = detail.getJSONArray("streams").getJSONObject(0)
            check(stream.getInt("width") == 112 && stream.getString("codec_name") == "gif")
            check(duration in 16.8..17.2)
            return "Complete downloaded animation, duration $duration seconds"
        } finally {
            video.delete()
            gif.delete()
        }
    }
}
