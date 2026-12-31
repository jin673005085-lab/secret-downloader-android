package cn.secret.downloader

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

internal class AccountPanel(private val activity: Activity, private val theme: UiTheme) {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "platform-accounts") }
    private val states = mutableMapOf<AccountSite, AccountStatus>()
    private val labels = mutableMapOf<AccountSite, TextView>()
    private var dialog: AlertDialog? = null
    private var qr: BiliQrDialog? = null
    private var checking: DownloadJob? = null

    init {
        worker.execute { AccountStore.clearStaleFiles(activity.applicationContext) }
    }

    fun bind(card: LinearLayout) {
        card.tag = "platform_accounts"
        card.addView(label("平台登录", theme.text, bold = true).apply { textSize = 17f })
        for (site in AccountSite.entries) {
            val info = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(site.label, theme.text, bold = true))
                val status = label("正在检查…", theme.secondary).apply {
                    tag = "account_status_${site.platform}"
                    accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
                labels[site] = status
                addView(status)
            }
            val row = LinearLayout(activity).apply {
                tag = "account_${site.platform}"
                gravity = Gravity.CENTER_VERTICAL
                background = theme.control(theme.muted)
                val pad = theme.dp(12)
                setPadding(pad, pad, pad, pad)
                addView(siteIcon(site))
                addView(info, LinearLayout.LayoutParams(0, -2, 1f))
                addView(label("管理", theme.primaryText))
                addView(theme.icon(R.drawable.ic_chevron, theme.primaryText),
                    LinearLayout.LayoutParams(theme.dp(15), theme.dp(15)).apply { marginStart = theme.dp(2) })
                isFocusable = true
                setOnClickListener {
                    UiMotion.haptic(this)
                    manage(site)
                }
                UiMotion.press(this)
            }
            card.addView(row, spaced())
        }
        card.addView(label("登录信息在本机加密保存，仅用于对应平台的解析与下载。可用画质取决于账号权限。", theme.secondary), spaced())
        refresh()
    }

    private fun siteIcon(site: AccountSite) = when (site) {
        AccountSite.BILI -> theme.tile(R.drawable.ic_bili, activity.getColor(R.color.ui_tile_bili), 38)
        AccountSite.YOUTUBE -> theme.tile(R.drawable.ic_youtube, activity.getColor(R.color.ui_tile_youtube), 38)
    }

    private fun refresh() {
        worker.execute {
            val statuses = AccountSite.entries.associateWith { AccountStore.status(activity.applicationContext, it) }
            onScreen {
                states.putAll(statuses)
                for ((site, status) in statuses) {
                    labels[site]?.apply {
                        UiMotion.replace(this, status.label)
                        setTextColor(when (status) {
                            AccountStatus.SAVED, AccountStatus.LINKED -> theme.success
                            AccountStatus.STALE, AccountStatus.FALLBACK, AccountStatus.UNAVAILABLE -> theme.warning
                            AccountStatus.ABSENT, AccountStatus.PENDING -> theme.secondary
                        })
                    }
                }
            }
        }
    }

    private fun manage(site: AccountSite) {
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            val pad = theme.dp(UiTheme.DIALOG_PADDING)
            setPadding(pad, pad, pad, 0)
            addView(siteIcon(site))
            addView(label("${site.label}登录", theme.text, bold = true).apply { textSize = 19f })
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = theme.dp(UiTheme.DIALOG_PADDING)
            setPadding(pad, theme.dp(12), pad, 0)
        }
        fun choice(title: String, icon: Int, primary: Boolean = false, remove: Boolean = false, action: () -> Unit) {
            val fill = when {
                remove -> theme.errorSoft
                primary -> theme.primary
                else -> theme.muted
            }
            val ink = when {
                remove -> theme.error
                primary -> theme.onPrimary
                else -> theme.text
            }
            body.addView(theme.action(activity, title, icon, fill, ink) {
                dialog?.dismiss()
                action()
            }, spaced())
        }
        if (site == AccountSite.BILI) {
            body.addView(label("用哔哩哔哩 App 扫码确认。只有一部手机时，可选择本机截图扫码。", theme.secondary))
            choice("扫码登录", R.drawable.ic_qr, primary = true) {
                qr = BiliQrDialog(activity, theme) { confirmSave(it) }.also { it.show() }
            }
            body.addView(label("或导入登录文件", theme.text, bold = true),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = theme.dp(18) })
        }
        val state = states[site] ?: AccountStatus.ABSENT
        val linked = state.automatic
        val help = when (state) {
            AccountStatus.FALLBACK -> "上次未能同步，正在使用本机副本。请更新原文件或重新选择。"
            AccountStatus.UNAVAILABLE -> "文件不可用，本机副本已过期。请重新选择文件或授权。"
            AccountStatus.LINKED, AccountStatus.PENDING -> "检查登录和下载前会读取所选文件。再次导出时，请更新同一文件。"
            else -> "用常用浏览器登录，导出 ${site.domain} 的 Netscape 格式 cookies.txt。选好文件后，可开启自动同步。"
        }
        body.addView(label(help, theme.secondary), spaced())
        choice("在系统浏览器打开官网", R.drawable.ic_browser) { browser(site) }
        choice(if (linked) "重新选择 cookies.txt" else "导入 cookies.txt", R.drawable.ic_folder,
            primary = site == AccountSite.YOUTUBE) { pick(site) }
        if (state != AccountStatus.ABSENT) {
            choice("检查登录状态", R.drawable.ic_check) { verify(site) }
            if (linked) choice("关闭自动同步", R.drawable.ic_link) {
                runAction("未能关闭自动同步，请重试", { AccountStore.stop(activity.applicationContext, site) }) {
                    refresh()
                    activity.notice(theme, "已关闭自动同步，保留本机加密副本", success = true)
                }
            }
            choice("解除本机授权", R.drawable.ic_close, remove = true) {
                dialog = AlertDialog.Builder(activity)
                    .setTitle("解除${site.label}授权？")
                    .setMessage("将停止此平台的自动同步并删除本机保存的登录信息。原文件不受影响。已开始的任务可能继续使用原授权。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("解除") { _, _ ->
                        runAction("未能解除授权，请重试", { AccountStore.remove(activity.applicationContext, site) }) {
                            refresh()
                            activity.notice(theme, "已解除${site.label}本机授权", success = true)
                        }
                    }.create().also { it.showPanel(theme) }
            }
        }
        dialog = AlertDialog.Builder(activity)
            .setCustomTitle(header)
            .setView(ScrollView(activity).apply { addView(body) })
            .setNegativeButton("关闭", null).create().also { it.showPanel(theme) }
    }

    private fun verify(site: AccountSite) {
        val job = DownloadJob("check-" + site.name)
        checking = job
        val progress = AlertDialog.Builder(activity)
            .setTitle(site.label + "登录")
            .setView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(theme.dp(24), theme.dp(18), theme.dp(24), theme.dp(4))
                addView(android.widget.ProgressBar(activity), LinearLayout.LayoutParams(theme.dp(24), theme.dp(24))
                    .apply { marginEnd = theme.dp(12) })
                addView(label("正在向官网确认登录状态…", theme.secondary))
            })
            .setNegativeButton("取消") { _, _ -> cancelCheck() }
            .setOnCancelListener { cancelCheck() }.create().also { it.showPanel(theme) }
        dialog = progress
        worker.execute {
            val result = AccountStore.checkLogin(activity.applicationContext, site, job)
            val storage = AccountStore.status(activity.applicationContext, site)
            onScreen {
                if (checking !== job) return@onScreen
                checking = null
                progress.dismiss()
                states[site] = storage
                val failed = storage == AccountStatus.FALLBACK || storage == AccountStatus.UNAVAILABLE
                val message = when {
                    storage == AccountStatus.UNAVAILABLE -> storage.label
                    failed -> "同步异常 · 本机副本${result.label}"
                    storage.automatic -> "自动同步 · ${result.label}"
                    else -> result.label
                }
                labels[site]?.apply {
                    UiMotion.replace(this, message)
                    setTextColor(when {
                        failed || result == AccountVerification.Result.INVALID -> theme.warning
                        result == AccountVerification.Result.VALID -> theme.success
                        else -> theme.secondary
                    })
                }
                activity.notice(theme, site.label + " · " + message,
                    success = !failed && result == AccountVerification.Result.VALID)
            }
        }
    }

    private fun cancelCheck() {
        val job = checking ?: return
        checking = null
        Thread(job::cancel, "cancel-account-check").start()
    }

    private fun browser(site: AccountSite) {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(site.loginUrl)).addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            // Prefer the system browser instead of handing a verified link to the site's native app.
            view.selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
            activity.startActivity(view)
        } catch (_: ActivityNotFoundException) {
            view.selector = null
            runCatching { activity.startActivity(Intent.createChooser(view, "选择常用浏览器")) }
                .onFailure { toast("没有可用的系统浏览器") }
        } catch (_: SecurityException) {
            toast("无法打开系统浏览器")
        }
    }

    @Suppress("DEPRECATION")
    private fun pick(site: AccountSite) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        runCatching { activity.startActivityForResult(intent, site.pickerCode) }
            .onFailure { toast("无法打开系统文件选择器") }
    }

    fun result(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        val site = AccountSite.entries.firstOrNull { it.pickerCode == requestCode } ?: return false
        if (resultCode != Activity.RESULT_OK) return true
        val uri = data?.data
        if (uri?.scheme != "content") {
            toast("请从系统文件选择器选择 cookies.txt")
            return true
        }
        runAction("无法读取文件，请重新选择", {
            activity.contentResolver.openInputStream(uri)?.use { AccountCookies.read(site, it) }
                ?: throw AccountIssue("无法读取文件，请重新选择")
        }) { cookies -> confirmSave(cookies, uri) }
        return true
    }

    private fun confirmSave(cookies: AccountCookies, source: Uri? = null) {
        val name = cookies.site.label
        fun save(link: Uri?) {
            runAction("本机无法加密保存授权，请重试", { AccountStore.save(activity.applicationContext, cookies, link) }) {
                refresh()
                val message = if (link != null) "$name 已开启自动同步" else "已保存 $name 授权，下次解析生效"
                activity.notice(theme, message, success = true)
            }
        }
        val prompt = AlertDialog.Builder(activity)
            .setTitle("保存 $name 授权？")
            .setNegativeButton("取消", null)
        if (source != null) {
            prompt.setMessage("仅使用本人账号。将加密保存 $name 登录信息，替换原有授权。\n\n自动同步会保留对此文件的只读权限，在检查登录和下载前读取 $name 记录。读取失败时使用上次有效副本。请妥善保管原文件。\n\n仅导入一次会关闭此平台的自动同步。")
                .setNeutralButton("仅导入一次") { _, _ -> save(null) }
                .setPositiveButton("自动同步") { _, _ -> save(source) }
        } else {
            prompt.setMessage("仅使用本人账号。将加密保存 $name 登录信息，替换原有授权并关闭此平台的文件同步。")
                .setPositiveButton("保存授权") { _, _ -> save(null) }
        }
        dialog = prompt.create().also { it.showPanel(theme) }
        dialog?.setOnDismissListener { dialog = null }
    }

    private fun <T> runAction(failure: String, action: () -> T, complete: (T) -> Unit) {
        worker.execute {
            try {
                val result = action()
                onScreen { complete(result) }
            } catch (error: Exception) {
                val message = (error as? AccountIssue)?.message ?: failure
                onScreen { toast(message) }
            }
        }
    }

    private fun onScreen(action: () -> Unit) = activity.runOnUiThread {
        if (!activity.isFinishing && !activity.isDestroyed) action()
    }

    fun pause() { qr?.pause() }

    fun resume() { qr?.resume() }

    fun close() {
        cancelCheck()
        qr?.dismiss()
        qr = null
        dialog?.dismiss()
        dialog = null
        worker.shutdownNow()
    }

    private fun label(title: String, color: Int, bold: Boolean = false) = TextView(activity).apply {
        text = title
        setTextColor(color)
        textSize = if (bold) UiTheme.BODY else UiTheme.LABEL
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun spaced() = LinearLayout.LayoutParams(-1, -2).apply { topMargin = theme.dp(UiTheme.SMALL_GAP) }
    private fun toast(message: String) = activity.notice(theme, message)
}
