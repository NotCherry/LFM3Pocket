package com.notcherry.lfm3pocket

import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicBoolean

class ModelDownloadCancelToken {
    private val cancelled = AtomicBoolean()
    private val userCancel = AtomicBoolean()

    @Volatile
    private var activeConnection: HttpURLConnection? = null

    val isUserCancel: Boolean
        get() = userCancel.get()

    val isCancelled: Boolean
        get() = cancelled.get()

    fun requestUserCancel() {
        userCancel.set(true)
        cancelled.set(true)
        fireInterruptHooks()
    }

    /** Stops the transfer without treating it as an explicit user cancel (keeps `.partial`). */
    fun requestSystemStop() {
        cancelled.set(true)
        fireInterruptHooks()
    }

    @Throws(ModelDownloadCancelledException::class)
    fun throwIfCancelled() {
        if (cancelled.get()) throw ModelDownloadCancelledException()
    }

    fun resetForTests() {
        cancelled.set(false)
        userCancel.set(false)
        activeConnection = null
    }

    fun bindHttpConnection(connection: HttpURLConnection?) {
        activeConnection = connection
    }

    private fun fireInterruptHooks() {
        activeConnection?.disconnect()
    }
}
