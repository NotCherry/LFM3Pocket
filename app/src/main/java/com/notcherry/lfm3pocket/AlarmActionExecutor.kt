package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.AndroidActionExecutor.ActionResult

/** Strict adapter for the validated set_alarm / show_alarms arguments. */
class AlarmActionExecutor(controller: AlarmController?) : AndroidActionExecutor {
    private val controller: AlarmController =
        requireNotNull(controller) { "Missing alarm controller" }

    override fun execute(approvedToolName: String?, validatedArguments: Map<String, String>?): ActionResult =
        when (approvedToolName) {
            "show_alarms" -> executeShowAlarms(validatedArguments)
            "set_alarm" -> executeSetAlarm(validatedArguments)
            else -> ActionResult(false, "UNKNOWN_TOOL", "This Android action is not enabled.")
        }

    private fun executeShowAlarms(arguments: Map<String, String>?): ActionResult =
        if (!arguments.isNullOrEmpty()) {
            ActionResult(false, "INVALID_ARGUMENTS", "show_alarms takes no arguments.")
        } else {
            controller.showAlarms()
        }

    private fun executeSetAlarm(arguments: Map<String, String>?): ActionResult =
        when {
            arguments == null ||
                !arguments.containsKey("hour") ||
                !arguments.containsKey("minute") ||
                !arguments.containsKey("label") ->
                ActionResult(false, "INVALID_ARGUMENTS", "Expected hour, minute, and label arguments.")
            arguments.size != REQUIRED_ARG_COUNT &&
                !(arguments.size == WITH_DAYS_ARG_COUNT && arguments.containsKey("days")) ->
                ActionResult(
                    false,
                    "INVALID_ARGUMENTS",
                    "Expected hour, minute, label, and optional days.",
                )
            else -> executeValidatedAlarm(
                arguments["hour"],
                arguments["minute"],
                arguments["label"],
                arguments["days"],
            )
        }

    private fun executeValidatedAlarm(
        hour: String?,
        minute: String?,
        label: String?,
        daysRaw: String?,
    ): ActionResult {
        val validHour = hour?.takeIf { TWO_DIGITS_REGEX.matches(it) }
        val validMinute = minute?.takeIf { TWO_DIGITS_REGEX.matches(it) }
        return if (validHour == null || validMinute == null || label == null) {
            ActionResult(false, "INVALID_ARGUMENTS", "Alarm time or label is invalid.")
        } else {
            parseAndRequest(validHour, validMinute, label, daysRaw)
        }
    }

    private fun parseAndRequest(
        hour: String,
        minute: String,
        label: String,
        daysRaw: String?,
    ): ActionResult {
        val days = try {
            parseDays(daysRaw)
        } catch (e: IllegalArgumentException) {
            return ActionResult(false, "INVALID_ARGUMENTS", e.message)
        }
        return try {
            controller.request(hour.toInt(), minute.toInt(), label, days)
        } catch (_: NumberFormatException) {
            ActionResult(false, "INVALID_ARGUMENTS", "Alarm time must be 00:00..23:59.")
        }
    }

    companion object {
        private const val REQUIRED_ARG_COUNT = 3
        private const val WITH_DAYS_ARG_COUNT = 4
        private const val MIN_WEEKDAY = 1
        private const val MAX_WEEKDAY = 7
        private val TWO_DIGITS_REGEX = Regex("[0-9]{1,2}")
        private val COMMA_PATTERN = java.util.regex.Pattern.compile(",")

        @JvmStatic
        fun parseDays(raw: String?): List<Int> {
            val days = ArrayList<Int>()
            val trimmed = raw?.trim { it <= ' ' }
            val text = when {
                trimmed.isNullOrEmpty() || trimmed == "[]" -> ""
                trimmed.startsWith("[") && trimmed.endsWith("]") ->
                    trimmed.substring(1, trimmed.length - 1).trim { it <= ' ' }
                else -> trimmed
            }
            if (text.isEmpty()) return days
            for (part in COMMA_PATTERN.split(text)) {
                val token = part.trim { it <= ' ' }
                require(token.isNotEmpty()) { "days entries must be Calendar weekdays 1..7" }
                val day = token.toInt()
                require(day in MIN_WEEKDAY..MAX_WEEKDAY && !days.contains(day)) {
                    "days entries must be unique Calendar weekdays 1..7"
                }
                days.add(day)
            }
            return days
        }
    }
}
