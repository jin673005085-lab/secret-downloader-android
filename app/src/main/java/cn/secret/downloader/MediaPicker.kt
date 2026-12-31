package cn.secret.downloader

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.ThumbnailUtils
import android.provider.MediaStore
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.abs

internal class MediaPicker(private val activity: Activity, private val theme: UiTheme) {
    private val thumbnails = Executors.newFixedThreadPool(2)
    private val previews = Executors.newFixedThreadPool(2)
    private var picker: AlertDialog? = null
    private var enlarged: Dialog? = null
    private fun dp(value: Int) = theme.dp(value)

    fun show(items: List<MediaSource>, onSelected: (List<String>) -> Unit): AlertDialog {
        val rows = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        val boxes = ArrayList<CheckBox>(items.size)
        items.forEachIndexed { index, item ->
            val name = "${index + 1}. ${item.kind}"
            val row = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val thumb = ImageView(activity).apply {
                tag = "media_thumb_$index"
                background = theme.shape(theme.muted, 10)
                clipToOutline = true
                setImageResource(android.R.drawable.ic_menu_gallery)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            row.addView(FrameLayout(activity).apply {
                addView(thumb, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                if (item.isGif) addView(TextView(activity).apply {
                    tag = "media_gif_badge_$index"
                    text = "GIF"
                    textSize = 10f
                    setTextColor(Color.WHITE)
                    setPadding(dp(4), dp(2), dp(4), dp(2))
                    background = theme.shape(0xB3000000.toInt(), 4)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                    bottomMargin = dp(4); marginEnd = dp(4)
                })
            }, LinearLayout.LayoutParams(dp(64), dp(64)))
            val box = CheckBox(activity).apply {
                tag = "media_check_$index"
                text = name
                isChecked = true
                minimumHeight = dp(48)
                setTextColor(theme.text)
            }
            row.addView(box, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
            rows.addView(row, MATCH_PARENT, WRAP_CONTENT)
            if (items.size > 1 || item.previewCandidates.isNotEmpty() || (item.isGif && item.urls.isNotEmpty())) {
                thumb.contentDescription = "预览 $name"
                thumb.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                thumb.setOnClickListener { enlarge(items, boxes, index) }
                load(item, 192, { picker?.isShowing == true }) { bitmap ->
                    if (bitmap != null) {
                        thumb.scaleType = ImageView.ScaleType.CENTER_CROP
                        thumb.setImageBitmap(bitmap)
                    } else thumb.contentDescription = "缩略图不可用，点按重试预览 $name"
                }
            }
            boxes.add(box)
        }
        val counter = TextView(activity).apply {
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.text)
        }
        val toggle = TextView(activity).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(theme.primaryText)
            minimumHeight = dp(48)
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener {
                val select = boxes.any { !it.isChecked }
                boxes.forEach { it.isChecked = select }
            }
        }
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(10), 0)
            addView(counter, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(toggle)
        }
        return AlertDialog.Builder(activity).setCustomTitle(header)
            .setView(ScrollView(activity).apply { addView(rows) })
            .setNegativeButton("取消", null)
            .setPositiveButton("下载所选") { _, _ ->
                val selection = items.filterIndexed { index, _ -> boxes[index].isChecked }.map { it.selectionKey }
                if (selection.isNotEmpty()) onSelected(selection)
            }.create().also { dialog ->
                picker = dialog
                dialog.setOnDismissListener {
                    enlarged?.dismiss()
                    thumbnails.shutdownNow()
                    previews.shutdownNow()
                }
                dialog.show()
                val download = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                fun updateCount() {
                    val n = boxes.count { it.isChecked }
                    download.isEnabled = n > 0
                    counter.text = "选择下载内容  $n / ${items.size}"
                    toggle.text = if (n == items.size) "取消全选" else "全选"
                }
                boxes.forEach { box -> box.setOnCheckedChangeListener { _, _ -> updateCount() } }
                updateCount()
            }
    }

