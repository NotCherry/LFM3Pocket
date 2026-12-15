package com.notcherry.lfm3pocket

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Collections
import java.util.function.LongSupplier
import java.util.regex.Pattern

/**
 * Validation produces data only. Authorization and Android execution are separate mandatory steps.
 *
 * Mechanical Java-to-Kotlin conversion (ADR 0070); validation behavior preserved exactly.
 */
@Suppress("LargeClass", "TooManyFunctions", "ComplexCondition", "UseRequire")
class ToolRegistry @JvmOverloads constructor(
    nowEpochSec: LongSupplier? = LongSupplier { System.currentTimeMillis() / 1000L },
    externalProviders: List<ExternalToolProvider?>? = Collections.emptyList(),
) {
    private val nowEpochSec: LongSupplier =
        nowEpochSec ?: throw IllegalArgumentException("Missing clock")
    private val externalProviders: List<ExternalToolProvider?> =
        if (externalProviders == null) {
            Collections.emptyList()
        } else {
            Collections.unmodifiableList(ArrayList(externalProviders))
        }

    enum class Tool(@JvmField val wireName: String) {
        FLASHLIGHT("toggle_flashlight"),
        VOLUME("set_volume"),
        TIMER("set_timer"),
        ALARM("set_alarm"),
        REMINDER("set_reminder"),
        SHOW_ALARMS("show_alarms"),
        APPLICATION("open_application"),
        SETTINGS("open_settings"),
        COPY("copy_text"),
        SHARE("share_text"),
        CURRENT_TIME("current_time"),
        CALCULATOR("calculator"),
        UNIT_CONVERT("unit_convert"),
        WEATHER("weather"),
        LIST_NOTIFICATIONS("list_notifications"),
        DRAFT_MESSAGE("draft_message"),
        SEND_MESSAGE("send_message"),
        LIST_EVENTS("list_events"),
        CREATE_EVENT("create_event"),
        UPDATE_EVENT("update_event"),
        DELETE_EVENT("delete_event"),
        WEB_SEARCH("web_search"),
        SEARCH_TOOLS("search_tools"),
        FS_LIST("fs_list"),
        FS_SEARCH("fs_search"),
        FS_READ("fs_read"),
        NOTE_CREATE("note_create"),
        FS_WRITE("fs_write"),
        FS_APPEND("fs_append"),
        FS_EDIT("fs_edit"),
        FS_DELETE("fs_delete"),
        LOOKUP_CONTACT("lookup_contact"),
        EXTERNAL("external"),
    }

    abstract class Request internal constructor(
        @JvmField val tool: Tool,
        arguments: Map<String, Any?>,
    ) {
        @JvmField
        val arguments: Map<String, Any?> = Collections.unmodifiableMap(LinkedHashMap(arguments))
    }

    class FlashlightRequest internal constructor(a: Map<String, Any?>) : Request(Tool.FLASHLIGHT, a) {
        @JvmField
        val on: Boolean = a["on"] as Boolean
    }

    class VolumeRequest internal constructor(a: Map<String, Any?>) : Request(Tool.VOLUME, a) {
        @JvmField
        val stream: String = a["stream"] as String

        @JvmField
        val percent: Int = a["percent"] as Int
    }

    class TimerRequest internal constructor(a: Map<String, Any?>) : Request(Tool.TIMER, a) {
        @JvmField
        val seconds: Int = a["seconds"] as Int

        @JvmField
        val label: String = a["label"] as String
    }

    class AlarmRequest internal constructor(a: Map<String, Any?>) : Request(Tool.ALARM, a) {
        @JvmField
        val hour: Int = a["hour"] as Int

        @JvmField
        val minute: Int = a["minute"] as Int

        @JvmField
        val label: String = a["label"] as String

        @JvmField
        val days: List<Int> = run {
            val raw = a["days"]
            if (raw is List<*>) {
                @Suppress("UNCHECKED_CAST")
                Collections.unmodifiableList(ArrayList(raw as List<Int>))
            } else {
                Collections.emptyList()
            }
        }
    }

    class ReminderRequest internal constructor(a: Map<String, Any?>) : Request(Tool.REMINDER, a) {
        @JvmField
        val whenEpochSec: Long = run {
            val w = a["when_epoch_sec"]
            if (w is Long) w else (w as Number).toLong()
        }

        @JvmField
        val title: String = a["title"] as String

        @JvmField
        val body: String = a["body"] as String
    }

    class ShowAlarmsRequest internal constructor(a: Map<String, Any?>) : Request(Tool.SHOW_ALARMS, a)

    class ApplicationRequest internal constructor(a: Map<String, Any?>) : Request(Tool.APPLICATION, a) {
        @JvmField
        val packageName: String = a["package"] as String
    }

    class SettingsRequest internal constructor(a: Map<String, Any?>) : Request(Tool.SETTINGS, a) {
        @JvmField
        val page: String = a["page"] as String
    }

    class TextRequest internal constructor(tool: Tool, a: Map<String, Any?>) : Request(tool, a) {
        @JvmField
        val text: String = a["text"] as String
    }

    class CurrentTimeRequest internal constructor(a: Map<String, Any?>) : Request(Tool.CURRENT_TIME, a) {
        @JvmField
        val timezone: String = a["timezone"] as String
    }

    class CalculatorRequest internal constructor(a: Map<String, Any?>) : Request(Tool.CALCULATOR, a) {
        @JvmField
        val expression: String = a["expression"] as String
    }

    class UnitConvertRequest internal constructor(a: Map<String, Any?>) : Request(Tool.UNIT_CONVERT, a) {
        @JvmField
        val value: Double = (a["value"] as Number).toDouble()

        @JvmField
        val fromUnit: String = a["from"] as String

        @JvmField
        val toUnit: String = a["to"] as String
    }

    class WeatherRequest internal constructor(a: Map<String, Any?>) : Request(Tool.WEATHER, a) {
        @JvmField
        val location: String? = a["location"] as String?

        @JvmField
        val latitude: Double? =
            if (a.containsKey("latitude")) (a["latitude"] as Number).toDouble() else null

        @JvmField
        val longitude: Double? =
            if (a.containsKey("longitude")) (a["longitude"] as Number).toDouble() else null
    }

    class ListNotificationsRequest internal constructor(a: Map<String, Any?>) :
        Request(Tool.LIST_NOTIFICATIONS, a) {
        @JvmField
        val limit: Int = a["limit"] as Int

        @JvmField
        val packageName: String = a["package"] as String
    }

    class DraftMessageRequest internal constructor(a: Map<String, Any?>) : Request(Tool.DRAFT_MESSAGE, a) {
        @JvmField
        val channel: String = a["channel"] as String

        @JvmField
        val to: String = if (a.containsKey("to")) a["to"] as String else ""

        @JvmField
        val body: String = a["body"] as String

        @JvmField
        val packageName: String? = if (a.containsKey("package")) a["package"] as String else null
    }

    class SendMessageRequest internal constructor(a: Map<String, Any?>) : Request(Tool.SEND_MESSAGE, a) {
        @JvmField
        val draftId: String = a["draft_id"] as String
    }

    class ListEventsRequest internal constructor(a: Map<String, Any?>) : Request(Tool.LIST_EVENTS, a) {
        @JvmField
        val windowStartEpochSec: Long = (a["window_start_epoch_sec"] as Number).toLong()

        @JvmField
        val windowEndEpochSec: Long = (a["window_end_epoch_sec"] as Number).toLong()

        @JvmField
        val limit: Int = (a["limit"] as Number).toInt()
    }

    class CreateEventRequest internal constructor(a: Map<String, Any?>) : Request(Tool.CREATE_EVENT, a) {
        @JvmField
        val title: String = a["title"] as String

        @JvmField
        val startEpochSec: Long = (a["start_epoch_sec"] as Number).toLong()

        @JvmField
        val endEpochSec: Long = (a["end_epoch_sec"] as Number).toLong()

        @JvmField
        val calendarId: String = a["calendar_id"] as String

        @JvmField
        val allDay: Boolean = a["all_day"] as Boolean

        @JvmField
        val location: String = a["location"] as String

        @JvmField
        val notes: String = a["notes"] as String
    }

    class UpdateEventRequest internal constructor(a: Map<String, Any?>) : Request(Tool.UPDATE_EVENT, a) {
        @JvmField
        val eventId: String = a["event_id"] as String

        @JvmField
        val title: String = a["title"] as String

        @JvmField
        val startEpochSec: Long = (a["start_epoch_sec"] as Number).toLong()

        @JvmField
        val endEpochSec: Long = (a["end_epoch_sec"] as Number).toLong()
    }

    class DeleteEventRequest internal constructor(a: Map<String, Any?>) : Request(Tool.DELETE_EVENT, a) {
        @JvmField
        val eventId: String = a["event_id"] as String
    }

    class WebSearchRequest internal constructor(a: Map<String, Any?>) : Request(Tool.WEB_SEARCH, a) {
        @JvmField
        val query: String = a["query"] as String

        @JvmField
        val timeRange: String = a["time_range"] as String
    }

    class SearchToolsRequest internal constructor(a: Map<String, Any?>) : Request(Tool.SEARCH_TOOLS, a) {
        @JvmField
        val query: String = a["query"] as String
    }

    class FsListRequest internal constructor(a: Map<String, Any?>) : Request(Tool.FS_LIST, a) {
        @JvmField
        val path: String = a["path"] as String

        @JvmField
        val maxDepth: Int = (a["max_depth"] as Number).toInt()
    }

    class FsSearchRequest internal constructor(a: Map<String, Any?>) : Request(Tool.FS_SEARCH, a) {
        @JvmField
        val query: String = a["query"] as String

        @JvmField
        val path: String = a["path"] as String
    }

    class FsReadRequest internal constructor(a: Map<String, Any?>) : Request(Tool.FS_READ, a) {
        @JvmField
        val path: String = a["path"] as String

        @JvmField
        val startLine: Int = (a["start_line"] as Number).toInt()

        @JvmField
        val maxLines: Int = (a["max_lines"] as Number).toInt()
    }

    class NoteCreateRequest internal constructor(a: Map<String, Any?>) : Request(Tool.NOTE_CREATE, a) {
        @JvmField
        val title: String = a["title"] as String

        @JvmField
        val content: String = a["content"] as String

        @JvmField
        val folder: String = a["folder"] as String

        @JvmField
        val tags: String = a["tags"] as String
    }

    class FsWriteRequest internal constructor(a: Map<String, Any?>) : Request(Tool.FS_WRITE, a) {
        @JvmField
        val path: String = a["path"] as String

        @JvmField
        val content: String = a["content"] as String
    }

    class FsAppendRequest internal constructor(a: Map<String, Any?>) : Request(Tool.FS_APPEND, a) {
        @JvmField
        val path: String = a["path"] as String

        @JvmField
        val content: String = a["content"] as String
    }

    class FsEditRequest internal constructor(a: Map<String, Any?>) : Request(Tool.FS_EDIT, a) {
        @JvmField
        val path: String = a["path"] as String

        @JvmField
        val oldText: String = a["old_text"] as String

        @JvmField
        val newText: String = a["new_text"] as String
    }

    class FsDeleteRequest internal constructor(a: Map<String, Any?>) : Request(Tool.FS_DELETE, a) {
        @JvmField
        val path: String = a["path"] as String
    }

    class LookupContactRequest internal constructor(a: Map<String, Any?>) : Request(Tool.LOOKUP_CONTACT, a) {
        @JvmField
        val query: String = a["query"] as String

        @JvmField
        val limit: Int = (a["limit"] as Number).toInt()
    }

    class ExternalToolRequest internal constructor(
        @JvmField val externalWireName: String,
        displaySummary: String?,
        a: Map<String, Any?>,
        /** Untrusted MCP annotation: may only tighten confirmation (ADR 0025). */
        @JvmField val mcpDestructiveHint: Boolean,
        @JvmField val mcpReadOnlyHint: Boolean,
    ) : Request(Tool.EXTERNAL, a) {
        @JvmField
        val displaySummary: String = displaySummary ?: ""
    }

    class Parsed internal constructor(
        @JvmField val request: Request?,
        @JvmField val status: String,
        @JvmField val message: String?,
    ) {
        fun isValid(): Boolean = request != null
    }

    @Suppress("UNCHECKED_CAST", "ReturnCount", "SwallowedException")
    fun parse(json: String?): Parsed {
        val root: Any?
        try {
            root = StrictToolJson.parse(json)
        } catch (e: IllegalArgumentException) {
            return reject("INVALID_JSON", "Malformed or excessive tool JSON")
        }
        if (root !is Map<*, *>) return reject("INVALID_REQUEST", "Expected one tool request object")
        val call = root as Map<String, Any?>
        if (call.size != 2 || call["tool"] !is String || call["arguments"] !is Map<*, *>) {
            return reject("INVALID_REQUEST", "Expected exactly tool and arguments")
        }
        return parseCall(call["tool"] as String, call["arguments"] as Map<String, Any?>)
    }

    /** Validates an already-extracted tool name and raw arguments map (used by XML/Pythonic/JSON parsers). */
    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth", "ReturnCount")
    fun parseCall(toolName: String?, rawArgs: Map<String, Any?>?): Parsed {
        if (toolName == null || rawArgs == null) {
            return reject("INVALID_REQUEST", "Expected tool name and arguments")
        }
        var selected: Tool? = null
        for (tool in Tool.entries) {
            if (tool != Tool.EXTERNAL && tool.wireName == toolName) {
                selected = tool
                break
            }
        }
        if (selected == null) {
            for (provider in externalProviders) {
                if (provider != null && provider.supportsTool(toolName)) {
                    val clean = LinkedHashMap<String, Any?>()
                    if (rawArgs.size > 24) return reject("INVALID_ARGUMENTS", "Too many arguments for external tool")
                    for ((k, v) in rawArgs) {
                        @Suppress("SENSELESS_COMPARISON")
                        if (k == null || k.isEmpty() || k.length > 64) {
                            return reject("INVALID_ARGUMENTS", "Invalid argument key")
                        }
                        if (v is String && (v.length > 8000 || v.indexOf('\u0000') >= 0)) {
                            return reject("INVALID_ARGUMENTS", "Invalid argument value for $k")
                        }
                        clean[k] = v
                    }
                    val summary = provider.formatForDisplay(toolName, clean)
                    var destructiveHint = false
                    var readOnlyHint = false
                    if (provider is McpToolProvider) {
                        val def = provider.toolDefForWire(toolName)
                        if (def != null) {
                            destructiveHint = def.annotations.destructiveHint
                            readOnlyHint = def.annotations.readOnlyHint
                        }
                    }
                    return Parsed(
                        ExternalToolRequest(toolName, summary, clean, destructiveHint, readOnlyHint),
                        "VALIDATED",
                        "External tool validated; authorization still required",
                    )
                }
            }
            return reject("UNKNOWN_TOOL", "Tool is not allowlisted")
        }
        val args = LinkedHashMap(rawArgs)
        try {
            ToolArgValidator(nowEpochSec).validateArgs(selected, args)
        } catch (e: IllegalArgumentException) {
            return reject("INVALID_ARGUMENTS", e.message)
        }
        return Parsed(
            request(selected, args),
            "VALIDATED",
            "Arguments validated; authorization still required",
        )
    }

    companion object {
        private fun reject(status: String, message: String?): Parsed = Parsed(null, status, message)

        @Suppress("CyclomaticComplexMethod")
        private fun request(tool: Tool, args: Map<String, Any?>): Request = when (tool) {
            Tool.FLASHLIGHT -> FlashlightRequest(args)
            Tool.VOLUME -> VolumeRequest(args)
            Tool.TIMER -> TimerRequest(args)
            Tool.ALARM -> AlarmRequest(args)
            Tool.REMINDER -> ReminderRequest(args)
            Tool.SHOW_ALARMS -> ShowAlarmsRequest(args)
            Tool.APPLICATION -> ApplicationRequest(args)
            Tool.SETTINGS -> SettingsRequest(args)
            Tool.COPY, Tool.SHARE -> TextRequest(tool, args)
            Tool.CURRENT_TIME -> CurrentTimeRequest(args)
            Tool.CALCULATOR -> CalculatorRequest(args)
            Tool.UNIT_CONVERT -> UnitConvertRequest(args)
            Tool.WEATHER -> WeatherRequest(args)
            Tool.LIST_NOTIFICATIONS -> ListNotificationsRequest(args)
            Tool.DRAFT_MESSAGE -> DraftMessageRequest(args)
            Tool.SEND_MESSAGE -> SendMessageRequest(args)
            Tool.LIST_EVENTS -> ListEventsRequest(args)
            Tool.CREATE_EVENT -> CreateEventRequest(args)
            Tool.UPDATE_EVENT -> UpdateEventRequest(args)
            Tool.DELETE_EVENT -> DeleteEventRequest(args)
            Tool.WEB_SEARCH -> WebSearchRequest(args)
            Tool.SEARCH_TOOLS -> SearchToolsRequest(args)
            Tool.FS_LIST -> FsListRequest(args)
            Tool.FS_SEARCH -> FsSearchRequest(args)
            Tool.FS_READ -> FsReadRequest(args)
            Tool.NOTE_CREATE -> NoteCreateRequest(args)
            Tool.FS_WRITE -> FsWriteRequest(args)
            Tool.FS_APPEND -> FsAppendRequest(args)
            Tool.FS_EDIT -> FsEditRequest(args)
            Tool.FS_DELETE -> FsDeleteRequest(args)
            Tool.LOOKUP_CONTACT -> LookupContactRequest(args)
            Tool.EXTERNAL -> throw IllegalArgumentException("Unregistered tool")
        }

    }
}
