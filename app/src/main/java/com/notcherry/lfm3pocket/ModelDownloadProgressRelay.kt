package com.notcherry.lfm3pocket

/** Forwards throttled download progress to foreground notifications. */
object ModelDownloadProgressRelay {
    fun interface Listener {
        fun onProgress(kind: ModelDownloadKind?, label: String?, percent: Int)
    }

    @Volatile
    private var listener: Listener? = null

    @JvmStatic
    fun setListener(value: Listener?) {
        listener = value
    }

    @JvmStatic
    fun onProgress(kind: ModelDownloadKind?, name: String?, written: Long, total: Long) {
        val target = listener ?: return
        val label = CactusWhistleModelDownloader.formatProgressLabel(name, written, total)
        val percent = if (total > 0) minOf(100L, (written * 100L) / total).toInt() else -1
        target.onProgress(kind, label, percent)
    }
}
