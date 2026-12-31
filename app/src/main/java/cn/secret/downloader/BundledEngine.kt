package cn.secret.downloader

import android.content.Context
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** The library unpacks yt-dlp only on first install. Refresh it on an in-place APK upgrade too. */
internal object BundledEngine {
    fun pluginRoot(context: Context) = File(context.noBackupFilesDir, "x-plugins")

    fun install(context: Context) {
        val executable = File(context.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")
        replaceIfChanged(executable) { context.resources.openRawResource(R.raw.ytdlp) }
        val plugin = File(pluginRoot(context), "builtin/yt_dlp_plugins/extractor/x_resolver.py")
        replaceIfChanged(plugin) { context.assets.open("x_resolver.py") }
    }

    internal fun replaceIfChanged(target: File, source: () -> InputStream) {
        val digest = source().use(::sha256)
        if (target.isFile && target.inputStream().use(::sha256).contentEquals(digest)) return
        val directory = requireNotNull(target.parentFile)
        check(directory.isDirectory || directory.mkdirs()) { "无法创建下载引擎目录" }
        val temp = File.createTempFile("engine-", ".tmp", directory)
        try {
            source().use { input -> temp.outputStream().use { output ->
                input.copyTo(output)
                output.fd.sync()
            } }
            check(temp.inputStream().use(::sha256).contentEquals(digest)) { "下载引擎校验失败，请重装更新包" }
            check(temp.renameTo(target)) { "无法更新下载引擎，请检查存储空间" }
        } finally {
            temp.delete()
        }
    }

    private fun sha256(input: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val block = ByteArray(32 * 1024)
        while (true) {
            val count = input.read(block)
            if (count < 0) break
            digest.update(block, 0, count)
        }
        return digest.digest()
    }
}
