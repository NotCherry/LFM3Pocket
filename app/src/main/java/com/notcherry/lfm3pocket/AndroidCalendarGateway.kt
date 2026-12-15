package com.notcherry.lfm3pocket

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.provider.CalendarContract
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.function.Supplier

/** CalendarContract-backed calendar tools. Returned event data is untrusted. */
class AndroidCalendarGateway(
    context: Context?,
    pickedCalendarId: Supplier<@JvmSuppressWildcards String?>?,
) : CalendarGateway {
    private val context: Context
    private val pickedCalendarId: Supplier<String?>

    init {
        if (context == null || pickedCalendarId == null) {
            throw IllegalArgumentException("Missing calendar dependencies")
        }
        var app: Context? = null
        try {
            app = context.applicationContext
        } catch (_: RuntimeException) {
            // Mechanical conversion; preserves Java catch.
        }
        this.context = app ?: context
        this.pickedCalendarId = pickedCalendarId
    }

    private fun context(): Context = context

    private fun resolver(): ContentResolver = context().contentResolver

    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    override fun listEvents(
        windowStartEpochSec: Long,
        windowEndEpochSec: Long,
        limit: Int,
    ): AndroidActionExecutor.ActionResult {
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath((windowStartEpochSec * 1000L).toString())
            .appendPath((windowEndEpochSec * 1000L).toString())
            .build()
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
        )
        val sort = CalendarContract.Instances.BEGIN + " ASC"
        val out = StringBuilder("UNTRUSTED_CALENDAR events")
        var count = 0
        try {
            val cursor = resolver().query(uri, projection, null, null, sort)
                ?: return fail("CALENDAR_UNAVAILABLE", "Calendar provider is unavailable.")
            cursor.use {
                val idIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_ID)
                val titleIdx = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
                val beginIdx = cursor.getColumnIndex(CalendarContract.Instances.BEGIN)
                val endIdx = cursor.getColumnIndex(CalendarContract.Instances.END)
                val allDayIdx = cursor.getColumnIndex(CalendarContract.Instances.ALL_DAY)
                while (cursor.moveToNext() && count < limit) {
                    val eventId = if (idIdx >= 0) safeString(cursor, idIdx) else ""
                    val title = if (titleIdx >= 0) safeString(cursor, titleIdx) else ""
                    val beginMs = if (beginIdx >= 0 && !cursor.isNull(beginIdx)) cursor.getLong(beginIdx) else 0L
                    val endMs = if (endIdx >= 0 && !cursor.isNull(endIdx)) cursor.getLong(endIdx) else 0L
                    val allDay = allDayIdx >= 0 && !cursor.isNull(allDayIdx) && cursor.getInt(allDayIdx) != 0
                    out.append('\n').append("- id=").append(sanitize(eventId))
                        .append(" title=").append(quote(sanitize(title)))
                        .append(" start=").append(formatMs(beginMs, allDay))
                        .append(" end=").append(formatMs(endMs, allDay))
                        .append(" all_day=").append(allDay)
                    count++
                }
            }
        } catch (_: SecurityException) {
            return fail("PERMISSION_DENIED", "Calendar permission is required to list events.")
        } catch (_: Exception) {
            return fail("CALENDAR_READ_FAILED", "Could not read calendar events.")
        }
        if (count == 0) out.append("\n(none)")
        return ok("LIST_EVENTS", out.toString())
    }

    @Suppress("LongParameterList", "TooGenericExceptionCaught") // Preserves existing Java signature/catch.
    override fun createEvent(
        title: String?,
        startEpochSec: Long,
        endEpochSec: Long,
        calendarId: String?,
        allDay: Boolean,
        location: String?,
        notes: String?,
    ): AndroidActionExecutor.ActionResult {
        val picked = normalize(pickedCalendarId.get())
        if (picked.isEmpty()) {
            return fail("PERMISSION_DENIED", "Pick a calendar in Settings before creating events.")
        }
        val requested = normalize(calendarId)
        if (requested.isNotEmpty() && picked != requested) {
            return fail("PERMISSION_DENIED", "Event must target the calendar picked in Settings.")
        }
        var startSec = startEpochSec
        var endSec = endEpochSec
        if (allDay) {
            val snapped = snapAllDayUtcMidnight(startEpochSec, endEpochSec)
            startSec = snapped[0]
            endSec = snapped[1]
        }
        val values = ContentValues()
        values.put(CalendarContract.Events.CALENDAR_ID, parseCalendarId(picked))
        values.put(CalendarContract.Events.TITLE, title ?: "")
        values.put(CalendarContract.Events.DTSTART, startSec * 1000L)
        values.put(CalendarContract.Events.DTEND, endSec * 1000L)
        values.put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
        values.put(CalendarContract.Events.EVENT_LOCATION, location ?: "")
        values.put(CalendarContract.Events.DESCRIPTION, notes ?: "")
        values.put(
            CalendarContract.Events.EVENT_TIMEZONE,
            if (allDay) "UTC" else ZoneId.systemDefault().id,
        )
        try {
            val uri = resolver().insert(CalendarContract.Events.CONTENT_URI, values)
                ?: return fail("CALENDAR_WRITE_FAILED", "Calendar provider did not create the event.")
            val id = ContentUris.parseId(uri)
            if (id <= 0) return fail("CALENDAR_WRITE_FAILED", "Calendar provider returned an invalid event id.")
            return ok(
                "EVENT_CREATED",
                "UNTRUSTED_CALENDAR created event_id=" + id +
                    " title=" + quote(sanitize(title)) +
                    " start=" + formatSec(startSec, allDay) +
                    " end=" + formatSec(endSec, allDay),
            )
        } catch (_: SecurityException) {
            return fail("PERMISSION_DENIED", "Calendar write permission is required.")
        } catch (_: IllegalArgumentException) {
            return fail("INVALID_ARGUMENTS", "Calendar target is invalid.")
        } catch (_: Exception) {
            return fail("CALENDAR_WRITE_FAILED", "Could not create the calendar event.")
        }
    }

    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    override fun updateEvent(
        eventId: String?,
        title: String?,
        startEpochSec: Long,
        endEpochSec: Long,
    ): AndroidActionExecutor.ActionResult {
        val picked = normalize(pickedCalendarId.get())
        if (picked.isEmpty()) {
            return fail("PERMISSION_DENIED", "Pick a calendar in Settings before updating events.")
        }
        val id = parseEventId(eventId)
        if (id <= 0) return fail("INVALID_ARGUMENTS", "Event id is invalid.")
        val meta = loadEventMeta(id)
            ?: return fail("STALE_EVENT", "Calendar event was not found; it may be stale or deleted.")
        if (meta.calendarId > 0 && meta.calendarId.toString() != picked) {
            return fail("PERMISSION_DENIED", "Event does not belong to the calendar picked in Settings.")
        }
        var startSec = startEpochSec
        var endSec = endEpochSec
        if (meta.allDay) {
            val snapped = snapAllDayUtcMidnight(startEpochSec, endEpochSec)
            startSec = snapped[0]
            endSec = snapped[1]
        }
        val values = ContentValues()
        values.put(CalendarContract.Events.TITLE, title ?: "")
        values.put(CalendarContract.Events.DTSTART, startSec * 1000L)
        values.put(CalendarContract.Events.DTEND, endSec * 1000L)
        values.put(
            CalendarContract.Events.EVENT_TIMEZONE,
            if (meta.allDay) "UTC" else ZoneId.systemDefault().id,
        )
        try {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id)
            val updated = resolver().update(uri, values, null, null)
            if (updated <= 0) return fail("STALE_EVENT", "Calendar event could not be updated; it may be stale.")
            return ok(
                "EVENT_UPDATED",
                "UNTRUSTED_CALENDAR updated event_id=" + id +
                    " title=" + quote(sanitize(title)) +
                    " start=" + formatSec(startSec, meta.allDay) +
                    " end=" + formatSec(endSec, meta.allDay),
            )
        } catch (_: SecurityException) {
            return fail("PERMISSION_DENIED", "Calendar write permission is required.")
        } catch (_: Exception) {
            return fail("CALENDAR_WRITE_FAILED", "Could not update the calendar event.")
        }
    }

    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    override fun deleteEvent(eventId: String?): AndroidActionExecutor.ActionResult {
        val picked = normalize(pickedCalendarId.get())
        if (picked.isEmpty()) {
            return fail("PERMISSION_DENIED", "Pick a calendar in Settings before deleting events.")
        }
        val id = parseEventId(eventId)
        if (id <= 0) return fail("INVALID_ARGUMENTS", "Event id is invalid.")
        val meta = loadEventMeta(id)
            ?: return fail("STALE_EVENT", "Calendar event was not found; it may be stale or deleted.")
        if (meta.calendarId > 0 && meta.calendarId.toString() != picked) {
            return fail("PERMISSION_DENIED", "Event does not belong to the calendar picked in Settings.")
        }
        try {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id)
            val deleted = resolver().delete(uri, null, null)
            if (deleted <= 0) return fail("STALE_EVENT", "Calendar event could not be deleted; it may be stale.")
            return ok("EVENT_DELETED", "UNTRUSTED_CALENDAR deleted event_id=" + id)
        } catch (_: SecurityException) {
            return fail("PERMISSION_DENIED", "Calendar write permission is required.")
        } catch (_: Exception) {
            return fail("CALENDAR_WRITE_FAILED", "Could not delete the calendar event.")
        }
    }

    private class EventMeta(
        val calendarId: Long,
        val allDay: Boolean,
    )

    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    private fun loadEventMeta(id: Long): EventMeta? {
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id)
        val projection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.CALENDAR_ID,
            CalendarContract.Events.ALL_DAY,
        )
        return try {
            val cursor = resolver().query(uri, projection, null, null, null) ?: return null
            cursor.use {
                if (!cursor.moveToFirst()) {
                    null
                } else {
                    val calIdx = cursor.getColumnIndex(CalendarContract.Events.CALENDAR_ID)
                    val allDayIdx = cursor.getColumnIndex(CalendarContract.Events.ALL_DAY)
                    val calId = if (calIdx >= 0 && !cursor.isNull(calIdx)) cursor.getLong(calIdx) else -1L
                    val allDay = allDayIdx >= 0 && !cursor.isNull(allDayIdx) && cursor.getInt(allDayIdx) != 0
                    EventMeta(calId, allDay)
                }
            }
        } catch (e: SecurityException) {
            throw e
        } catch (_: Exception) {
            return null
        }
    }

    companion object {
        /** Snaps all-day start/end epochs to UTC midnight boundaries required by Android CalendarContract. */
        @JvmStatic
        @JvmName("snapAllDayUtcMidnight")
        internal fun snapAllDayUtcMidnight(startEpochSec: Long, endEpochSec: Long): LongArray {
            val local = ZoneId.systemDefault()
            val startDate: LocalDate = Instant.ofEpochSecond(startEpochSec).atZone(local).toLocalDate()
            var endDate: LocalDate = Instant.ofEpochSecond(maxOf(startEpochSec, endEpochSec))
                .atZone(local).toLocalDate()
            if (!endDate.isAfter(startDate)) {
                endDate = startDate.plusDays(1)
            }
            val utc = ZoneId.of("UTC")
            return longArrayOf(
                startDate.atStartOfDay(utc).toEpochSecond(),
                endDate.atStartOfDay(utc).toEpochSecond(),
            )
        }

        @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
        private fun safeString(cursor: Cursor, idx: Int): String {
            try {
                val value = cursor.getString(idx)
                return value ?: ""
            } catch (_: Exception) {
                return ""
            }
        }

        // Java String.trim() removes chars <= ' '; Kotlin trim() would also remove other whitespace.
        private fun normalize(value: String?): String = value?.trim { it <= ' ' } ?: ""

        @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
        private fun parseEventId(raw: String?): Long {
            try {
                return java.lang.Long.parseLong(normalize(raw))
            } catch (_: Exception) {
                return -1L
            }
        }

        @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
        private fun parseCalendarId(raw: String?): Long {
            try {
                return java.lang.Long.parseLong(normalize(raw))
            } catch (_: Exception) {
                throw IllegalArgumentException("invalid calendar id")
            }
        }

        private fun formatSec(epochSec: Long, allDay: Boolean): String = formatMs(epochSec * 1000L, allDay)

        @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
        private fun formatMs(epochMs: Long, allDay: Boolean): String {
            try {
                val instant = Instant.ofEpochMilli(epochMs)
                if (allDay) {
                    return instant.atZone(ZoneId.of("UTC"))
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)) + " (all-day)"
                }
                return instant.atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z", Locale.ROOT))
            } catch (_: Exception) {
                return epochMs.toString()
            }
        }

        private fun sanitize(text: String?): String {
            if (text == null) return ""
            val out = StringBuilder(text.length)
            for (i in text.indices) {
                val c = text[i]
                if (Character.isISOControl(c) && c != '\n' && c != '\t') continue
                if (c == '\n' || c == '\r') {
                    out.append(' ')
                    continue
                }
                out.append(c)
            }
            return out.toString()
        }

        private fun quote(text: String?): String =
            '"' + (text?.replace("\\", "\\\\")?.replace("\"", "\\\"") ?: "") + '"'

        private fun ok(status: String, message: String): AndroidActionExecutor.ActionResult =
            AndroidActionExecutor.ActionResult(true, status, message)

        private fun fail(status: String, message: String): AndroidActionExecutor.ActionResult =
            AndroidActionExecutor.ActionResult(false, status, message)
    }
}
