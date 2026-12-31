package cn.secret.downloader

import java.net.HttpCookie
import java.net.URI
import java.net.URLDecoder
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

/** A new, user-initiated Bilibili web login. No browser profile or WebView is involved. */
internal class BiliQrLogin(
    private val verifyCallback: (AccountCookies) -> Boolean = { false },
    private val fetch: (URI) -> Reply
) {
    class Reply(val body: String, val headers: List<String> = emptyList(), val location: String? = null) {
        fun data(): JSONObject {
            val json = JSONObject(body)
            if (json.optInt("code", -1) != 0) throw AccountIssue("哔哩哔哩暂时无法登录，请稍后重试")
            return json.getJSONObject("data")
        }
    }

    class Code(val url: String, val key: String)
    sealed class State {
        object Waiting : State()
        object Scanned : State()
        object Expired : State()
        class Confirmed(val cookies: AccountCookies) : State()
    }

    fun generate(): Code {
        val data = fetch(URI("$BASE/qrcode/generate")).data()
        val key = data.getString("qrcode_key")
        val url = URI(data.getString("url"))
        val scan = when (url.host) {
            "account.bilibili.com" -> url.rawPath == "/h5/account-h5/auth/scan-web"
            "passport.bilibili.com" -> url.rawPath == "/h5-app/passport/login/scan"
            else -> false
        }
        require(scan && url.isSecure() && keyPattern.matches(key))
        require(url.rawQuery?.split('&')?.filter { it.startsWith("qrcode_key=") } == listOf("qrcode_key=$key"))
        return Code(url.toASCIIString(), key)
    }

    fun poll(code: Code): State {
        require(keyPattern.matches(code.key))
        val reply = fetch(URI("$BASE/qrcode/poll?qrcode_key=${code.key}"))
        val data = reply.data()
        return when (data.getInt("code")) {
            86101 -> State.Waiting
            86090 -> State.Scanned
            86038 -> State.Expired
            0 -> State.Confirmed(confirmed(reply.headers, data.optString("url")))
            else -> throw AccountIssue("本次登录未完成，请重新扫码")
        }
    }

    private fun URI.isSecure() =
        scheme == "https" && port in listOf(-1, 443) && userInfo == null && fragment == null

    private fun confirmed(headers: List<String>, callback: String): AccountCookies {
        val cookies = StringBuilder()
        fun receive(values: List<String>, domain: String = "bilibili.com"): AccountCookies? {
            val now = System.currentTimeMillis() / 1000
            for (value in values) {
                val cookie = runCatching { HttpCookie.parse(value).single() }.getOrNull() ?: continue
                if (cookie.name !in allowedNames || cookie.domain?.removePrefix(".") != domain ||
                    cookie.path != "/" || cookie.hasExpired() || cookie.maxAge == 0L) continue
                val expiry = if (cookie.maxAge < 0) 0L else now + cookie.maxAge
                cookies.append("#HttpOnly_.bilibili.com\tTRUE\t/\tTRUE\t$expiry\t${cookie.name}\t${cookie.value}\n")
            }
            return try { AccountCookies.parse(AccountSite.BILI, cookies.toString(), now) }
            catch (_: AccountIssue) { null }
        }

        receive(headers)?.let { return it }
        // Only a confirmed, first-party poll can enter this exchange. A callback from
        // the game's passport endpoint must be validated at the destination before storage.
        fun checked(value: AccountCookies): AccountCookies {
            if (!verifyCallback(value)) throw AccountIssue("哔哩哔哩暂时无法确认授权，原登录信息已保留")
            return value
        }
        fun invalid(): Nothing = throw AccountIssue("哔哩哔哩未返回可用授权，请改用文件导入")
        var next = callback
        repeat(2) {
            if (next.length !in 1..8192) invalid()
            val uri = runCatching { URI(next) }.getOrNull() ?: invalid()
            if (!uri.isSecure() || uri.host !in ticketHosts ||
                uri.rawPath !in setOf("/x/passport-login/web/crossDomain", "/crossDomain")) invalid()
            val fields = uri.rawQuery.orEmpty().split('&').groupBy(
                { it.substringBefore('=') }, { it.substringAfter('=', "") })
            if ("ticket" !in fields) {
                // Some confirmed web logins still return the fields in the callback.
                // Parse them in memory, without navigating to a URL carrying login data.
                val rows = fields.filterKeys { it in allowedNames }.map { (name, values) ->
                    val raw = values.singleOrNull() ?: invalid()
                    val value = URLDecoder.decode(raw, "UTF-8")
                    if (value.isEmpty() || value.any { it !in '!'..'~' || it == ';' }) invalid()
                    "#HttpOnly_.bilibili.com\tTRUE\t/\tTRUE\t0\t$name\t$value\n"
                }
                return checked(AccountCookies.parse(AccountSite.BILI, rows.joinToString("")))
            }
            if (fields["ticket"]?.singleOrNull().isNullOrEmpty() || fields.keys.any { it in allowedNames }) invalid()
            val reply = fetch(uri)
            receive(reply.headers)?.let { return checked(it) }
            if (uri.host == "passport.biligame.com")
                receive(reply.headers, "biligame.com")?.let { return checked(it) }
            next = reply.location.orEmpty()
        }
        invalid()
    }

    companion object {
        private const val BASE = "https://passport.bilibili.com/x/passport-login/web"
        private val keyPattern = Regex("[A-Za-z0-9_-]{16,128}")
        private val ticketHosts = setOf("passport.bilibili.com", "passport.biligame.com")
        private val allowedNames = setOf("SESSDATA", "bili_jct", "DedeUserID", "DedeUserID__ckMd5")

        fun online(job: DownloadJob) = BiliQrLogin(verifyCallback = { cookies ->
            AccountVerification.check(cookies, DownloadSettings(), job) == AccountVerification.Result.VALID
        }) { uri ->
            job.check()
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.readTimeout = 8000
            connection.connectTimeout = 8000
            connection.setRequestProperty("Referer", "https://www.bilibili.com/")
            connection.setRequestProperty("User-Agent", "SecretDownloader (Android; personal video downloader)")
            try {
                job.add(connection)
                val status = connection.responseCode
                if (status !in 200..399) throw AccountIssue("哔哩哔哩暂时无法登录，请稍后重试")
                val headers = connection.headerFields.filterKeys { it.equals("Set-Cookie", true) }.values.flatten()
                val body = if (status == 200 && uri.rawPath.contains("/qrcode/")) {
                    connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } else ""
                Reply(body, headers, connection.getHeaderField("Location"))
            } finally {
                job.remove(connection)
                connection.disconnect()
            }
        }
    }
}
