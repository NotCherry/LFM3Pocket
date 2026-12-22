package com.notcherry.lfm3pocket

import java.util.concurrent.ConcurrentHashMap

/** Forwards throttled download progress to foreground notifications. */
object ModelDownloadProgressRelay {
    fun interface Listener {
        fun onProgress(kind: ModelDownloadKind?, label: String?, percent: Int)
    }

    private val listeners = ConcurrentHashMap<ModelDownloadKind, Listener>()

    @JvmStatic
    fun setListener(kind: ModelDownloadKind, value: Listener?) {
        if (value == null) {
            listeners.remove(kind)
        } else {
            listeners[kind] = value
        }
    }

    @JvmStatic
    fun onProgress(kind: ModelDownloadKind?, name: String?, written: Long, total: Long) {
        val target = kind?.let { listeners[it] } ?: return
        val label = CactusWhistleModelDownloader.formatProgressLabel(name, written, total)
        val percent = if (total > 0) minOf(100L, (written * 100L) / total).toInt() else -1
        target.onProgress(kind, label, percent)
    }
}
