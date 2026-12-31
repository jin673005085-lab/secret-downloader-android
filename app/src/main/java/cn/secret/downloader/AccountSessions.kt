package cn.secret.downloader

import java.io.InputStream

internal enum class AccountStatus(val label: String, val automatic: Boolean = false) {
    ABSENT("未授权"), SAVED("已保存授权"), STALE("需更新"),
    LINKED("已开启自动同步", true), PENDING("自动同步 · 等待更新", true),
    FALLBACK("文件异常 · 使用本机副本", true), UNAVAILABLE("文件异常 · 请重新选择", true)
}

// Keep the grant and the last usable export in a single encrypted, atomic record. The
// document may have expired since the last read, but its source can still refresh it.
internal class AccountSession(
    val document: String, val source: String? = null, val failed: Boolean = false,
) {
    fun valid(site: AccountSite): AccountCookies? = try {
        AccountCookies.parse(site, document)
    } catch (_: AccountIssue) {
        null
    }
}

internal interface AccountFiles {
    fun read(site: AccountSite): AccountSession?
    fun write(site: AccountSite, session: AccountSession?)
    fun granted(source: String): Boolean
    fun retain(source: String)
    fun release(source: String)
    fun open(source: String): InputStream?
}

/** No files are opened by a status refresh. Only an explicit check or download reads a linked export. */
internal class AccountSessions(private val files: AccountFiles) {
    private val revisions = mutableMapOf<AccountSite, Any>()

    @Synchronized
    fun status(site: AccountSite): AccountStatus {
        return try {
            val session = files.read(site) ?: return AccountStatus.ABSENT
            val valid = session.valid(site) != null
            val source = session.source
            when {
                source == null -> if (valid) AccountStatus.SAVED else AccountStatus.STALE
                session.failed || !files.granted(source) ->
                    if (valid) AccountStatus.FALLBACK else AccountStatus.UNAVAILABLE
                valid -> AccountStatus.LINKED
                else -> AccountStatus.PENDING
            }
        } catch (_: Exception) {
            AccountStatus.STALE
        }
    }

    @Synchronized
    fun save(cookies: AccountCookies, source: String?) {
        val site = cookies.site
        val previous = runCatching { files.read(site)?.source }.getOrNull()
        val needsGrant = source != null && !files.granted(source)
        if (source != null && needsGrant) {
            try {
                files.retain(source)
            } catch (_: Exception) {
                throw AccountIssue("此文件不支持长期读取，请改选本机文件或仅导入一次")
            }
        }
        try {
            commit(site, AccountSession(cookies.document, source))
        } catch (error: Exception) {
            if (needsGrant) releaseUnused(source)
            throw error
        }
        if (previous != source) releaseUnused(previous)
    }

    @Synchronized
    fun stop(site: AccountSite) {
        val current = files.read(site) ?: return
        val previous = current.source ?: return
        commit(site, AccountSession(current.document))
        releaseUnused(previous)
    }

    @Synchronized
    fun remove(site: AccountSite) {
        val previous = runCatching { files.read(site)?.source }.getOrNull()
        commit(site, null)
        releaseUnused(previous)
    }

    private fun commit(site: AccountSite, session: AccountSession?) {
        files.write(site, session)
        revisions[site] = Any()
    }

    private fun releaseUnused(source: String?) {
        if (source == null) return
        // A single export can be linked separately to both accounts. A grant is per URI, not per site.
        runCatching {
            if (AccountSite.entries.none { files.read(it)?.source == source }) files.release(source)
        }
    }

    fun load(site: AccountSite): AccountCookies? {
        val (previous, revision) = synchronized(this) {
            val session = files.read(site) ?: return null
            session to revisions[site]
        }
        val source = previous.source ?: return previous.valid(site)
        // A provider can block. Never hold the lock across its read, or let a late result
        // restore a revoked grant, overwrite a manual login or undo a subsequent refresh.
        val fresh = try {
            if (!files.granted(source)) null else files.open(source)?.use { AccountCookies.read(site, it) }
        } catch (_: Exception) {
            null
        }
        return synchronized(this) {
            val current = when {
                revision !== revisions[site] -> files.read(site) ?: return null
                fresh == null -> if (previous.failed) previous else AccountSession(previous.document, source, true)
                previous.failed || previous.document != fresh.document -> AccountSession(fresh.document, source)
                else -> previous
            }
            if (revision === revisions[site] && current !== previous) commit(site, current)
            current.valid(site) ?: throw AccountIssue("自动同步未取得有效登录信息，请在「平台登录」重新选择文件或授权")
        }
    }
}
