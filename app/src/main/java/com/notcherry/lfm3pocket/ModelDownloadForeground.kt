package com.notcherry.lfm3pocket

import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Waits for WorkManager foreground promotion; testable without a running worker. */
object ModelDownloadForeground {
    fun interface AsyncForeground {
        fun promote(): Future<*>
    }

    @JvmStatic
    fun promote(async: AsyncForeground): ModelDownloadOutcomes.ForegroundPromotion =
        try {
            async.promote().get(PROMOTE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            ModelDownloadOutcomes.ForegroundPromotion.OK
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            ModelDownloadOutcomes.ForegroundPromotion.FAILED
        } catch (_: ExecutionException) {
            ModelDownloadOutcomes.ForegroundPromotion.FAILED
        } catch (_: TimeoutException) {
            ModelDownloadOutcomes.ForegroundPromotion.FAILED
        }

    private const val PROMOTE_TIMEOUT_SECONDS = 30L
}
