package com.notcherry.lfm3pocket

/** Strict adapter for validated calendar tool arguments. */
class CalendarActionExecutor(gateway: CalendarGateway?) : AndroidActionExecutor {
    private val gateway: CalendarGateway = gateway ?: throw IllegalArgumentException("Missing calendar gateway")

    @Suppress("TooGenericExceptionCaught")
    override fun execute(
        approvedToolName: String?,
        validatedArguments: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult {
        if (validatedArguments == null) return invalid("Missing arguments.")
        return try {
            dispatchTool(approvedToolName, validatedArguments)
        } catch (e: IllegalArgumentException) {
            invalid(e.message ?: "Calendar arguments are invalid.")
        } catch (_: RuntimeException) {
            AndroidActionExecutor.ActionResult(false, "CALENDAR_FAILED", "Calendar action failed.")
        }
    }

    private fun dispatchTool(
        approvedToolName: String?,
        arguments: Map<String, String>,
    ): AndroidActionExecutor.ActionResult =
        when (approvedToolName) {
            "list_events" -> {
                requireKeys(arguments, "window_start_epoch_sec", "window_end_epoch_sec", "limit")
                val start = parseLong(arguments["window_start_epoch_sec"], "window_start_epoch_sec")
                val end = parseLong(arguments["window_end_epoch_sec"], "window_end_epoch_sec")
                val limit = parseInt(arguments["limit"], "limit")
                gateway.listEvents(start, end, limit)
            }
            "create_event" -> {
                requireKeys(
                    arguments,
                    "title",
                    "start_epoch_sec",
                    "end_epoch_sec",
                    "calendar_id",
                    "all_day",
                    "location",
                    "notes",
                )
                val title = requireString(arguments["title"], "title")
                val start = parseLong(arguments["start_epoch_sec"], "start_epoch_sec")
                val end = parseLong(arguments["end_epoch_sec"], "end_epoch_sec")
                val calendarId = arguments["calendar_id"] ?: ""
                val allDay = parseBoolean(arguments["all_day"], "all_day")
                val location = arguments["location"] ?: ""
                val notes = arguments["notes"] ?: ""
                gateway.createEvent(title, start, end, calendarId, allDay, location, notes)
            }
            "update_event" -> {
                requireKeys(arguments, "event_id", "title", "start_epoch_sec", "end_epoch_sec")
                val eventId = requireString(arguments["event_id"], "event_id")
                val title = requireString(arguments["title"], "title")
                val start = parseLong(arguments["start_epoch_sec"], "start_epoch_sec")
                val end = parseLong(arguments["end_epoch_sec"], "end_epoch_sec")
                gateway.updateEvent(eventId, title, start, end)
            }
            "delete_event" -> {
                requireKeys(arguments, "event_id")
                val eventId = requireString(arguments["event_id"], "event_id")
                gateway.deleteEvent(eventId)
            }
            else -> AndroidActionExecutor.ActionResult(false, "UNKNOWN_TOOL", "This Android action is not enabled.")
        }

    companion object {
        private fun requireKeys(arguments: Map<String, String?>, vararg keys: String) {
            require(arguments.size == keys.size) { "Unexpected calendar arguments." }
            for (key in keys) {
                require(arguments.containsKey(key)) { "Missing argument: $key" }
            }
        }

        private fun requireString(value: String?, key: String): String =
            requireNotNull(value) { "$key is required." }

        private fun parseLong(value: String?, key: String): Long {
            val nonNull = requireNotNull(value) { "$key is required." }
            return try {
                nonNull.trim { it <= ' ' }.toLong()
            } catch (_: NumberFormatException) {
                throw IllegalArgumentException("$key must be an integer.")
            }
        }

        private fun parseInt(value: String?, key: String): Int {
            val nonNull = requireNotNull(value) { "$key is required." }
            return try {
                nonNull.trim { it <= ' ' }.toInt()
            } catch (_: NumberFormatException) {
                throw IllegalArgumentException("$key must be an integer.")
            }
        }

        private fun parseBoolean(value: String?, key: String): Boolean =
            when (value) {
                "true" -> true
                "false" -> false
                else -> throw IllegalArgumentException("$key must be boolean.")
            }

        private fun invalid(message: String): AndroidActionExecutor.ActionResult =
            AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", message)
    }
}
