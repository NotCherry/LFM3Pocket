package com.notcherry.lfm3pocket

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Collections
import java.util.function.LongSupplier
import com.notcherry.lfm3pocket.ToolRegistry.Tool
import java.util.regex.Pattern

/**
 * Argument validation for [ToolRegistry] tools, split out to keep both files
 * under the ADR 0070 size limit. Mechanical move; behavior preserved.
 */
@Suppress("LargeClass", "TooManyFunctions", "ComplexCondition")
internal class ToolArgValidator(private val nowEpochSec: LongSupplier) {

    @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
    fun validateArgs(selected: Tool, args: MutableMap<String, Any?>) {
        when (selected) {
            Tool.FLASHLIGHT -> {
                keys(args, "on")
                if (args["on"] !is Boolean) bad("on must be boolean")
            }
            Tool.VOLUME -> {
                keys(args, "stream", "percent")
                choice(args, "stream", "music", "alarm", "ring", "notification")
                integer(args, "percent", 0, 100)
            }
            Tool.TIMER -> {
                keys(args, "seconds", "label")
                integer(args, "seconds", 1, 86400)
                label(args)
            }
            Tool.ALARM -> {
                keys(args, "hour", "minute", "label", "days")
                integer(args, "hour", 0, 23)
                integer(args, "minute", 0, 59)
                label(args)
                days(args)
            }
            Tool.REMINDER -> {
                keys(args, "when_epoch_sec", "when", "title", "body")
                if (args.containsKey("when")) {
                    val rawWhen = args.remove("when")
                    if (!args.containsKey("when_epoch_sec")) {
                        args["when_epoch_sec"] = parseIsoToEpochSec(rawWhen, "when", false)
                        if (!args.containsKey("body")) args["body"] = ""
                    }
                }
                if (!args.containsKey("when_epoch_sec") ||
                    !args.containsKey("title") ||
                    !args.containsKey("body")
                ) {
                    bad("Expected when_epoch_sec (or when), title, and body")
                }
                reminder(args, nowEpochSec.asLong)
            }
            Tool.SHOW_ALARMS -> keys(args)
            Tool.APPLICATION -> {
                keys(args, "package")
                val name = text(args, "package", 1, 255)
                if (!name.matches(Regex("(?:[A-Za-z][A-Za-z0-9_]*\\.)+[A-Za-z][A-Za-z0-9_]*"))) {
                    bad("Expected an installed package identifier")
                }
            }
            Tool.SETTINGS -> {
                keys(args, "page")
                choice(args, "page", "wifi", "bluetooth", "sound", "display", "application")
            }
            Tool.COPY -> {
                keys(args, "text")
                text(args, "text", 0, 4000)
            }
            Tool.SHARE -> {
                keys(args, "text")
                text(args, "text", 1, 4000)
            }
            Tool.CURRENT_TIME -> {
                keys(args, "timezone")
                timezone(args)
            }
            Tool.CALCULATOR -> {
                keys(args, "expression")
                text(args, "expression", 1, 200)
            }
            Tool.UNIT_CONVERT -> {
                keys(args, "value", "from", "to")
                number(args, "value")
                text(args, "from", 1, 32)
                text(args, "to", 1, 32)
                UnitConverter.convert(
                    (args["value"] as Number).toDouble(),
                    args["from"] as String,
                    args["to"] as String,
                )
            }
            Tool.WEATHER -> {
                keys(args, "location", "latitude", "longitude")
                weather(args)
            }
            Tool.LIST_NOTIFICATIONS -> {
                keys(args, "limit", "package")
                listNotifications(args)
            }
            Tool.DRAFT_MESSAGE -> validateDraftMessage(args)
            Tool.SEND_MESSAGE -> {
                keys(args, "draft_id")
                text(args, "draft_id", 1, 128)
            }
            Tool.LIST_EVENTS -> {
                keys(
                    args,
                    "window_start_epoch_sec",
                    "window_end_epoch_sec",
                    "window_start",
                    "window_end",
                    "limit",
                )
                if (args.containsKey("window_start")) {
                    val rawStart = args.remove("window_start")
                    if (!args.containsKey("window_start_epoch_sec")) {
                        args["window_start_epoch_sec"] =
                            parseIsoToEpochSec(rawStart, "window_start", false)
                    }
                }
                if (args.containsKey("window_end")) {
                    val rawEnd = args.remove("window_end")
                    if (!args.containsKey("window_end_epoch_sec")) {
                        args["window_end_epoch_sec"] =
                            parseIsoToEpochSec(rawEnd, "window_end", true)
                    }
                }
                if (!args.containsKey("limit")) args["limit"] = 20L
                epochSec(args, "window_start_epoch_sec")
                epochSec(args, "window_end_epoch_sec")
                integer(args, "limit", 1, 50)
                eventWindow(args, "window_start_epoch_sec", "window_end_epoch_sec")
            }
            Tool.CREATE_EVENT -> validateCreateEvent(args)
            Tool.UPDATE_EVENT -> {
                keys(args, "event_id", "title", "start_epoch_sec", "end_epoch_sec", "start", "end")
                eventId(args, "event_id")
                textBounded(args, "title", 1, 200, true)
                if (args.containsKey("start")) {
                    val rawStart = args.remove("start")
                    if (!args.containsKey("start_epoch_sec")) {
                        args["start_epoch_sec"] = parseIsoToEpochSec(rawStart, "start", false)
                    }
                }
                if (args.containsKey("end")) {
                    val rawEnd = args.remove("end")
                    if (!args.containsKey("end_epoch_sec")) {
                        args["end_epoch_sec"] = parseIsoToEpochSec(rawEnd, "end", false)
                    }
                }
                epochSec(args, "start_epoch_sec")
                epochSec(args, "end_epoch_sec")
                eventRange(args, "start_epoch_sec", "end_epoch_sec")
            }
            Tool.DELETE_EVENT -> {
                keys(args, "event_id")
                eventId(args, "event_id")
            }
            Tool.WEB_SEARCH -> {
                keys(args, "query", "time_range")
                textBounded(args, "query", 1, 300, true)
                if (!args.containsKey("time_range")) args["time_range"] = ""
                val range = text(args, "time_range", 0, 16)
                if (range.isNotEmpty() && range !in listOf("day", "week", "month", "year")) {
                    bad("time_range must be day, week, month, or year")
                }
            }
            Tool.SEARCH_TOOLS -> {
                keys(args, "query")
                textBounded(args, "query", 1, 200, true)
            }
            Tool.FS_LIST -> {
                keys(args, "path", "max_depth")
                if (!args.containsKey("path")) args["path"] = ""
                args["path"] = WorkspacePath.normalize(text(args, "path", 0, 512), true)
                if (!args.containsKey("max_depth")) args["max_depth"] = 2 else integer(args, "max_depth", 1, 4)
            }
            Tool.FS_SEARCH -> {
                keys(args, "query", "path")
                textBounded(args, "query", 1, 200, true)
                if (!args.containsKey("path")) args["path"] = ""
                args["path"] = WorkspacePath.normalize(text(args, "path", 0, 512), true)
            }
            Tool.FS_READ -> {
                keys(args, "path", "start_line", "max_lines")
                args["path"] = WorkspacePath.normalize(text(args, "path", 1, 512), false)
                if (!args.containsKey("start_line")) args["start_line"] = 1 else integer(args, "start_line", 1, 100000)
                if (!args.containsKey("max_lines")) args["max_lines"] = 120 else integer(args, "max_lines", 1, 300)
            }
            Tool.NOTE_CREATE -> validateNoteCreate(args)
            Tool.FS_WRITE -> {
                keys(args, "path", "content")
                val writePath = WorkspacePath.normalize(text(args, "path", 1, 512), false)
                for (seg in WorkspacePath.parseSegments(writePath, false)) {
                    if (seg.startsWith(".")) {
                        bad("fs_write cannot create hidden dot-prefixed paths ($seg)")
                    }
                }
                args["path"] = writePath
                textBounded(args, "content", 0, 16000, false)
            }
            Tool.FS_APPEND -> {
                keys(args, "path", "content")
                args["path"] = WorkspacePath.normalize(text(args, "path", 1, 512), false)
                textBounded(args, "content", 1, 8000, false)
            }
            Tool.FS_EDIT -> {
                keys(args, "path", "old_text", "new_text")
                args["path"] = WorkspacePath.normalize(text(args, "path", 1, 512), false)
                textBounded(args, "old_text", 1, 4000, false)
                textBounded(args, "new_text", 0, 4000, false)
            }
            Tool.FS_DELETE -> {
                keys(args, "path")
                args["path"] = WorkspacePath.normalize(text(args, "path", 1, 512), false)
            }
            Tool.LOOKUP_CONTACT -> {
                keys(args, "query", "limit")
                textBounded(args, "query", 1, 120, true)
                if (!args.containsKey("limit")) args["limit"] = 5 else integer(args, "limit", 1, 10)
            }
            Tool.EXTERNAL -> bad("Unregistered tool")
        }
    }

