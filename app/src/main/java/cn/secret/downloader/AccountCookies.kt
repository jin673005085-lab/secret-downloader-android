package cn.secret.downloader

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale

internal enum class AccountSite(
    val platform: Platform,
    val label: String,
    val domain: String,
    val loginUrl: String,
    val pickerCode: Int
) {
    BILI(Platform.BILIBILI, "哔哩哔哩", "bilibili.com", "https://passport.bilibili.com/login", 6204),
    YOUTUBE(Platform.YOUTUBE, "YouTube", "youtube.com", "https://www.youtube.com/signin", 6205);

    companion object {
        fun forPlatform(platform: Platform) = entries.firstOrNull { it.platform == platform }
    }
}

/** Only these messages are safe to show. Parsers and network errors may include credentials. */
internal class AccountIssue(message: String) : IllegalArgumentException(message)

/** Normalized Netscape cookie jar for one site. Never include the contents in toString or logs. */
internal class AccountCookies private constructor(val site: AccountSite, val document: String) {
    companion object {
        private const val MAX_BYTES = 512 * 1024
        private val cookieName = Regex("[A-Za-z0-9._-]{1,128}")
        private val youtubeIds = setOf("SAPISID", "__Secure-1PAPISID", "__Secure-3PAPISID")

        fun read(site: AccountSite, input: InputStream): AccountCookies {
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val length = input.read(buffer)
                if (length < 0) break
                if (bytes.size() + length > MAX_BYTES) {
                    throw AccountIssue("文件超过 512 KB，请仅导出所选网站的 cookies.txt")
                }
                bytes.write(buffer, 0, length)
            }
            return parse(site, bytes.toString("UTF-8"))
        }

        fun parse(site: AccountSite, source: String, now: Long = System.currentTimeMillis() / 1000): AccountCookies {
            val rows = linkedMapOf<Pair<String, String>, String>()
            val login = mutableSetOf<String>()
            for (line in source.removePrefix("\uFEFF").lineSequence()) {
                val httpOnly = line.startsWith("#HttpOnly_")
                if (line.isBlank() || (!httpOnly && line.startsWith('#'))) continue
                val fields = line.removePrefix("#HttpOnly_").split('\t', limit = 8)
                if (fields.size != 7) continue
                val domain = fields[0].lowercase(Locale.ROOT)
                val host = domain.removePrefix(".")
                if (host != site.domain && host != "www.${site.domain}") continue
                val subdomains = domain.startsWith(".")
                if (fields[1] != (if (subdomains) "TRUE" else "FALSE")) continue
                if (fields[2] != "/" || (fields[3] != "TRUE" && fields[3] != "FALSE")) continue
                val expiry = fields[4].ifEmpty { "0" }.toLongOrNull() ?: continue
                if (expiry != 0L && expiry <= now) continue
                val name = fields[5]
                val value = fields[6]
                if (!cookieName.matches(name) || value.isEmpty() || value.length > 16384 ||
                    value.any { it !in '!'..'~' || it == ';' }) continue

                // Do not widen the original domain, path or protocol when loading the file.
                val prefix = if (httpOnly) "#HttpOnly_" else ""
                rows[domain to name] = "$prefix$domain\t${fields[1]}\t/\tTRUE\t$expiry\t$name\t$value\n"
                // Bilibili uses api.bilibili.com. YouTube uses www.youtube.com.
                if (domain == ".${site.domain}" || (site == AccountSite.YOUTUBE && host == "www.${site.domain}")) {
                    login += name
                }
            }
            if (rows.isEmpty()) throw AccountIssue("未找到有效的${site.label}记录，请选择未过期的 Netscape 格式 cookies.txt")
            when (site) {
                AccountSite.BILI -> if ("SESSDATA" !in login) {
                    throw AccountIssue("缺少有效的 .bilibili.com 登录记录 SESSDATA，请重新登录后导出")
                }
                AccountSite.YOUTUBE -> if ("LOGIN_INFO" !in login || login.none(youtubeIds::contains)) {
                    throw AccountIssue("YouTube 登录信息不完整或已过期，请登录后重新导出 youtube.com 的 cookies.txt")
                }
            }
            return AccountCookies(site, "# Netscape HTTP Cookie File\n\n" + rows.values.joinToString(""))
        }
    }
}
