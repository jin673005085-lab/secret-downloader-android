package cn.secret.downloader

import java.io.IOException
import java.io.InputStream
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class AccountSessionsTest {
    private val bili = AccountSite.BILI
    private val youtube = AccountSite.YOUTUBE
    private val source = "content://provider.test/document/one"
    private val session = ".bilibili.com\tTRUE\t/\tTRUE\t0\tSESSDATA\tsynthetic"
    private val youtubeLogin = ".youtube.com\tTRUE\t/\tTRUE\t0\tLOGIN_INFO\ttest1\n" +
        ".youtube.com\tTRUE\t/\tTRUE\t0\tSAPISID\ttest2"
    private val original = AccountCookies.parse(bili, session)
    private val changed = AccountCookies.parse(bili, session + "2")
    private val files = FakeFiles()
    private val sessions = AccountSessions(files)

    private class FakeFiles : AccountFiles {
        val saved = mutableMapOf<AccountSite, AccountSession>()
        val grants = mutableSetOf<String>()
        var deny = false
        var readOnly = false
        var reads = 0
        var writes = 0
        var provider: () -> String? = { null }

        override fun read(site: AccountSite) = saved[site]
        override fun write(site: AccountSite, session: AccountSession?) {
            if (readOnly) throw IOException()
            writes++
            if (session == null) saved.remove(site) else saved[site] = session
        }
        override fun granted(source: String) = source in grants
        override fun retain(source: String) {
            if (deny) throw SecurityException(source)
            grants.add(source)
        }
        override fun release(source: String) { grants.remove(source) }
        override fun open(source: String): InputStream? {
            reads++
            return provider()?.byteInputStream()
        }
    }

    @Test fun readsLatestExportOnEveryUseButNotStatusAndAvoidsRedundantWrites() {
        sessions.save(original, source)
        files.provider = { "$youtubeLogin\n${changed.document}" }
        assertEquals(AccountStatus.LINKED, sessions.status(bili))
        assertEquals(0, files.reads)
        assertEquals(changed.document, sessions.load(bili)?.document)
        assertEquals(changed.document, files.read(bili)?.document)
        assertNull(sessions.load(youtube))
        assertEquals(changed.document, sessions.load(bili)?.document)
        assertEquals(2, files.reads)
        assertEquals(2, files.writes)
    }

    @Test fun invalidUnreadableOversizedAndRestoredFilesKeepLastValidCopy() {
        sessions.save(original, source)
        for (bad in listOf(null, "", youtubeLogin, session.replace("\t0\t", "\t1\t"), "x".repeat(524289))) {
            files.provider = { bad }
            assertEquals(original.document, sessions.load(bili)?.document)
            assertEquals(AccountStatus.FALLBACK, sessions.status(bili))
            assertEquals(original.document, files.saved[bili]?.document)
        }
        files.provider = { throw SecurityException(source) }
        assertEquals(original.document, sessions.load(bili)?.document)
        assertEquals(2, files.writes)
        files.provider = { changed.document }
        assertEquals(changed.document, AccountSessions(files).load(bili)?.document)
        assertEquals(AccountStatus.LINKED, sessions.status(bili))
    }

    @Test fun losingPersistentGrantNeverOpensFileUntilReauthorized() {
        sessions.save(original, source)
        files.grants.clear()
        files.provider = { changed.document }
        assertEquals(AccountStatus.FALLBACK, sessions.status(bili))
        assertEquals(original.document, sessions.load(bili)?.document)
        assertEquals(0, files.reads)
        sessions.save(changed, source)
        assertEquals(AccountStatus.LINKED, sessions.status(bili))
        assertEquals(changed.document, sessions.load(bili)?.document)
    }

    @Test fun anExpiredCopyCanStillRefreshAndCannotBeUsedOnFailure() {
        files.saved[bili] = AccountSession(session.replace("\t0\t", "\t1\t"), source)
        files.retain(source)
        assertEquals(AccountStatus.PENDING, sessions.status(bili))
        files.provider = { throw IOException(source) }
        val failure = assertThrows(AccountIssue::class.java) { sessions.load(bili) }
        assertFalse(failure.message!!.contains(source))
        assertEquals(AccountStatus.UNAVAILABLE, sessions.status(bili))
        files.provider = { changed.document }
        assertEquals(changed.document, sessions.load(bili)?.document)
        assertEquals(AccountStatus.LINKED, sessions.status(bili))
    }

    @Test fun aSharedGrantIsReleasedOnlyWhenItsLastSiteStops() {
        sessions.save(original, source)
        sessions.save(AccountCookies.parse(youtube, youtubeLogin), source)
        sessions.stop(bili)
        assertEquals(setOf(source), files.grants)
        assertEquals(AccountStatus.SAVED, sessions.status(bili))
        assertEquals(original.document, sessions.load(bili)?.document)
        assertEquals(0, files.reads)
        files.provider = { "$youtubeLogin\n$session" }
        assertEquals(AccountCookies.parse(youtube, youtubeLogin).document, sessions.load(youtube)?.document)
        sessions.remove(youtube)
        assertTrue(files.grants.isEmpty())
        assertNull(sessions.load(youtube))
        assertEquals(1, files.reads)
    }

    @Test fun replacingAFileAndThenSavingAnUnlinkedLoginReleasesBothGrants() {
        sessions.save(original, source)
        sessions.save(original, source + "2")
        assertEquals(setOf(source + "2"), files.grants)
        sessions.save(changed, null)
        assertTrue(files.grants.isEmpty())
        assertEquals(changed.document, sessions.load(bili)?.document)
        assertEquals(0, files.reads)
    }

    @Test fun deniedGrantOrFailedWritePreservesPriorLinkAndDoesNotLeakANewGrant() {
        sessions.save(original, source)
        files.deny = true
        val failure = assertThrows(AccountIssue::class.java) { sessions.save(changed, source + "2") }
        assertFalse(failure.message!!.contains(source))
        files.deny = false
        files.readOnly = true
        assertThrows(IOException::class.java) { sessions.save(changed, source + "2") }
        assertEquals(setOf(source), files.grants)
        assertEquals(original.document, files.saved[bili]?.document)
    }

    @Test fun aLateProviderResponseCannotOverwriteRemovalManualLoginOrStop() {
        sessions.save(original, source)
        files.provider = { sessions.stop(bili); changed.document }
        assertEquals(original.document, sessions.load(bili)?.document)
        assertEquals(AccountStatus.SAVED, sessions.status(bili))
        sessions.save(original, source)
        files.provider = { sessions.save(original, null); changed.document }
        assertEquals(original.document, sessions.load(bili)?.document)
        assertTrue(files.grants.isEmpty())
        sessions.save(original, source)
        files.provider = { sessions.remove(bili); changed.document }
        assertNull(sessions.load(bili))
        assertTrue(files.grants.isEmpty())
        assertEquals(AccountStatus.ABSENT, sessions.status(bili))
    }

    @Test fun encryptedRecordProtectsFileReferenceAndNeverPassesItToTheEngine() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val linked = AccountSession(original.document, source, true)
        val encrypted = AccountCipher.seal(bili, linked, key)
        assertFalse(encrypted.toString(Charsets.UTF_8).contains(source))
        val restored = AccountCipher.open(bili, encrypted, key)
        assertEquals(source, restored.source)
        assertTrue(restored.failed)
        assertEquals(original.document, restored.valid(bili)?.document)
        assertFalse(restored.toString().contains(source))
        assertThrows(GeneralSecurityException::class.java) { AccountCipher.open(youtube, encrypted, key) }
    }
}
