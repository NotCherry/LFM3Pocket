package com.notcherry.lfm3pocket

/** Calendar operations behind a small seam so JVM tests can fake ContentResolver behavior. */
interface CalendarGateway {
    fun listEvents(
        windowStartEpochSec: Long,
        windowEndEpochSec: Long,
        limit: Int,
    ): AndroidActionExecutor.ActionResult

    @Suppress("LongParameterList") // Preserves existing Java interface signature during Stage 1 mechanical conversion.
    fun createEvent(
        title: String?,
        startEpochSec: Long,
        endEpochSec: Long,
        calendarId: String?,
        allDay: Boolean,
        location: String?,
        notes: String?,
    ): AndroidActionExecutor.ActionResult

    fun updateEvent(
        eventId: String?,
        title: String?,
        startEpochSec: Long,
        endEpochSec: Long,
    ): AndroidActionExecutor.ActionResult

    fun deleteEvent(eventId: String?): AndroidActionExecutor.ActionResult
}
