package cn.secret.downloader

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class AccountQrLoginTest {
    private val key = "1234567890abcdef1234567890abcdef"
    private val scan = "https://account.bilibili.com/h5/account-h5/auth/scan-web?navhide=1&qrcode_key=$key"
    private val code = BiliQrLogin.Code(scan, key)
    private val session = "SESSDATA=example%2C%3D; Path=/; Domain=.bilibili.com; Secure; HttpOnly"
    private val ticket = "https://passport.biligame.com/x/passport-login/web/crossDomain?ticket=example"
    private fun generation(url: String) =
        BiliQrLogin.Reply("""{"code":0,"data":{"qrcode_key":"$key","url":"$url"}}""")
    private fun reply(state: Int, url: String = "", headers: List<String> = emptyList()) =
        BiliQrLogin.Reply("""{"code":0,"data":{"code":$state,"url":"$url"}}""", headers)

    @Test fun qrOnlyDisplaysMatchingHttpsBilibiliCode() {
        val generated = BiliQrLogin { uri ->
            assertEquals("https://passport.bilibili.com/x/passport-login/web/qrcode/generate", uri.toString())
            generation(scan)
        }.generate()
        assertEquals(scan, generated.url)
        assertEquals(key, generated.key)
        listOf(scan.replace("https", "http"), scan.replace(".com", ".com.evil.test"),
            scan.replace("account.bilibili.com", "a@account.bilibili.com"),
            scan.replace("scan-web", "other"), scan.replace(key, "different"),
            "$scan&qrcode_key=changed").forEach { unsafe ->
            assertThrows(IllegalArgumentException::class.java) { BiliQrLogin { generation(unsafe) }.generate() }
        }
    }

    @Test fun noSessionBeforeExplicitMobileConfirmation() {
        for ((state, expected) in mapOf(86101 to BiliQrLogin.State.Waiting, 86090 to BiliQrLogin.State.Scanned,
            86038 to BiliQrLogin.State.Expired)) {
            val result = BiliQrLogin { uri ->
                assertEquals("https://passport.bilibili.com/x/passport-login/web/qrcode/poll?qrcode_key=$key", uri.toString())
                reply(state, ticket, listOf(session))
            }.poll(code)
            assertSame(expected, result)
        }
        assertThrows(AccountIssue::class.java) { BiliQrLogin { reply(42, ticket, listOf(session)) }.poll(code) }
    }

    @Test fun acceptsOnlyBiliSessionCookiesOnConfirmation() {
        val result = BiliQrLogin { reply(0, headers = listOf(session,
            "other=discard; Path=/; Domain=.bilibili.com", "bili_jct=discard; Domain=.example.test; Path=/")) }
            .poll(code) as BiliQrLogin.State.Confirmed
        assertEquals(AccountSite.BILI, result.cookies.site)
        assertTrue(result.cookies.document.contains("SESSDATA\texample%2C%3D"))
        assertFalse(result.cookies.document.contains("discard"))
        for (invalid in listOf(session.replace(".bilibili.com", ".example.test"), session.replace("Path=/", "Path=/user"),
            "$session; Max-Age=0")) {
            assertThrows(AccountIssue::class.java) { BiliQrLogin { reply(0, headers = listOf(invalid)) }.poll(code) }
        }
    }

    @Test fun supportsOfficialTicketExchangeAndRestrictsRedirects() {
        val calls = mutableListOf<URI>()
        val login = BiliQrLogin(verifyCallback = { true }) { uri ->
            calls += uri
            if (calls.size == 1) reply(0, ticket) else BiliQrLogin.Reply("", listOf(session))
        }
        assertTrue(login.poll(code) is BiliQrLogin.State.Confirmed)
        assertEquals(2, calls.size)
        assertEquals(ticket, calls.last().toString())
        for (url in listOf(ticket.replace("https", "http"), ticket.replace(".com/", ".com.evil.test/"),
            ticket.replace(".com/", ".com:8443/"), ticket.replace("crossDomain", "other"),
            ticket.replace("ticket=", "other="), ticket.replace("passport.", "other@passport."))) {
            var requests = 0
            val invalid = BiliQrLogin {
                requests++
                reply(0, url)
            }
            assertThrows(AccountIssue::class.java) { invalid.poll(code) }
            assertEquals(1, requests)
        }
        var count = 0
        val redirect = BiliQrLogin {
            if (++count == 1) reply(0, ticket) else BiliQrLogin.Reply("", location = "https://example.test/")
        }
        assertThrows(AccountIssue::class.java) { redirect.poll(code) }
        assertEquals(2, count)
    }

    @Test fun loginCallbackRequiresConfirmationAtDestination() {
        val old = "https://passport.bilibili.com/crossDomain?SESSDATA=example%252C%253D&other=ignored"
        for (valid in listOf(true, false)) {
            for (callback in listOf(old, ticket)) {
                var requests = 0
                var checks = 0
                val client = BiliQrLogin(verifyCallback = {
                    checks++
                    assertTrue(it.document.contains(".bilibili.com\tTRUE\t/\tTRUE\t0\tSESSDATA\texample%2C%3D"))
                    assertFalse(it.document.contains("ignored"))
                    valid
                }) { u ->
                    if (++requests == 1) reply(0, callback) else {
                        assertEquals(ticket, u.toString())
                        BiliQrLogin.Reply("", listOf(session.replace(".bilibili.com", ".biligame.com")))
                    }
                }
                if (valid) assertTrue(client.poll(code) is BiliQrLogin.State.Confirmed)
                else assertThrows(AccountIssue::class.java) { client.poll(code) }
                assertEquals(1, checks)
                assertEquals(if (callback == old) 1 else 2, requests)
            }
        }
    }

    @Test fun malformedCallbackNeverNavigatedOrSaved() {
        for (bad in listOf("$ticket&SESSDATA=bad", "$ticket&ticket=again", "$ticket#ref",
                ticket.replace("ticket=example", "SESSDATA=first&SESSDATA=second"),
                ticket.replace("ticket=example", "SESSDATA=bad%0Asecond"), "$ticket%GG")) {
            var requests = 0
            val login = BiliQrLogin(verifyCallback = { error("unexpected validation") }) {
                requests++
                reply(0, bad)
            }
            assertThrows(AccountIssue::class.java) { login.poll(code) }
            assertEquals(1, requests)
        }
    }
}
