package cn.secret.downloader

import android.content.Context
import java.net.URI

data class DownloadSettings(val quality: String = "best", val threads: Int = 4, val mediaProxy: String? = null) {
    init {
        require(quality in QUALITIES) { "不支持的下载规格" }
        require(threads in 1..16) { "线程数需要在 1 到 16 之间" }
        require(mediaProxy == normalizeProxy(mediaProxy)) { "请使用有效的 HTTP 代理地址" }
    }

    fun save(context: Context) {
        context.getSharedPreferences("download_settings", Context.MODE_PRIVATE).edit()
            .putString("quality", quality)
            .putInt("threads", threads)
            .putString("media_proxy", mediaProxy)
            .apply()
    }

    companion object {
        val QUALITIES = listOf("best", "2160", "1440", "1080", "720", "480")
        val QUALITY_LABELS = listOf("可用最高规格（默认）", "2160P / 4K", "1440P / 2K", "1080P", "720P", "480P")

        fun normalizeProxy(text: String?): String? {
            val value = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val uri = runCatching { URI(if ("://" in value) value else "http://$value") }.getOrNull()
            require(uri != null && uri.scheme.equals("http", true) && !uri.host.isNullOrEmpty() &&
                uri.port in 1..65535 && uri.rawUserInfo == null && uri.rawQuery == null &&
                uri.rawFragment == null && uri.rawPath.orEmpty() in setOf("", "/")) {
                "请输入 HTTP 代理的主机和端口，请勿填写账号或密码"
            }
            return URI("http", null, uri.host, uri.port, null, null, null).toASCIIString()
        }

        fun load(context: Context): DownloadSettings {
            val prefs = context.getSharedPreferences("download_settings", Context.MODE_PRIVATE)
            val quality = prefs.getString("quality", "best")?.takeIf { it in QUALITIES } ?: "best"
            val proxy = runCatching { normalizeProxy(prefs.getString("media_proxy", null)) }.getOrNull()
            return DownloadSettings(quality, prefs.getInt("threads", 4).coerceIn(1, 16), proxy)
        }
    }
}