    private fun enlarge(items: List<MediaSource>, boxes: List<CheckBox>, start: Int) {
        val dialog = Dialog(activity).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        val image = ImageView(activity).apply {
            tag = "media_enlarged_preview"
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val status = TextView(activity).apply {
            gravity = Gravity.CENTER
            setTextColor(0xFFE0E6EF.toInt())
            textSize = 13f
        }
        val title = TextView(activity).apply {
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val dots = LinearLayout(activity).apply {
            if (items.size in 2..10) repeat(items.size) {
                addView(View(activity), LinearLayout.LayoutParams(dp(5), dp(5)).apply { marginEnd = dp(4) })
            }
        }
        val select = TextView(activity).apply {
            tag = "media_preview_selection"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(14), 0, dp(14), 0)
        }
        val caption = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(32), dp(14), dp(12))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, 0xC0000000.toInt()))
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(title)
                addView(dots, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(7) })
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(select, LinearLayout.LayoutParams(WRAP_CONTENT, dp(44)))
        }
        val content = FrameLayout(activity).apply {
            background = theme.shape(0xFF12161E.toInt(), 22)
            clipToOutline = true
            addView(image, MATCH_PARENT, MATCH_PARENT)
            addView(status, MATCH_PARENT, MATCH_PARENT)
            addView(caption, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        }
        var index = start
        var pending: Future<*>? = null
        var generation = 0
        fun updateButton() {
            val checked = boxes[index].isChecked
            select.text = if (checked) "✓ 已选择" else "选择此项"
            select.setTextColor(if (checked) theme.onPrimary else theme.text)
            select.background = theme.control(if (checked) theme.primary else theme.surface, UiTheme.PILL_RADIUS)
            select.isSelected = checked
        }
        fun showItem(at: Int) {
            pending?.cancel(true)
            val request = ++generation
            index = (at + items.size) % items.size
            val item = items[index]
            title.text = "${item.kind} · ${index + 1} / ${items.size}"
            image.contentDescription = title.text
            image.setImageDrawable(null)
            status.visibility = View.VISIBLE
            status.text = "正在加载预览…"
            updateButton()
            for (i in 0 until dots.childCount) {
                val dot = dots.getChildAt(i)
                dot.background = theme.shape(if (i == index) Color.WHITE else 0x80FFFFFF.toInt(), 4)
                dot.layoutParams = dot.layoutParams.apply { width = dp(if (i == index) 17 else 5) }
            }
            pending = load(item, 1280, {
                request == generation && picker?.isShowing == true && dialog.isShowing
            }) { bitmap ->
                if (bitmap == null) status.text = "暂无预览，仍可勾选下载"
                else {
                    image.setImageBitmap(bitmap)
                    status.visibility = View.GONE
                }
            }
        }
        select.setOnClickListener { boxes[index].toggle(); updateButton() }
        fun control(icon: Int, label: String, gravity: Int, action: () -> Unit) {
            val button = theme.icon(icon, 0xFF16202F.toInt()).apply {
                contentDescription = label
                background = theme.control(0xF5FFFFFF.toInt(), 24)
                setPadding(dp(11), dp(11), dp(11), dp(11))
                if (gravity and Gravity.START == Gravity.START && icon == R.drawable.ic_chevron) rotation = 180f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                setOnClickListener { action() }
            }
            content.addView(button, FrameLayout.LayoutParams(dp(44), dp(44), gravity).apply {
                setMargins(dp(10), dp(10), dp(10), dp(10))
            })
        }
        control(R.drawable.ic_close, "关闭预览", Gravity.TOP or Gravity.END) { dialog.dismiss() }
        if (items.size > 1) {
            control(R.drawable.ic_chevron, "上一项", Gravity.CENTER_VERTICAL or Gravity.START) { showItem(index - 1) }
            control(R.drawable.ic_chevron, "下一项", Gravity.CENTER_VERTICAL or Gravity.END) { showItem(index + 1) }
            dialog.setOnKeyListener { _, key, event ->
                if (key !in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)) false
                else {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                        showItem(index + if (key == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1)
                    true
                }
            }
            var downX = 0f
            var downY = 0f
            image.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y }
                    MotionEvent.ACTION_UP -> {
                        val dx = event.x - downX
                        if (abs(dx) > dp(44) && abs(dx) > abs(event.y - downY))
                            showItem(index + if (dx < 0) 1 else -1)
                        else view.performClick()
                    }
                }
                true
            }
        }
        dialog.setContentView(content)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.setOnDismissListener {
            pending?.cancel(true)
            if (enlarged === dialog) enlarged = null
        }
        val screen = activity.resources.configuration
        enlarged = dialog
        dialog.show()
        dialog.window?.setLayout(dp(minOf(620, screen.screenWidthDp - 28)),
            dp(minOf(560, screen.screenHeightDp * 2 / 3)))
        showItem(start)
    }

    private fun load(item: MediaSource, size: Int, visible: () -> Boolean, onResult: (Bitmap?) -> Unit): Future<*> {
        val fullSize = size > 192
        val candidates = if (fullSize) {
            val original = item.livePhotoCoverUrls ?: item.urls.takeIf { item.kind == "图片" }.orEmpty()
            (original + item.previewCandidates.asReversed()).distinct()
        } else item.previewCandidates
        return (if (fullSize) previews else thumbnails).submit {
            val bitmap = candidates.take(3).firstNotNullOfOrNull { url ->
                if (Thread.currentThread().isInterrupted) null
                else runCatching { fetchPreview(url, item.headers, item.mediaProxy)?.let { decodeImage(it, size) } }.getOrNull()
            } ?: if (item.isGif && !Thread.currentThread().isInterrupted) runCatching {
                item.urls.firstOrNull()?.let { fetchPreview(it, item.headers, item.mediaProxy) }?.let { bytes ->
                    decodeImage(bytes, size) ?: videoPoster(bytes)
                }
            }.getOrNull() else null
            activity.runOnUiThread {
                if (!activity.isDestroyed && visible()) onResult(bitmap) else bitmap?.recycle()
            }
        }
    }

    private fun fetchPreview(url: String, headers: Map<String, String>, proxy: String?): ByteArray? {
        val connection = DownloadEngine.connection(url, headers, proxy).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
        }
        return try {
            if (connection.responseCode != 200 || connection.contentLength > MAX_PREVIEW_BYTES) return null
            val started = System.nanoTime()
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (!Thread.currentThread().isInterrupted && System.nanoTime() - started < 8_000_000_000L) {
                    val count = input.read(buffer)
                    if (count < 0) return@use output.toByteArray()
                    if (output.size() + count > MAX_PREVIEW_BYTES) return null
                    output.write(buffer, 0, count)
                }
                return null
            }
        } finally { connection.disconnect() }
    }

    private fun decodeImage(bytes: ByteArray, size: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > size) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    @Suppress("DEPRECATION")
    private fun videoPoster(bytes: ByteArray): Bitmap? {
        // X represents GIF attachments as MP4. Decode a frame only when the still image failed.
        val file = File.createTempFile("gif-poster-", ".mp4", activity.cacheDir)
        return try {
            file.writeBytes(bytes)
            ThumbnailUtils.createVideoThumbnail(file.path, MediaStore.Video.Thumbnails.MINI_KIND)
        } finally { file.delete() }
    }

    companion object {
        // shortcut: bounded in-memory previews; use a shared image cache if larger albums need it.
        private const val MAX_PREVIEW_BYTES = 6 * 1024 * 1024
    }
}
