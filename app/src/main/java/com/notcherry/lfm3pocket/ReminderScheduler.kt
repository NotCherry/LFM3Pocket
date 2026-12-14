package com.notcherry.lfm3pocket

fun interface ReminderScheduler {
    fun schedule(whenEpochSec: Long, title: String?, body: String?): AndroidActionExecutor.ActionResult
}
