package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.ToolRegistry.Tool
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.function.LongSupplier
import java.util.function.Predicate

/** One-shot authorization for immutable validated requests. Origin is supplied by app code, never JSON. */
// Mechanical conversion (ADR 0070): approval flow, null handling, and Java surface preserved as-is.
@Suppress("TooManyFunctions", "ReturnCount", "TooGenericExceptionCaught")
class ToolCoordinator(
    private val handler: Handler,
    private val permission: PermissionPolicy,
    private val clock: LongSupplier,
) {
    enum class Source { USER_ACTION, MODEL_PROPOSAL, IMAGE, WEB_SEARCH, DOCUMENT, BACKGROUND, UNKNOWN }

    enum class Risk { SAFE, CONFIRM }

    fun interface Handler {
        fun execute(request: ToolRegistry.Request): AndroidActionExecutor.ActionResult?
    }

    interface PermissionPolicy {
        fun allowed(request: ToolRegistry.Request?): Boolean

        fun denialMessage(request: ToolRegistry.Request?): String?

        companion object {
            @JvmStatic
            fun fromPredicate(permission: Predicate<ToolRegistry.Request>): PermissionPolicy =
                object : PermissionPolicy {
                    override fun allowed(request: ToolRegistry.Request?): Boolean =
                        permission.test(unchecked(request))

                    override fun denialMessage(request: ToolRegistry.Request?): String? = null
                }
        }
    }

    class Proposal internal constructor(
        @JvmField val request: ToolRegistry.Request,
        @JvmField val source: Source,
        now: Long,
        @JvmField val tainted: Boolean,
    ) {
        @JvmField val id: String = UUID.randomUUID().toString()

        @JvmField val risk: Risk = if (tainted) Risk.CONFIRM else ToolCoordinator.risk(request)

        internal val expires: Long = now + 60_000L
    }

    class Outcome internal constructor(
        status: String?,
        @JvmField val proposal: Proposal?,
        result: AndroidActionExecutor.ActionResult?,
    ) {
        // Null for pending outcomes, as in Java; the non-null type preserves existing Kotlin callers.
        @JvmField val status: String = unchecked(status)

        @JvmField val result: AndroidActionExecutor.ActionResult = unchecked(result)
    }

    /** Shadow-first Reflex Compiler observation; null disables recording. */
    var reflexObserver: ReflexObserver? = null

    private val pending = LinkedHashMap<String?, Proposal>()
    private val inFlight = LinkedHashMap<String?, Proposal>()
    private val completed = LinkedHashMap<String?, Outcome>()

    constructor(
        handler: Handler,
        permission: Predicate<ToolRegistry.Request>,
        clock: LongSupplier,
    ) : this(handler, PermissionPolicy.fromPredicate(permission), clock)

    @Synchronized
    fun propose(request: ToolRegistry.Request?, source: Source?): Outcome = proposeInternal(request, source, false)

    /**
     * Taint-aware proposal (ADR 0025): when untrusted document/web/workspace content was in context,
     * the proposal always requires explicit user confirmation and never auto-executes.
     */
    @Synchronized
    fun proposeTainted(request: ToolRegistry.Request?, source: Source?): Outcome =
        proposeInternal(request, source, true)

    private fun proposeInternal(request: ToolRegistry.Request?, source: Source?, tainted: Boolean): Outcome {
        expire()
        if (request == null) return denied("INVALID_REQUEST", "No validated request")
        val proposalSource = when (source) {
            Source.USER_ACTION, Source.MODEL_PROPOSAL -> source
            // Camera turns (#583): pixel-derived proposals may only enter
            // tainted, so they always land on the Approve/Reject card and
            // can never take the USER_ACTION safe-execute path.
            Source.IMAGE -> if (tainted) {
                source
            } else {
                return denied("UNTRUSTED_SOURCE", "Untrusted content cannot authorize Android actions")
            }
            else -> return denied("UNTRUSTED_SOURCE", "Untrusted content cannot authorize Android actions")
        }
        if (!permitted(request)) return permissionDenied(request)
        // USER_ACTION means an explicit app control with these exact arguments, not any ordinary chat message.
        if (!tainted && proposalSource == Source.USER_ACTION && risk(request) == Risk.SAFE) {
            val outcome = execute(request)
            observe(request, outcome)
            return outcome
        }
        if (pending.size >= 32) return denied("TOO_MANY_REQUESTS", "Resolve pending actions first")
        val proposal = Proposal(request, proposalSource, clock.asLong, tainted)
        pending[proposal.id] = proposal
        return Outcome("PENDING_CONFIRMATION", proposal, null)
    }

    @Synchronized
    fun lookup(id: String?): Outcome {
        expire()
        pending[id]?.let { return Outcome("PENDING_CONFIRMATION", it, null) }
        inFlight[id]?.let { return Outcome("EXECUTING", it, null) }
        return completed[id] ?: denied("UNKNOWN_PROPOSAL", "Action is no longer pending")
    }

    /**
     * Atomically removes [id] from pending under the monitor, then runs [Handler.execute]
     * *outside* the monitor so blocking external/MCP HTTP calls never block UI-thread
     * [lookup] or [propose] calls (preventing ANRs; ADR 0055).
     */
    fun approve(id: String?): Outcome {
        val proposal = synchronized(this) {
            val removed = pending.remove(id)
            if (removed == null) {
                val code = if (inFlight.containsKey(id) || completed.containsKey(id)) {
                    "ALREADY_RESOLVED"
                } else {
                    "UNKNOWN_PROPOSAL"
                }
                return denied(code, "Approval cannot be reused")
            }
            if (clock.asLong >= removed.expires) {
                val early = denied("EXPIRED", "Action approval expired")
                remember(id, early)
                return early
            }
            if (!permitted(removed.request)) {
                val early = permissionDenied(removed.request)
                remember(id, early)
                return early
            }
            inFlight[id] = removed
            removed
        }
        var result: Outcome? = null
        try {
            val outcome = execute(proposal.request)
            result = outcome
            observe(proposal.request, outcome)
            return outcome
        } finally {
            synchronized(this) {
                inFlight.remove(id)
                remember(id, result ?: denied("FAILED", "Action execution aborted"))
            }
        }
    }

    @Synchronized
    fun reject(id: String?): Outcome {
        val proposal = pending.remove(id)
        if (proposal == null) {
            val code = if (inFlight.containsKey(id) || completed.containsKey(id)) {
                "ALREADY_RESOLVED"
            } else {
                "UNKNOWN_PROPOSAL"
            }
            return denied(code, "Action is no longer pending")
        }
        val result = denied("DECLINED", "Action was not executed")
        remember(id, result)
        observe(proposal.request, ReflexDecision.REJECTED)
        return result
    }

    private fun observe(request: ToolRegistry.Request, outcome: Outcome) {
        val decision = when {
            outcome.result.succeeded && risk(request) == Risk.SAFE -> ReflexDecision.AUTO_SAFE
            outcome.result.succeeded -> ReflexDecision.APPROVED
            else -> ReflexDecision.FAILED
        }
        observe(request, decision)
    }

    fun observeReadOnly(request: ToolRegistry.Request, result: AndroidActionExecutor.ActionResult?) {
        val decision = if (result != null && result.succeeded) {
            ReflexDecision.AUTO_SAFE
        } else {
            ReflexDecision.FAILED
        }
        observe(request, decision)
    }

    private fun observe(request: ToolRegistry.Request, decision: ReflexDecision) {
        try {
            reflexObserver?.observe(request, decision)
        } catch (ignored: RuntimeException) {
            // Observation must never break tool execution.
        }
    }

    private fun permitted(request: ToolRegistry.Request): Boolean =
        try {
            permission.allowed(request)
        } catch (ignored: RuntimeException) {
            false
        }

    private fun execute(request: ToolRegistry.Request): Outcome {
        val result = try {
            checkNotNull(handler.execute(request)) { "Missing execution result" }
        } catch (e: Exception) {
            AndroidActionExecutor.ActionResult(false, "FAILED", e.message ?: "Action failed")
        }
        return Outcome(result.status, null, result)
    }

    private fun permissionDenied(request: ToolRegistry.Request?): Outcome {
        var message: String? = null
        try {
            message = permission.denialMessage(request)
        } catch (ignored: RuntimeException) {
            // Fall through to the default message below.
        }
        if (message == null || message.javaTrim().isEmpty()) {
            message = when (request?.tool) {
                Tool.FLASHLIGHT ->
                    "Grant Camera permission in Android app settings to control the flashlight."
                Tool.WEATHER -> "Enable network tools in Settings before fetching weather."
                Tool.WEB_SEARCH ->
                    "Configure an HTTPS SearXNG endpoint and enable Web search in Settings."
                Tool.LIST_NOTIFICATIONS ->
                    "Enable notification access in Settings, choose allowed apps, and grant system notification access."
                Tool.LIST_EVENTS, Tool.CREATE_EVENT, Tool.UPDATE_EVENT, Tool.DELETE_EVENT ->
                    "Calendar permission or a picked calendar is unavailable."
                Tool.FS_LIST, Tool.FS_SEARCH, Tool.FS_READ, Tool.NOTE_CREATE,
                Tool.FS_WRITE, Tool.FS_APPEND, Tool.FS_EDIT, Tool.FS_DELETE ->
                    "Pick a Local Workspace folder in Settings before accessing files or notes."
                Tool.LOOKUP_CONTACT -> "Grant Contacts permission in Settings → External Tools & Shortcuts."
                else -> "Required permission or policy is unavailable."
            }
        }
        return denied("PERMISSION_DENIED", message)
    }

    private fun remember(id: String?, outcome: Outcome) {
        completed[id] = outcome
        while (completed.size > 64) completed.remove(completed.keys.iterator().next())
    }

    private fun expire() {
        for (proposal in ArrayList(pending.values)) {
            if (clock.asLong >= proposal.expires) {
                pending.remove(proposal.id)
                remember(proposal.id, denied("EXPIRED", "Action approval expired"))
            }
        }
    }

    @Suppress("TooManyFunctions", "LongMethod", "CyclomaticComplexMethod", "ReturnCount", "TooGenericExceptionCaught")
    companion object {
        private const val FS_WRITE_INLINE_PREVIEW_CHARS = 4000

        @JvmStatic
        fun risk(request: ToolRegistry.Request?): Risk {
            if (request == null || request is ToolRegistry.ExternalToolRequest) return Risk.CONFIRM
            return when (request.tool) {
                Tool.FLASHLIGHT, Tool.TIMER, Tool.SHOW_ALARMS, Tool.APPLICATION, Tool.SETTINGS,
                Tool.CURRENT_TIME, Tool.CALCULATOR, Tool.UNIT_CONVERT, Tool.WEATHER, Tool.WEB_SEARCH,
                Tool.SEARCH_TOOLS, Tool.FS_LIST, Tool.FS_SEARCH, Tool.FS_READ, Tool.LOOKUP_CONTACT -> Risk.SAFE
                Tool.VOLUME ->
                    if (request is ToolRegistry.VolumeRequest && request.stream.equals("music")) {
                        Risk.SAFE
                    } else {
                        Risk.CONFIRM
                    }
                else -> Risk.CONFIRM
            }
        }

        private fun denied(code: String, message: String?): Outcome =
            Outcome(code, null, AndroidActionExecutor.ActionResult(false, code, message))

        @JvmStatic
        fun title(request: ToolRegistry.Request): String = when (request.tool) {
            // Every other tool's title matches its wire-name title in titleForWireName below.
            Tool.TIMER -> "Timer request"
            Tool.ALARM -> "Alarm request"
            Tool.SEND_MESSAGE -> "Send message (open composer)"
            Tool.EXTERNAL ->
                if (request is ToolRegistry.ExternalToolRequest) {
                    if (request.externalWireName.startsWith("mcp.")) "MCP tool" else "External shortcut"
                } else {
                    "External tool"
                }
            else -> titleForWireName(request.tool.wireName)
        }

        @JvmStatic
        fun describe(request: ToolRegistry.Request): String {
            val out = StringBuilder(title(request))
            for (entry in request.arguments.entries) {
                out.append('\n').append(entry.key).append(": ")
                val value = entry.value
                if (value !is String) {
                    out.append(java.lang.String.valueOf(value))
                    continue
                }
                out.append('"')
                out.appendEscaped(value)
                out.append('"')
            }
            appendCalendarReadback(out, request)
            return out.toString()
        }

        /**
         * Human-readable card summary for UI display. Formats calendar, reminder, workspace, external, and
         * web-search requests cleanly (local times, diff previews, no raw epochs or empty optional fields),
         * while delegating other tools to [describe].
         */
        @JvmStatic
        fun formatForDisplay(request: ToolRegistry.Request?, pickedCalendarLabel: String?): String =
            formatForDisplay(request, pickedCalendarLabel, false)

        @JvmStatic
        fun formatForDisplay(request: ToolRegistry.Request?, pickedCalendarLabel: String?, tainted: Boolean): String {
            val body = formatBodyForDisplay(request, pickedCalendarLabel)
            if (!tainted) return body
            return body + "\n\nNote: Proposed while reading attached/external content. Verify details before approving."
        }

        private fun formatBodyForDisplay(request: ToolRegistry.Request?, pickedCalendarLabel: String?): String {
            if (request == null) return "Android action"
            return when (request) {
                is ToolRegistry.ExternalToolRequest -> {
                    val summary: String? = request.displaySummary
                    summary?.javaTrim()?.takeIf { it.isNotEmpty() }
                        ?: (title(request) + "\nTool: " + request.externalWireName)
                }
                is ToolRegistry.LookupContactRequest ->
                    title(request) + "\nQuery: " + request.query + "\nLimit: " + request.limit
                is ToolRegistry.CreateEventRequest -> {
                    val out = StringBuilder(title(request))
                    out.append("\nTitle: ")
                    out.appendEscaped(request.title)
                    if (request.allDay) {
                        out.append("\nDate: ")
                            .append(formatLocalDateRange(request.startEpochSec, request.endEpochSec))
                            .append(" (All day)")
                    } else {
                        out.append("\nWhen: ").append(formatLocalTime(request.startEpochSec))
                            .append(" – ").append(formatLocalTime(request.endEpochSec))
                    }
                    appendTrimmedField(out, "\nCalendar: ", pickedCalendarLabel)
                    appendTrimmedField(out, "\nLocation: ", request.location)
                    appendTrimmedField(out, "\nNotes: ", request.notes)
                    out.toString()
                }
                is ToolRegistry.UpdateEventRequest -> {
                    val out = StringBuilder(title(request))
                    out.append("\nTitle: ")
                    out.appendEscaped(request.title)
                    out.append("\nWhen: ").append(formatLocalTime(request.startEpochSec))
                        .append(" – ").append(formatLocalTime(request.endEpochSec))
                    out.append("\nEvent ID: ")
                    out.appendEscaped(request.eventId)
                    out.toString()
                }
                is ToolRegistry.ListEventsRequest ->
                    title(request) + "\nWindow: " + formatLocalTime(request.windowStartEpochSec) +
                        " – " + formatLocalTime(request.windowEndEpochSec) + "\nLimit: " + request.limit
                is ToolRegistry.DeleteEventRequest -> {
                    val out = StringBuilder(title(request))
                    out.append("\nEvent ID: ")
                    out.appendEscaped(request.eventId)
                    out.toString()
                }
                is ToolRegistry.ReminderRequest -> {
                    val out = StringBuilder(title(request))
                    appendFieldIfNotEmpty(out, "\nTitle: ", request.title)
                    out.append("\nWhen: ").append(formatLocalTime(request.whenEpochSec))
                    appendFieldIfNotEmpty(out, "\nDetails: ", request.body)
                    out.toString()
                }
                is ToolRegistry.WebSearchRequest -> {
                    val out = StringBuilder(title(request))
                    out.append("\nQuery: ")
                    out.appendEscaped(request.query)
                    val timeRange: String? = request.timeRange
                    if (timeRange != null && timeRange.isNotEmpty()) out.append("\nRange: ").append(timeRange)
                    out.toString()
                }
                is ToolRegistry.NoteCreateRequest -> {
                    val out = StringBuilder(title(request))
                    out.append("\nTitle: ")
                    out.appendEscaped(request.title)
                    appendFieldIfNotEmpty(out, "\nFolder: ", request.folder)
                    appendFieldIfNotEmpty(out, "\nTags: ", request.tags)
                    out.append("\nPreview:\n").append(truncatePreview(request.content, 240))
                    out.toString()
                }
                is ToolRegistry.FsWriteRequest ->
                    title(request) + "\nFile: " + request.path + "\n" + formatWritePreview(request.content)
                is ToolRegistry.FsAppendRequest ->
                    title(request) + "\nFile: " + request.path + "\nAppend:\n" + truncatePreview(request.content, 240)
                is ToolRegistry.FsEditRequest ->
                    title(request) + "\nFile: " + request.path +
                        "\n- " + truncatePreview(request.oldText, 140) +
                        "\n+ " + truncatePreview(request.newText, 140)
                is ToolRegistry.FsDeleteRequest -> title(request) + "\nFile: " + request.path
                is ToolRegistry.TimerRequest -> {
                    val out = StringBuilder("Set a timer for ")
                        .append(humanDuration(request.seconds)).append('?')
                    appendFieldIfNotEmpty(out, "\nLabel: ", request.label)
                    out.toString()
                }
                is ToolRegistry.AlarmRequest -> {
                    val out = StringBuilder("Set an alarm for ")
                        .append(String.format(Locale.US, "%02d:%02d", request.hour, request.minute))
                        .append('?')
                    appendFieldIfNotEmpty(out, "\nLabel: ", request.label)
                    if (request.days.isNotEmpty()) {
                        out.append("\nRepeats: ").append(request.days.joinToString(", ") { weekdayName(it) })
                    }
                    out.toString()
                }
                else -> describe(request)
            }
        }

        /** Human duration for consent copy: 300 -> "5 minutes", 75 -> "1 minute 15 seconds". */
        @JvmStatic
        fun humanDuration(totalSeconds: Int): String {
            val parts = durationParts(totalSeconds)
            val units = arrayOf("hour", "minute", "second")
            val words = parts.indices
                .filter { parts[it] > 0 }
                .map { "${parts[it]} ${units[it]}${if (parts[it] == 1) "" else "s"}" }
            return if (words.isEmpty()) "0 seconds" else words.joinToString(" ")
        }

        /** [hours, minutes, seconds] for a non-negative duration; negatives clamp to zero. */
        @JvmStatic
        fun durationParts(totalSeconds: Int): IntArray {
            val safe = maxOf(0, totalSeconds)
            return intArrayOf(safe / 3600, (safe % 3600) / 60, safe % 60)
        }

        private fun weekdayName(calendarDay: Int): String =
            arrayOf("", "Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
                .getOrElse(calendarDay) { calendarDay.toString() }

        private fun appendTrimmedField(out: StringBuilder, label: String, value: String?) {
            if (value != null && value.javaTrim().isNotEmpty()) {
                out.append(label)
                out.appendEscaped(value.javaTrim())
            }
        }

        private fun appendFieldIfNotEmpty(out: StringBuilder, label: String, value: String?) {
            if (value != null && value.isNotEmpty()) {
                out.append(label)
                out.appendEscaped(value)
            }
        }

        private fun formatWritePreview(content: String?): String {
            val clean = content?.replace("\r\n", "\n") ?: ""
            val chars = clean.length
            var lines = if (chars == 0) 0 else 1
            for (i in 0 until chars) {
                if (clean[i] == '\n') lines++
            }
            val out = StringBuilder()
            out.append("Size: ").append(chars).append(" chars · ").append(lines).append(" lines\n")
            out.append("Content:\n")
            if (chars <= FS_WRITE_INLINE_PREVIEW_CHARS) {
                out.append(clean)
            } else {
                out.append(clean, 0, FS_WRITE_INLINE_PREVIEW_CHARS)
                out.append("\n[Preview truncated — showing ")
                    .append(FS_WRITE_INLINE_PREVIEW_CHARS)
                    .append(" of ").append(chars).append(" chars / ")
                    .append(lines).append(" lines]")
            }
            return out.toString()
        }

        private fun truncatePreview(text: String?, max: Int): String {
            if (text == null) return ""
            val clean = text.replace("\r\n", "\n").javaTrim()
            return if (clean.length <= max) clean else clean.substring(0, max) + "…"
        }

        /** Strips internal prompt-boundary markers (e.g. `UNTRUSTED_CALENDAR`) for human UI display. */
        @JvmStatic
        fun stripUntrustedPrefix(message: String?): String =
            if (message.isNullOrEmpty()) "" else message.replaceFirst(Regex("^UNTRUSTED_[A-Z_]+\\s*"), "").javaTrim()

        /** Returns the effective wire name for a validated request (including dynamic external/MCP wire names). */
        @JvmStatic
        fun wireName(request: ToolRegistry.Request?): String {
            if (request == null) return "tool"
            if (request is ToolRegistry.ExternalToolRequest) return request.externalWireName
            return request.tool.wireName
        }

        /** Human-readable title from a stored wire name (for History & restored live chat tool rows). */
        @JvmStatic
        fun titleForWireName(wireName: String?): String {
            if (wireName == null || wireName.javaTrim().isEmpty()) return "Tool call"
            val w = wireName.javaTrim()
            return when (w) {
                "toggle_flashlight" -> "Flashlight"
                "set_volume" -> "Audio volume"
                "set_timer" -> "Set timer"
                "set_alarm" -> "Set alarm"
                "show_alarms" -> "Show alarms"
                "open_application" -> "Open app"
                "open_settings" -> "Open settings"
                "copy_text" -> "Copy text"
                "share_text" -> "Share text"
                "set_reminder" -> "Reminder"
                "current_time" -> "Current time"
                "calculator" -> "Calculator"
                "unit_convert" -> "Unit conversion"
                "weather" -> "Weather"
                "web_search" -> "Web search"
                "search_tools" -> "Search tools"
                "list_notifications" -> "List notifications"
                "draft_message" -> "Draft message"
                "send_message" -> "Send message"
                "list_events" -> "List calendar events"
                "create_event" -> "Create calendar event"
                "update_event" -> "Update calendar event"
                "delete_event" -> "Delete calendar event"
                "fs_list" -> "List workspace files"
                "fs_search" -> "Search workspace"
                "fs_read" -> "Read workspace file"
                "note_create" -> "Create Markdown note"
                "fs_write" -> "Create workspace file"
                "fs_append" -> "Append to file"
                "fs_edit" -> "Edit workspace file"
                "fs_delete" -> "Delete workspace file"
                "lookup_contact" -> "Look up contact"
                else -> when {
                    w.startsWith("mcp.") -> "MCP · " + wireSuffix(w)
                    w.startsWith("shortcut.") -> "Shortcut · " + wireSuffix(w)
                    else -> w
                }
            }
        }

        private fun wireSuffix(w: String): String {
            val dot = w.lastIndexOf('.')
            return if (dot >= 0 && dot + 1 < w.length) w.substring(dot + 1) else w
        }

        /** Short one-line argument target for collapsed Antigravity-style tool rows. */
        @JvmStatic
        fun compactSummary(request: ToolRegistry.Request?): String = compactToolSummary(request)

        /** Short one-line argument target parsed from stored JSON arguments (for History / restored turns). */
        @JvmStatic
        fun compactSummaryFromJson(wireName: String?, argumentsJson: String?): String =
            compactToolSummaryFromJson(wireName, argumentsJson)

        private fun StringBuilder.appendEscaped(text: String?) {
            if (text == null) return
            for (c in text) {
                if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT.toInt() ||
                    c == '\u2028' || c == '\u2029'
                ) {
                    append(String.format(Locale.ROOT, "\\u%04X", c.code))
                } else {
                    if (c == '"' || c == '\\') append('\\')
                    append(c)
                }
            }
        }

        private fun appendCalendarReadback(out: StringBuilder, request: ToolRegistry.Request?) {
            if (request == null) return
            try {
                when (request) {
                    is ToolRegistry.ListEventsRequest ->
                        out.append('\n').append("window (local): ")
                            .append(formatLocalTime(request.windowStartEpochSec))
                            .append(" - ").append(formatLocalTime(request.windowEndEpochSec))
                    is ToolRegistry.CreateEventRequest -> {
                        out.append('\n').append("title (local read-back): ").append(request.title)
                        out.append('\n').append("time (local): ").append(formatLocalTime(request.startEpochSec))
                            .append(" - ").append(formatLocalTime(request.endEpochSec))
                    }
                    is ToolRegistry.UpdateEventRequest -> {
                        out.append('\n').append("title (local read-back): ").append(request.title)
                        out.append('\n').append("time (local): ").append(formatLocalTime(request.startEpochSec))
                            .append(" - ").append(formatLocalTime(request.endEpochSec))
                    }
                }
            } catch (ignored: RuntimeException) {
                // Read-back must not fail proposal display.
            }
        }

        private fun formatLocalDateRange(startEpochSec: Long, endEpochSec: Long): String =
            try {
                val zone = ZoneId.systemDefault()
                val start = Instant.ofEpochSecond(startEpochSec).atZone(zone).toLocalDate()
                val end = Instant.ofEpochSecond(maxOf(startEpochSec, endEpochSec)).atZone(zone).toLocalDate()
                if (!end.isAfter(start.plusDays(1))) start.toString() else start.toString() + " – " + end.minusDays(1)
            } catch (ignored: RuntimeException) {
                formatLocalTime(startEpochSec)
            }

        private fun formatLocalTime(epochSec: Long): String =
            try {
                Instant.ofEpochSecond(epochSec).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z", Locale.ROOT))
            } catch (ignored: RuntimeException) {
                java.lang.String.valueOf(epochSec)
            }
    }
}

// Preserves Java nulls in fields whose non-null Kotlin type existing callers rely on.
@Suppress("UNCHECKED_CAST", "UnsafeCast")
private fun <T> unchecked(value: T?): T = value as T
