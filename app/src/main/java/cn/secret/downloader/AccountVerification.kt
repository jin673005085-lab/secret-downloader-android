package cn.secret.downloader

import org.json.JSONObject
import javax.net.ssl.HttpsURLConnection

/** One explicit, non-redirecting read at the selected platform. Never log the request or body. */
internal object AccountVerification {
    enum class Result(val label: String) {
        VALID("登录有效"), INVALID("登录已失效，请重新授权"), UNKNOWN("暂时无法检查，已保留授权")
    }

    private val loggedIn = Regex(""""LOGGED_IN"\s*:\s*(true|false)""")

    fun check(cookies: AccountCookies, settings: DownloadSettings, job: DownloadJob): Result {
        val site = cookies.site
        val url = when (site) {
            AccountSite.BILI -> "https://api.bilibili.com/x/web-interface/nav"
            AccountSite.YOUTUBE -> "https://www.youtube.com/feed/subscriptions"
        }
        val proxy = settings.mediaProxy.takeIf { site == AccountSite.YOUTUBE }
        val connection = DownloadEngine.connection(url, emptyMap(), proxy) as HttpsURLConnection
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.setRequestProperty("Cookie", header(cookies))
        if (site == AccountSite.BILI) connection.setRequestProperty("Referer", "https://www.bilibili.com/")
        try {
            job.add(connection)
            job.check()
            if (connection.responseCode != 200) return Result.UNKNOWN
            val body = StringBuilder()
            val block = CharArray(8192)
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (body.length < 1024 * 1024) {
                    job.check()
                    val n = reader.read(block)
                    if (n <= 0) break
                    val start = (body.length - 64).coerceAtLeast(0)
                    body.append(block, 0, n)
                    if (site == AccountSite.YOUTUBE && loggedIn.find(body, start) != null) break
                }
            }
            return parse(site, body.toString())
        } finally {
            job.remove(connection)
            connection.disconnect()
        }
    }

    internal fun header(cookies: AccountCookies): String {
        val site = cookies.site
        val domains = when (site) {
            AccountSite.BILI -> setOf(".bilibili.com")
            AccountSite.YOUTUBE -> setOf(".youtube.com", ".www.youtube.com", "www.youtube.com")
        }
        return cookies.document.lineSequence().mapNotNull { line ->
            val fields = line.removePrefix("#HttpOnly_").split('\t')
            if (fields.size != 7 || fields[0] !in domains) null else fields[5] + "=" + fields[6]
        }.joinToString("; ")
    }

    internal fun parse(site: AccountSite, body: String): Result {
        val ok = when (site) {
            AccountSite.BILI -> {
                val json = runCatching { JSONObject(body) }.getOrNull() ?: return Result.UNKNOWN
                when (json.optInt("code", 1)) {
                    -101 -> false
                    0 -> json.optJSONObject("data")?.opt("isLogin") as? Boolean
                    else -> null
                }
            }
            AccountSite.YOUTUBE -> loggedIn.find(body)?.groupValues?.get(1)?.toBooleanStrictOrNull()
        }
        return when (ok) {
            true -> Result.VALID
            false -> Result.INVALID
            else -> Result.UNKNOWN
        }
    }
}
