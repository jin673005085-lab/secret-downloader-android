package cn.secret.downloader

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.view.View
import android.widget.ImageView
import kotlin.math.roundToInt

/** Shared visual tokens; colors resolve through values / values-night. */
class UiTheme(private val context: Context) {
    val background = context.getColor(R.color.ui_background)
    val surface = context.getColor(R.color.ui_surface)
    val muted = context.getColor(R.color.ui_surface_muted)
    val track = context.getColor(R.color.ui_track)
    val edge = context.getColor(R.color.ui_edge)
    private val shadow = context.getColor(R.color.ui_shadow)
    val text = context.getColor(R.color.ui_text)
    val secondary = context.getColor(R.color.ui_text_secondary)
    val primary = context.getColor(R.color.ui_primary)
    val primaryText = context.getColor(R.color.ui_primary_text)
    val onPrimary = context.getColor(R.color.ui_on_primary)
    val primarySoft = context.getColor(R.color.ui_primary_soft)
    val success = context.getColor(R.color.ui_success)
    val successSoft = context.getColor(R.color.ui_success_soft)
    val warning = context.getColor(R.color.ui_warning)
    val warningSoft = context.getColor(R.color.ui_warning_soft)
    val error = context.getColor(R.color.ui_error)
    val errorSoft = context.getColor(R.color.ui_error_soft)

    fun dp(value: Int) = (context.resources.displayMetrics.density * value).roundToInt()
    fun shape(color: Int, radius: Int = CARD_RADIUS) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    fun panel() = shape(surface).apply { setStroke(1, edge) }

    fun lift(view: View, amount: Int = CARD_ELEVATION) {
        view.elevation = dp(amount).toFloat()
        if (Build.VERSION.SDK_INT >= 28) {
            view.outlineAmbientShadowColor = shadow
            view.outlineSpotShadowColor = shadow
        }
    }

    fun icon(drawable: Int, tint: Int = secondary) = ImageView(context).apply {
        setImageResource(drawable)
        imageTintList = ColorStateList.valueOf(tint)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun tile(drawable: Int, color: Int, size: Int = 30) = icon(drawable, android.graphics.Color.WHITE).apply {
        background = shape(color, (size * .31f).roundToInt())
        scaleType = ImageView.ScaleType.FIT_CENTER
        val inset = dp((size * .18f).roundToInt())
        setPadding(inset, inset, inset, inset)
        layoutParams = android.widget.LinearLayout.LayoutParams(dp(size), dp(size)).apply { marginEnd = dp(10) }
    }

    fun control(color: Int, radius: Int = CONTROL_RADIUS) = StateListDrawable().apply {
        fun highlighted() = shape(color, radius).apply {
            setStroke(dp(FOCUS_STROKE), if (color == primary) onPrimary else primary)
        }
        addState(intArrayOf(android.R.attr.state_focused), highlighted())
        addState(intArrayOf(android.R.attr.state_pressed), highlighted())
        addState(intArrayOf(), shape(color, radius))
    }

    companion object {
        const val CARD_RADIUS = 21
        const val CONTROL_RADIUS = 14
        const val PILL_RADIUS = 100
        const val PAGE_PADDING = 20
        const val CARD_PADDING = 18
        const val CARD_GAP = 14
        const val SMALL_GAP = 8
        const val TOUCH_TARGET = 48
        const val TAB_HEIGHT = 64
        const val PRIMARY_ACTION = 50
        const val CONTROL_PADDING = 16
        const val DIALOG_PADDING = 24
        const val PILL_PADDING_X = 12
        const val PILL_PADDING_Y = 6
        const val PROGRESS_HEIGHT = 6
        const val LINE_GAP = 4
        const val FOCUS_STROKE = 2
        const val CARD_ELEVATION = 3
        const val ACTION_ELEVATION = 2
        const val TITLE = 30f
        const val HEADING = 22f
        const val BODY = 15f
        const val LABEL = 13f
        const val NUMBER = 38f
        const val SPRING_DAMPING = 0.55f
        const val SPRING_STIFFNESS = 400f
        const val PRESS_X = 0.96f
        const val PRESS_Y = 0.94f
        const val ENTRY_OFFSET = 16
        const val ENTRY_STAGGER_MS = 50L
    }
}
