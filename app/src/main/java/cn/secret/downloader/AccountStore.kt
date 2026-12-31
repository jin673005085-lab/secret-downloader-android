package cn.secret.downloader

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** All keystore and file access is made by background workers. */
private class AndroidAccountFiles(private val context: Context) : AccountFiles {
    private val resolver = context.contentResolver
    private fun uri(source: String) = Uri.parse(source).also { require(it.scheme == "content") }
    override fun granted(source: String): Boolean {
        val target = uri(source)
        return resolver.persistedUriPermissions.any { it.uri == target && it.isReadPermission }
    }
    override fun retain(source: String) =
        resolver.takePersistableUriPermission(uri(source), Intent.FLAG_GRANT_READ_URI_PERMISSION)
    override fun release(source: String) =
        resolver.releasePersistableUriPermission(uri(source), Intent.FLAG_GRANT_READ_URI_PERMISSION)
    override fun open(source: String) = resolver.openInputStream(uri(source))

    private val provider = "AndroidKeyStore"
    private fun AccountSite.alias() = "downloader.session.v1.$domain"
    private fun store(site: AccountSite) =
        AtomicFile(File(context.noBackupFilesDir, site.alias()))

    private fun keyStore() = KeyStore.getInstance(provider).apply { load(null) }

    private fun newKey(site: AccountSite): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, provider)
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        generator.init(KeyGenParameterSpec.Builder(site.alias(), purposes)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return generator.generateKey()
    }

    override fun write(site: AccountSite, session: AccountSession?) {
        val file = store(site)
        if (session == null) {
            file.delete()
            keyStore().deleteEntry(site.alias())
            check(!file.baseFile.exists())
            return
        }
        val key = keyStore().getKey(site.alias(), null) as? SecretKey ?: newKey(site)
        val encrypted = AccountCipher.seal(site, session, key)
        val stream = file.startWrite()
        try {
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    override fun read(site: AccountSite): AccountSession? {
        val file = store(site)
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        val key = keyStore().getKey(site.alias(), null) as? SecretKey ?: error("密钥不可用")
        return AccountCipher.open(site, file.readFully(), key)
    }
}

internal object AccountStore {
    private var sessions: AccountSessions? = null
    @Synchronized
    private fun sessions(context: Context) = sessions
        ?: AccountSessions(AndroidAccountFiles(context.applicationContext)).also { sessions = it }

    fun save(context: Context, cookies: AccountCookies, source: Uri? = null) =
        sessions(context).save(cookies, source?.toString())
    fun remove(context: Context, site: AccountSite) = sessions(context).remove(site)
    fun stop(context: Context, site: AccountSite) = sessions(context).stop(site)
    fun status(context: Context, site: AccountSite) = sessions(context).status(site)

    fun checkLogin(context: Context, site: AccountSite, job: DownloadJob): AccountVerification.Result {
        val cookies = try { sessions(context).load(site) } catch (_: Exception) { null }
            ?: return AccountVerification.Result.INVALID
        return try {
            AccountVerification.check(cookies, DownloadSettings.load(context), job)
        } catch (_: Exception) {
            AccountVerification.Result.UNKNOWN
        }
    }

    // The downloader requires a path. Keep one private, temporary copy per invocation.
    private val temporary = AccountTempFiles()

    fun clearStaleFiles(context: Context) = temporary.prepare(context.cacheDir)

    fun <T> withCookieFile(context: Context, platform: Platform, action: (File?) -> T): T {
        val site = AccountSite.forPlatform(platform) ?: return action(null)
        val cookies = try {
            sessions(context).load(site)
        } catch (issue: AccountIssue) {
            throw issue
        } catch (_: Exception) {
            throw AccountIssue("无法读取本机登录信息，请在「平台登录」重新授权或解除授权")
        }
        if (cookies == null) return action(null)
        return temporary.use(context.cacheDir, cookies, action)
    }
}

internal object AccountCipher {
    private const val AES_GCM = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12

    fun seal(site: AccountSite, session: AccountSession, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == IV_BYTES)
        cipher.updateAAD(site.domain.toByteArray())
        val clear = if (session.source == null) session.document else JSONObject()
            .put("document", session.document).put("source", session.source).put("failed", session.failed).toString()
        return cipher.iv + cipher.doFinal(clear.toByteArray())
    }

    fun open(site: AccountSite, bytes: ByteArray, key: SecretKey): AccountSession {
        require(bytes.size > IV_BYTES + 16)
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV_BYTES))
        cipher.updateAAD(site.domain.toByteArray())
        val clear = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).toString(Charsets.UTF_8)
        // Existing one-time imports and QR logins contain only the normalized Netscape document.
        if (!clear.startsWith("{")) return AccountSession(clear)
        val payload = JSONObject(clear)
        return AccountSession(payload.getString("document"), payload.getString("source"), payload.getBoolean("failed"))
    }
}

internal class AccountTempFiles {
    private var initialized = false

    @Synchronized
    fun prepare(cache: File): File {
        val dir = File(cache, "account-sessions-v1")
        dir.mkdirs()
        // Clean copies left by a killed process only once, before this process starts any downloads.
        if (!initialized) {
            dir.listFiles()?.filter { it.isFile && it.name.startsWith("session-") }?.forEach { it.delete() }
            initialized = true
        }
        return dir
    }

    fun <T> use(cache: File, cookies: AccountCookies, action: (File) -> T): T {
        val file = File.createTempFile("session-", ".txt", prepare(cache))
        try {
            file.writeText(cookies.document)
            return action(file)
        } finally {
            if (!file.delete() && file.exists()) runCatching { file.writeText("") }
        }
    }
}
