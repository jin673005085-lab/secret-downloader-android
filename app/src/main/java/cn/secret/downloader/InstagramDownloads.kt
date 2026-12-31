package cn.secret.downloader

internal class InstagramDownloads {
    private val previews = LinkedHashMap<String, List<MediaSource>>(16, 0.75f, true)

    @Synchronized fun remember(taskId: String, sources: List<MediaSource>) {
        previews[taskId] = sources.toList()
        if (previews.size > 16) previews.remove(previews.keys.first())
    }

    @Synchronized fun forget(taskId: String) { previews.remove(taskId) }

    @Synchronized private fun preview(taskId: String): List<MediaSource>? = previews[taskId]

    private fun select(sources: List<MediaSource>, keys: List<String>?): List<MediaSource> {
        if (keys == null) return sources
        // Older tasks hashed the original filename slot. Keep that exact path for matching legacy tasks.
        val legacy = sources.mapNotNull { source -> source.legacyFileName?.let { source.copy(fileName = it) } }
        return selectMedia(sources + legacy, keys).also { picked ->
            require(picked.distinctBy { it.selectionId }.size == picked.size) { "媒体选择包含重复项，请重新选择" }
        }
    }

    fun <T> download(
        taskId: String,
        selection: List<String>?,
        check: () -> Unit,
        resolve: () -> List<MediaSource>,
        transfer: (MediaSource) -> T,
    ): List<T> {
        fun resolveSelection(keys: List<String>?): List<MediaSource> {
            check()
            val sources = resolve()
            check()
            return select(sources, keys).also { if (selection != null) remember(taskId, sources) }
        }
        check()
        var selected = preview(taskId)?.let { select(it, selection) } ?: resolveSelection(selection)
        val keys = selection ?: selected.map { it.selectionKey }
        val files = ArrayList<T>(selected.size)
        var refreshed = false
        while (files.size < selected.size) {
            check()
            val source = selected[files.size]
            try {
                files += transfer(source)
            } catch (error: Exception) {
                check()
                val safe = InstagramMedia.failure(error, media = true)
                val expired = safe.reason == InstagramMedia.Reason.EXPIRED ||
                    (safe.reason in setOf(InstagramMedia.Reason.FORBIDDEN, InstagramMedia.Reason.TRANSFER) &&
                        InstagramMedia.signaturesExpired(source))
                if (!expired) throw safe
                forget(taskId)
                if (refreshed) throw InstagramMedia.Failure(InstagramMedia.Reason.EXPIRED)
                refreshed = true
                selected = resolveSelection(keys)
            }
        }
        return files
    }
}
