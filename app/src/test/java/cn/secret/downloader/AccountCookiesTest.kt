package cn.secret.downloader

import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AccountCookiesTest {
    @get:Rule val temp = TemporaryFolder()
    private val bili = AccountSite.BILI
    private val youtube = AccountSite.YOUTUBE
    private val session = "#HttpOnly_.bilibili.com\tTRUE\t/\tTRUE\t0\tSESSDATA\texample%2C%3D"
    private val login = ".youtube.com\tTRUE\t/\tTRUE\t0\tLOGIN_INFO\texample1"
    private val api = "www.youtube.com\tFALSE\t/\tTRUE\t0\tSAPISID\texample2"

    @Test fun verificationIncludesOnlyCookiesValidForTheOfficialCheckUrl() {
        val biliLogin = AccountCookies.parse(bili, "$session\nwww.bilibili.com\tFALSE\t/\tTRUE\t0\tpref\t1\n$login\n$api")
        assertEquals("SESSDATA=example%2C%3D", AccountVerification.header(biliLogin))
        val youtubeLogin = AccountCookies.parse(youtube, "$session\n$login\n$api")
        assertEquals("LOGIN_INFO=example1; SAPISID=example2", AccountVerification.header(youtubeLogin))
    }

    @Test fun noResponseOrUnknownBodyCannotInvalidateAnAccount() {
        val valid = AccountVerification.Result.VALID
        val invalid = AccountVerification.Result.INVALID
        val unknown = AccountVerification.Result.UNKNOWN
        assertEquals(valid, AccountVerification.parse(bili, """{"code":0,"data":{"isLogin":true}}"""))
        assertEquals(invalid, AccountVerification.parse(bili, """{"code":-101}"""))
        assertEquals(invalid, AccountVerification.parse(bili, """{"code":0,"data":{"isLogin":false}}"""))
        assertEquals(unknown, AccountVerification.parse(bili, """{"code":-412}"""))
        assertEquals(unknown, AccountVerification.parse(bili, ""))
        assertEquals(valid, AccountVerification.parse(youtube, """<script>{"LOGGED_IN": true}</script>"""))
        assertEquals(invalid, AccountVerification.parse(youtube, """{"LOGGED_IN":false}"""))
        assertEquals(unknown, AccountVerification.parse(youtube, "<html>Try later</html>"))
    }

    @Test fun onlyFirstPartySitesCanRequestTheCorrespondingAccount() {
        assertEquals(bili, AccountSite.forPlatform(Platform.BILIBILI))
        assertEquals(youtube, AccountSite.forPlatform(Platform.YOUTUBE))
        Platform.entries.filter { it !in setOf(Platform.BILIBILI, Platform.YOUTUBE) }.forEach {
            assertNull(AccountSite.forPlatform(it))
        }
    }

    @Test fun readsBomCrLfAndHttpOnlyWhilePreservingDomainAndPath() {
        val source = "\uFEFF# Netscape HTTP Cookie File\r\n$session\r\n" +
            "www.bilibili.com\tFALSE\t/\tFALSE\t0\tpref\t1\r\n$login\r\n$api"
        val cookies = AccountCookies.read(bili, source.byteInputStream())
        assertEquals("# Netscape HTTP Cookie File\n\n$session\nwww.bilibili.com\tFALSE\t/\tTRUE\t0\tpref\t1\n", cookies.document)
        assertFalse(cookies.toString().contains("example"))
    }

    @Test fun filtersThirdPartyLookalikeNarrowPathExpiredAndMalformedRecords() {
        val bad = listOf(
            ".google.com\tTRUE\t/\tTRUE\t0\tSID\tsecret",
            ".example.youtube.com\tTRUE\t/\tTRUE\t0\tSID\tsecret",
            ".youtube.com.evil.test\tTRUE\t/\tTRUE\t0\tSID\tsecret",
            ".youtube.com\tTRUE\t/login\tTRUE\t0\tSID\tsecret",
            ".youtube.com\tTRUE\t/\tTRUE\t100\tSID\tsecret",
            ".youtube.com\tTRUE\t/\tFALSE\t0\tSID\tsecret;injected",
            ".youtube.com\tTRUE\t/\tFALSE\t0\tSID\tsecret\textra",
            ".youtube.com\tTRUE\t/\tFALSE\t0\tbad name\tsecret"
        )
        val source = "$login\n$api\n" + bad.joinToString("\n")
        val result = AccountCookies.parse(youtube, source, 100)
        assertEquals("# Netscape HTTP Cookie File\n\n$login\n$api\n", result.document)
    }

    @Test fun youtubeRequiresActiveLoginInfoAndOneApiId() {
        for (name in listOf("SAPISID", "__Secure-1PAPISID", "__Secure-3PAPISID")) {
            AccountCookies.parse(youtube, "$login\n" + api.replace("SAPISID", name))
        }
        for (bad in listOf(login, api, "$login\n" + api.replace("\t0\t", "\t1\t"),
            "$login\n" + api.replace("www.youtube.com", "youtube.com"),
            "$login\n" + api.replace("www.youtube.com", "accounts.google.com"))) {
            val error = assertThrows(AccountIssue::class.java) { AccountCookies.parse(youtube, bad) }
            assertFalse(error.message!!.contains("example"))
        }
    }

    @Test fun biliRequiresValidSessionApplicableToApiSubdomain() {
        for (bad in listOf(session.replace(".bilibili.com", ".www.bilibili.com"),
            session.replace("TRUE\t/", "FALSE\t/"),
            session.replace("\t0\t", "\t100\t"),
            session.replace("\t0\t", "\twrong\t"),
            session.substringBeforeLast('\t') + "\t",
            "invalid", "$login\n$api")) {
            assertThrows(AccountIssue::class.java) { AccountCookies.parse(bili, bad, 100) }
        }
        AccountCookies.parse(bili, session.replace("\t0\t", "\t101\t"), 100)
    }

    @Test fun importSizeLimitIsEnforcedBeforeSaving() {
        val input = "$session\n#".plus("x".repeat(512 * 1024)).byteInputStream()
        assertThrows(AccountIssue::class.java) { AccountCookies.read(bili, input) }
    }

    @Test fun encryptedStoreUsesUniqueNonceAndAuthenticatesSiteAndContents() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val original = AccountSession(AccountCookies.parse(bili, session).document)
        val encrypted = AccountCipher.seal(bili, original, key)
        assertFalse(encrypted.contentEquals(AccountCipher.seal(bili, original, key)))
        assertEquals(original.document, AccountCipher.open(bili, encrypted, key).document)
        assertThrows(GeneralSecurityException::class.java) { AccountCipher.open(youtube, encrypted, key) }
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
        assertThrows(GeneralSecurityException::class.java) { AccountCipher.open(bili, encrypted, key) }
    }

    @Test fun privateCopiesAreSeparatedAndCleanedOnSuccessFailureAndRestart() {
        val cookies = AccountCookies.parse(bili, session)
        val files = AccountTempFiles()
        val cache = temp.newFolder()
        val stale = File(AccountTempFiles().prepare(cache), "session-stale.txt")
        stale.writeText("stale")
        val outer = files.use(cache, cookies) { first ->
            assertFalse(stale.exists())
            assertEquals(cookies.document, first.readText())
            lateinit var inner: File
            assertThrows(IOException::class.java) {
                files.use(cache, cookies) { second ->
                    inner = second
                    assertNotEquals(first, second)
                    assertTrue(first.exists())
                    throw IOException()
                }
            }
            assertFalse(inner.exists())
            assertTrue(first.exists())
            first
        }
        assertFalse(outer.exists())
    }
}
