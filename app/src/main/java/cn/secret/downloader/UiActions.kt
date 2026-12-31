package cn.secret.downloader

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** A purely local hint. The full parser, including user plugins, still decides on submission. */
internal fun linkSource(text: CharSequence): String? {
    if (text.length !in 8..8192) return null
    val parsed = try { InputParser.parse(text.toString()) } catch (_: IllegalArgumentException) { return null }
    return when (parsed.platform) {
        Platform.BILIBILI -> "哔哩哔哩"
        Platform.YOUTUBE -> "YouTube"
        Platform.TWITTER -> "X"
        Platform.DOUYIN -> "抖音"
        Platform.TIKTOK -> "TikTok"
        Platform.INSTAGRAM -> "Instagram"
        Platform.PORNHUB -> "Pornhub"
        Platform.PLUGIN -> null
    }
}

/** A single focus target keeps the icon and label centered at any text size. */
internal fun UiTheme.action(
    context: Context, title: String, symbol: Int, fill: Int = muted, ink: Int = text,
    invoke: () -> Unit
) = LinearLayout(context).apply {
    gravity = Gravity.CENTER
    background = control(fill)
    minimumHeight = dp(UiTheme.PRIMARY_ACTION)
    setPadding(dp(8), dp(8), dp(8), dp(8))
    contentDescription = title
    isFocusable = true
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.Button"
        }
    }
    addView(icon(symbol, ink), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(7) })
    addView(TextView(context).apply {
        text = title
        textSize = UiTheme.BODY
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        setTextColor(ink)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(-2, -2))
    setOnClickListener { UiMotion.haptic(this); invoke() }
    UiMotion.press(this)
}

internal fun AlertDialog.showPanel(theme: UiTheme) {
    window?.setBackgroundDrawable(theme.panel())
    show()
    val width = context.resources.displayMetrics.widthPixels - 2 * theme.dp(UiTheme.PAGE_PADDING)
    window?.setLayout(minOf(theme.dp(440), width), -2)
}

/** Brief, non-modal feedback above navigation and the keyboard. Only one notice is shown. */
internal fun Activity.notice(theme: UiTheme, message: String, success: Boolean = false) {
    if (isFinishing || isDestroyed) return
    val host = findViewById<FrameLayout>(android.R.id.content)
    if (host == null || !host.isShown) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        return
    }
    host.findViewWithTag<View>("action_notice")?.let { host.removeView(it) }
    val notice = LinearLayout(this).apply {
        tag = "action_notice"
        background = theme.panel()
        gravity = Gravity.CENTER_VERTICAL
        val pad = theme.dp(14)
        setPadding(pad, pad, pad, pad)
        addView(theme.icon(if (success) R.drawable.ic_check else R.drawable.ic_info,
            if (success) theme.success else theme.primaryText),
            LinearLayout.LayoutParams(theme.dp(21), theme.dp(21)).apply { marginEnd = theme.dp(9) })
        addView(TextView(context).apply {
            text = message
            textSize = UiTheme.BODY
            setTextColor(theme.text)
            maxWidth = theme.dp(360)
        })
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setOnClickListener { host.removeView(this) }
        theme.lift(this, 7)
    }
    val insets = host.rootWindowInsets
    val bottom = if (Build.VERSION.SDK_INT >= 30) {
        insets?.getInsets(WindowInsets.Type.ime() or WindowInsets.Type.systemBars())?.bottom
    } else {
        @Suppress("DEPRECATION")
        insets?.systemWindowInsetBottom
    } ?: 0
    val bar = host.findViewWithTag<View>("bottom_tabs")
    val gap = theme.dp(UiTheme.PAGE_PADDING)
    host.addView(notice, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
        setMargins(gap, gap, gap, gap + maxOf(bottom, bar?.takeIf { it.isShown }?.height ?: 0))
    })
    val animate = UiMotion.enabled(notice)
    if (animate) {
        notice.translationY = theme.dp(10).toFloat()
        notice.alpha = 0f
        notice.animate().translationY(0f).alpha(1f).setDuration(170).start()
    }
    val delay = if (Build.VERSION.SDK_INT >= 29) {
        getSystemService(AccessibilityManager::class.java)?.getRecommendedTimeoutMillis(
            3200, AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_ICONS)
    } else null
    notice.postDelayed({
        if (notice.parent !== host) return@postDelayed
        if (!animate) host.removeView(notice) else {
            notice.animate().alpha(0f).translationY(theme.dp(6).toFloat()).setDuration(130)
                .withEndAction { host.removeView(notice) }.start()
        }
    }, (delay ?: 3200).toLong())
}
