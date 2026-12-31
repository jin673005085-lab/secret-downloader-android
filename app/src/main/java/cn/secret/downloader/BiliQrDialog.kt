package cn.secret.downloader

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.IOException

internal class BiliQrDialog(
    private val activity: Activity,
    private val theme: UiTheme,
    private val confirm: (AccountCookies) -> Unit
) {
    private val image = ImageView(activity).apply {
        contentDescription = "哔哩哔哩登录二维码"
        isSaveEnabled = false
    }
    private val status = TextView(activity).apply {
        textSize = UiTheme.LABEL
        setTextColor(theme.primaryText)
        gravity = Gravity.CENTER
    }
    private val instructions = TextView(activity).apply {
        textSize = UiTheme.BODY
        setTextColor(theme.text)
    }
    private lateinit var dialog: AlertDialog
    private var job: DownloadJob? = null
    @Volatile private var paused = false
    private var pending: AccountCookies? = null
    private var expiresAt = 0L
    private var screenshotEnabled = false

    fun show() {
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = theme.dp(UiTheme.DIALOG_PADDING)
            setPadding(pad, theme.dp(12), pad, 0)
            addView(instructions)
            addView(image, LinearLayout.LayoutParams(-1, theme.dp(224)).apply { topMargin = theme.dp(12) })
            addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = theme.dp(8) })
        }
        dialog = AlertDialog.Builder(activity)
            .setTitle("哔哩哔哩扫码登录")
            .setView(ScrollView(activity).apply { addView(body) })
            .setNegativeButton("取消", null)
            .setNeutralButton("本机截图扫码", null)
            .setPositiveButton("刷新二维码", null)
            .setOnDismissListener { cancel() }
            .create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.showPanel(theme)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            screenshotEnabled = true
            dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            instructions.text = "本次已允许截图。请手动截图，打开哔哩哔哩的「扫一扫」从相册识别，确认后返回本页。请删除截图，切勿分享。"
            it.visibility = View.GONE
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { start() }
        start()
    }

    fun pause() {
        if (!dialog.isShowing) return
        paused = true
        protect()
        image.visibility = View.INVISIBLE
    }

    fun resume() {
        if (!dialog.isShowing || !paused) return
        paused = false
        val ready = pending
        if (expiresAt != 0L && SystemClock.elapsedRealtime() >= expiresAt) {
            pending = null
            image.setImageDrawable(null)
            status.text = "二维码已过期，请刷新后再扫"
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).visibility = View.VISIBLE
        } else if (ready != null) {
            dismiss()
            confirm(ready)
        } else {
            image.visibility = View.VISIBLE
            if (image.drawable != null) {
                if (screenshotEnabled) instructions.text = "已返回扫码登录，请等待哔哩哔哩确认。请删除刚才的截图，切勿分享。"
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).visibility = View.VISIBLE
            }
        }
    }

    private fun protect() {
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).visibility = View.GONE
    }

    fun dismiss() {
        cancel()
        dialog.dismiss()
    }

    private fun cancel() {
        pending = null
        expiresAt = 0L
        image.setImageDrawable(null)
        val previous = job ?: return
        job = null
        Thread(previous::cancel, "end-bilibili-login").start()
    }

    private fun start() {
        cancel()
        protect()
        screenshotEnabled = false
        instructions.text = "请本人用哔哩哔哩 App 扫码并确认授权此应用解析和下载视频。只有一台设备时，可允许本次截图扫码。请勿分享二维码。"
        image.visibility = View.VISIBLE
        val current = DownloadJob("bilibili-login")
        job = current
        status.text = "正在获取二维码…"
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).visibility = View.GONE
        Thread({
            try {
                current.addThread(Thread.currentThread())
                val client = BiliQrLogin.online(current)
                val code = client.generate()
                val bitmap = encode(code.url)
                val deadline = SystemClock.elapsedRealtime() + 180_000
                post(current) {
                    expiresAt = deadline
                    image.setImageBitmap(bitmap)
                    if (!paused) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).visibility = View.VISIBLE
                    status.text = "等待扫码"
                }
                var retries = 0
                while (SystemClock.elapsedRealtime() < deadline) {
                    Thread.sleep(2500)
                    current.check()
                    if (paused || SystemClock.elapsedRealtime() >= deadline) continue
                    val state = try { client.poll(code) } catch (e: IOException) {
                        if (++retries > 2) throw e
                        post(current) { status.text = "连接中断，正在重试…" }
                        continue
                    }
                    retries = 0
                    when (state) {
                        BiliQrLogin.State.Waiting -> post(current) { status.text = "等待扫码" }
                        BiliQrLogin.State.Scanned -> post(current) {
                            protect()
                            image.setImageDrawable(null)
                            status.text = "已扫码，请在哔哩哔哩 App 中确认"
                        }
                        BiliQrLogin.State.Expired -> break
                        is BiliQrLogin.State.Confirmed -> {
                            post(current) {
                                if (paused) pending = state.cookies else {
                                    dismiss()
                                    confirm(state.cookies)
                                }
                            }
                            return@Thread
                        }
                    }
                }
                retry(current, "二维码已过期，请刷新后再扫")
            } catch (e: Exception) {
                retry(current, (e as? AccountIssue)?.message ?: "暂时无法登录，请检查网络或改用文件导入")
            } finally {
                current.removeThread(Thread.currentThread())
            }
        }, "bilibili-login").start()
    }

    private fun post(current: DownloadJob, action: () -> Unit) = activity.runOnUiThread {
        if (job === current && dialog.isShowing && !activity.isDestroyed && !activity.isFinishing) action()
    }

    private fun retry(current: DownloadJob, message: String) = post(current) {
        protect()
        image.setImageDrawable(null)
        status.text = message
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).visibility = View.VISIBLE
    }

    private fun encode(url: String): Bitmap {
        val side = 640
        val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, side, side)
        val pixels = IntArray(side * side) { if (matrix[it % side, it / side]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
    }
}
