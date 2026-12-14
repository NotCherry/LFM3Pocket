package com.notcherry.lfm3pocket

import java.time.DateTimeException
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.function.Supplier

/** Formats the current wall clock for an optional IANA timezone. */
object CurrentTimeTool {
    private val FORMAT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX '('zzzz')'", Locale.ROOT)

    @JvmStatic
    fun format(timezone: String?, now: Supplier<ZonedDateTime>): String {
        val zone = try {
            val trimmed = timezone?.trim { it <= ' ' }
            if (trimmed.isNullOrEmpty()) ZoneId.systemDefault() else ZoneId.of(trimmed)
        } catch (_: DateTimeException) {
            throw IllegalArgumentException("Unknown timezone")
        }
        val instant = now.get().withZoneSameInstant(zone)
        return "UNTRUSTED_TIME ${FORMAT.format(instant)} zone=${zone.id}"
    }

    @JvmStatic
    fun format(timezone: String?): String = format(timezone) { ZonedDateTime.now() }
}