    @Suppress("NestedBlockDepth")
    private fun validateDraftMessage(args: MutableMap<String, Any?>) {
        if (!args.containsKey("channel")) bad("channel is required")
        val channel = text(args, "channel", 1, 10)
        if (channel == "sms") {
            keys(args, "channel", "to", "body")
            val to = text(args, "to", 1, 64)
            for (c in to) {
                if (Character.isISOControl(c)) bad("to contains invalid characters")
            }
            text(args, "body", 1, 2000)
        } else if (channel == "share") {
            if (!args.containsKey("package")) bad("package is required for share")
            if (!args.containsKey("body")) bad("body is required")
            val pkg = text(args, "package", 1, 255)
            if (pkg !in ALLOWED_SHARE_PKGS) bad("share package is not allowlisted")
            text(args, "body", 1, 4000)
            if (args.containsKey("to")) {
                val to = text(args, "to", 0, 64)
                for (c in to) {
                    if (Character.isISOControl(c)) bad("to contains invalid characters")
                }
            } else {
                args["to"] = ""
            }
            val allowed = setOf("channel", "package", "body", "to")
            if (!allowed.containsAll(args.keys)) bad("Unexpected argument")
        } else {
            bad("channel must be sms or share")
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun validateCreateEvent(args: MutableMap<String, Any?>) {
        keys(
            args,
            "title",
            "start_epoch_sec",
            "end_epoch_sec",
            "start",
            "end",
            "duration_minutes",
            "calendar_id",
            "all_day",
            "location",
            "notes",
        )
        textBounded(args, "title", 1, 200, true)
        var dateOnlyStart = false
        if (args.containsKey("start")) {
            val rawStart = args.remove("start")
            if (!args.containsKey("start_epoch_sec")) {
                dateOnlyStart = isDateOnlyIso(rawStart)
                args["start_epoch_sec"] = parseIsoToEpochSec(rawStart, "start", false)
            }
        }
        if (!args.containsKey("all_day")) args["all_day"] = dateOnlyStart
        if (args["all_day"] !is Boolean) bad("all_day must be boolean")
        val allDay = args["all_day"] as Boolean
        if (args.containsKey("end")) {
            val rawEnd = args.remove("end")
            if (!args.containsKey("end_epoch_sec")) {
                args["end_epoch_sec"] = parseIsoToEpochSec(rawEnd, "end", allDay)
            }
        }
        if (!args.containsKey("end_epoch_sec") &&
            args.containsKey("start_epoch_sec") &&
            args["start_epoch_sec"] is Long
        ) {
            val startVal = args["start_epoch_sec"] as Long
            var durSec = if (allDay) 86400L else 3600L
            if (args.containsKey("duration_minutes")) {
                integer(args, "duration_minutes", 1, 24 * 60 * 30)
                durSec = (args.remove("duration_minutes") as Int).toLong() * 60L
            }
            args["end_epoch_sec"] = startVal + durSec
        } else if (args.containsKey("duration_minutes")) {
            args.remove("duration_minutes")
        }
        epochSec(args, "start_epoch_sec")
        epochSec(args, "end_epoch_sec")
        eventRange(args, "start_epoch_sec", "end_epoch_sec")
        if (args.containsKey("calendar_id")) calendarId(args, "calendar_id") else args["calendar_id"] = ""
        if (!args.containsKey("location")) args["location"] = ""
        if (!args.containsKey("notes")) args["notes"] = ""
        textBounded(args, "location", 0, 2000, false)
        textBounded(args, "notes", 0, 4000, false)
    }

    private fun validateNoteCreate(args: MutableMap<String, Any?>) {
        keys(args, "title", "content", "folder", "tags")
        textBounded(args, "title", 1, 120, true)
        textBounded(args, "content", 1, 16000, false)
        if (!args.containsKey("folder")) args["folder"] = ""
        args["folder"] = WorkspacePath.normalize(text(args, "folder", 0, 512), true)
        if (!args.containsKey("tags")) {
            args["tags"] = ""
        } else if (args["tags"] is List<*>) {
            val joined = StringBuilder()
            for (item in args["tags"] as List<*>) {
                if (joined.isNotEmpty()) joined.append(',')
                joined.append(item?.toString() ?: "null")
            }
            args["tags"] = joined.toString()
        }
        textBounded(args, "tags", 0, 300, true)
    }

    companion object {
        private val ALLOWED_SHARE_PKGS = setOf(
            "com.whatsapp",
            "org.telegram.messenger",
            "org.thoughtcrime.securesms",
        )

    private fun keys(args: Map<String, Any?>, vararg allowed: String) {
        val names = allowed.toSet()
        if (!names.containsAll(args.keys)) bad("Unexpected argument")
    }

    private fun integer(args: MutableMap<String, Any?>, key: String, low: Int, high: Int) {
        val v = args[key]
        if (v !is Long || v < low || v > high) bad("$key must be an integer in $low..$high")
        args[key] = (v as Long).toInt()
    }

    private fun number(args: MutableMap<String, Any?>, key: String) {
        when (val v = args[key]) {
            is Long -> args[key] = v.toDouble()
            is Double -> if (v.isNaN() || v.isInfinite()) bad("$key must be a finite number")
            else -> bad("$key must be a number")
        }
    }

    private fun text(args: Map<String, Any?>, key: String, min: Int, max: Int): String {
        val v = args[key]
        if (v !is String) bad("$key must be text")
        val text = v as String
        if (text.length < min || text.length > max || text.indexOf('\u0000') >= 0) {
            bad("$key length/content is invalid")
        }
        return text
    }

    private fun label(args: MutableMap<String, Any?>) {
        if (!args.containsKey("label")) args["label"] = ""
        val label = text(args, "label", 0, 100)
        for (c in label) {
            if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') bad("label must be one line")
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun timezone(args: MutableMap<String, Any?>) {
        if (!args.containsKey("timezone")) args["timezone"] = ""
        val zone = text(args, "timezone", 0, 64)
        for (c in zone) {
            if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') bad("timezone must be one line")
        }
        if (zone.isNotEmpty()) {
            try {
                ZoneId.of(zone)
            } catch (e: Exception) {
                bad("timezone is not a valid IANA zone")
            }
        }
    }

    private fun days(args: MutableMap<String, Any?>) {
        if (!args.containsKey("days")) {
            args["days"] = Collections.emptyList<Int>()
            return
        }
        val raw = args["days"]
        if (raw !is List<*>) bad("days must be an array of weekday integers")
        val list = raw as List<*>
        if (list.size > 7) bad("days may list each weekday at most once")
        val unique = LinkedHashSet<Int>()
        for (item in list) {
            if (item !is Long || item < 1 || item > 7) bad("days entries must be Calendar weekdays 1..7")
            if (!unique.add((item as Long).toInt())) bad("days entries must be unique")
        }
        args["days"] = ArrayList(unique)
    }

    private fun reminder(args: MutableMap<String, Any?>, nowEpochSec: Long) {
        val w = args["when_epoch_sec"]
        if (w !is Long) bad("when_epoch_sec must be an integer epoch second")
        val whenSec = w as Long
        val min = nowEpochSec + 60L
        val max = nowEpochSec + 366L * 24L * 3600L
        if (whenSec < nowEpochSec) bad("when_epoch_sec must not be in the past")
        if (whenSec < min || whenSec > max) bad("when_epoch_sec must be between now+60s and now+366 days")
        args["when_epoch_sec"] = whenSec
        if (!args.containsKey("title")) args["title"] = ""
        if (!args.containsKey("body")) args["body"] = ""
        val title = text(args, "title", 0, 100)
        val body = text(args, "body", 0, 500)
        oneLine(title, "title")
        noHtml(title, "title")
        reminderBody(body)
    }

    private fun oneLine(value: String, key: String) {
        for (c in value) {
            if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') bad("$key must be one line")
        }
    }

    private fun reminderBody(value: String) {
        for (c in value) {
            if (c == '\u0000' ||
                (Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t') ||
                c == '\u2028' ||
                c == '\u2029'
            ) {
                bad("body contains invalid control characters")
            }
        }
        noHtml(value, "body")
    }

    private fun noHtml(value: String, key: String) {
        if (value.indexOf('<') >= 0 &&
            value.indexOf('>') >= 0 &&
            Pattern.compile("(?s)<\\s*/?\\s*[A-Za-z!][^>]*>").matcher(value).find()
        ) {
            bad("$key must not contain HTML")
        }
    }

    private fun weather(args: MutableMap<String, Any?>) {
        val hasLocation = args.containsKey("location")
        val hasLat = args.containsKey("latitude")
        val hasLon = args.containsKey("longitude")
        if (hasLocation) {
            if (hasLat || hasLon) bad("Provide location or coordinates, not both")
            text(args, "location", 1, 100)
            val location = args["location"] as String
            for (c in location) {
                if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') {
                    bad("location must be one line")
                }
            }
            return
        }
        if (hasLat && hasLon) {
            number(args, "latitude")
            number(args, "longitude")
            val lat = (args["latitude"] as Number).toDouble()
            val lon = (args["longitude"] as Number).toDouble()
            if (lat < -90 || lat > 90 || lon < -180 || lon > 180) bad("coordinates are out of range")
            return
        }
        bad("Provide location or both latitude and longitude")
    }

    private fun listNotifications(args: MutableMap<String, Any?>) {
        if (!args.containsKey("limit")) args["limit"] = 20L
        if (!args.containsKey("package")) args["package"] = ""
        integer(args, "limit", 1, 50)
        val name = text(args, "package", 0, 255)
        if (name.isEmpty()) return
        if (!name.matches(Regex("(?:[A-Za-z][A-Za-z0-9_]*\\.)+[A-Za-z][A-Za-z0-9_]*"))) {
            bad("Expected an installed package identifier")
        }
    }

    private fun epochSec(args: MutableMap<String, Any?>, key: String) {
        val v = args[key]
        if (v !is Long) bad("$key must be an integer epoch seconds")
        val t = v as Long
        if (t < 0 || t > 4102444800L) bad("$key is out of range")
        args[key] = t
    }

    private fun eventWindow(args: Map<String, Any?>, startKey: String, endKey: String) {
        val start = (args[startKey] as Number).toLong()
        val end = (args[endKey] as Number).toLong()
        if (end < start) bad("window_end_epoch_sec must be >= window_start_epoch_sec")
        if (end - start > 366L * 24 * 60 * 60) bad("Event window is too large")
    }

    private fun eventRange(args: Map<String, Any?>, startKey: String, endKey: String) {
        val start = (args[startKey] as Number).toLong()
        val end = (args[endKey] as Number).toLong()
        if (end < start) bad("end_epoch_sec must be >= start_epoch_sec")
        if (end - start > 366L * 24 * 60 * 60) bad("Event duration is too large")
    }

    private fun textBounded(
        args: Map<String, Any?>,
        key: String,
        min: Int,
        max: Int,
        singleLine: Boolean,
    ) {
        val value = text(args, key, min, max)
        if (singleLine) {
            for (c in value) {
                if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') bad("$key must be one line")
            }
        } else {
            for (c in value) {
                if (c == '\u0000' ||
                    (Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t')
                ) {
                    bad("$key contains invalid characters")
                }
            }
        }
    }

    private fun eventId(args: Map<String, Any?>, key: String) {
        val id = text(args, key, 1, 128)
        for (c in id) {
            if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') bad("$key is invalid")
        }
    }

    private fun calendarId(args: Map<String, Any?>, key: String) {
        val id = text(args, key, 1, 128)
        for (c in id) {
            if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') bad("$key is invalid")
        }
    }

    private fun isDateOnlyIso(raw: Any?): Boolean {
        if (raw !is String) return false
        val s = raw.trim { it <= ' ' }
        return s.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))
    }

    @Suppress("SwallowedException", "TooGenericExceptionCaught", "ReturnCount")
    private fun parseIsoToEpochSec(raw: Any?, key: String, endOfDateIfDateOnly: Boolean): Long {
        if (raw is Long) return raw
        if (raw !is String) bad("$key must be an ISO-8601 date/datetime string")
        val s = (raw as String).trim { it <= ' ' }
        if (s.isEmpty() || s.length > 64) bad("$key is not a valid ISO-8601 datetime")
        try {
            if (s.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) {
                var date = LocalDate.parse(s)
                if (endOfDateIfDateOnly) date = date.plusDays(1)
                return date.atStartOfDay(ZoneId.systemDefault()).toEpochSecond()
            }
            val normalized = if (s.contains(" ") && !s.contains("T")) s.replaceFirst(" ", "T") else s
            if (normalized.endsWith("Z") || normalized.matches(Regex(".*[+-]\\d{2}:?\\d{2}$"))) {
                return OffsetDateTime.parse(normalized).toEpochSecond()
            }
            return LocalDateTime.parse(normalized)
                .atZone(ZoneId.systemDefault()).toEpochSecond()
        } catch (e: Exception) {
            bad("$key must be an ISO-8601 datetime like YYYY-MM-DDTHH:MM")
            return 0L
        }
    }

    private fun choice(args: Map<String, Any?>, key: String, vararg values: String) {
        if (args[key] !in values) bad("$key is unsupported")
    }

    private fun bad(message: String): Nothing = throw IllegalArgumentException(message)
    }
}
