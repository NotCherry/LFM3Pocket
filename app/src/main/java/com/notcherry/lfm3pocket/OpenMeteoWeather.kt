package com.notcherry.lfm3pocket

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Open-Meteo geocoding + current forecast. No API key. Callers must gate on the
 * user-visible network-tools toggle and treat the returned text as untrusted.
 */
object OpenMeteoWeather {
    fun interface Transport {
        @Throws(Exception::class)
        fun get(url: String): String
    }

    class Report internal constructor(
        @JvmField val place: String,
        @JvmField val latitude: Double,
        @JvmField val longitude: Double,
        @JvmField val temperatureC: Double,
        @JvmField val windSpeedKmh: Double,
        @JvmField val weatherCode: Int,
        @JvmField val summary: String,
    )

    @JvmStatic
    @Throws(Exception::class)
    fun lookup(
        location: String?,
        latitude: Double?,
        longitude: Double?,
        transport: Transport?,
    ): Report {
        require(transport != null) { "Missing transport" }
        val lat: Double
        val lon: Double
        val place: String
        if (latitude != null && longitude != null) {
            require(latitude in -90.0..90.0 && longitude in -180.0..180.0) {
                "Coordinates are out of range"
            }
            lat = latitude
            lon = longitude
            place = String.format(Locale.ROOT, "%.4f,%.4f", lat, lon)
        } else if (!location.isNullOrBlankTrim()) {
            val trimmed = requireNotNull(location).trim { it <= ' ' }
            require(trimmed.length <= 100) { "Location is too long" }
            val geo = JSONObject(
                transport.get(
                    "https://geocoding-api.open-meteo.com/v1/search?name=" +
                        URLEncoder.encode(trimmed, StandardCharsets.UTF_8.name()) +
                        "&count=1&language=en&format=json",
                ),
            )
            val results = geo.optJSONArray("results")
            require(results != null && results.length() > 0) { "No matching place for that location" }
            val first = results.getJSONObject(0)
            lat = first.getDouble("latitude")
            lon = first.getDouble("longitude")
            val name = first.optString("name", trimmed)
            val country = first.optString("country", "")
            place = if (country.isEmpty()) name else "$name, $country"
        } else {
            throw IllegalArgumentException("Provide location or latitude and longitude")
        }
        val forecastUrl = String.format(
            Locale.ROOT,
            "https://api.open-meteo.com/v1/forecast?latitude=%.5f&longitude=%.5f" +
                "&current=temperature_2m,weather_code,wind_speed_10m&wind_speed_unit=kmh",
            lat,
            lon,
        )
        val forecast = JSONObject(transport.get(forecastUrl))
        val current = forecast.optJSONObject("current")
            ?: throw IllegalArgumentException("Forecast response missing current conditions")
        val temperature = current.getDouble("temperature_2m")
        val wind = current.optDouble("wind_speed_10m", Double.NaN)
        val code = current.optInt("weather_code", -1)
        val summary = String.format(
            Locale.ROOT,
            "UNTRUSTED_WEATHER place=%s temp_c=%.1f wind_kmh=%s code=%s (%s)",
            place,
            temperature,
            if (wind.isNaN()) "n/a" else String.format(Locale.ROOT, "%.1f", wind),
            if (code < 0) "n/a" else code.toString(),
            describeCode(code),
        )
        return Report(place, lat, lon, temperature, wind, code, summary)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun parseGeocodeAndForecast(geocodeJson: String, forecastJson: String): Report {
        val canned = Transport { url ->
            when {
                url.contains("geocoding-api.open-meteo.com") -> geocodeJson
                url.contains("api.open-meteo.com") -> forecastJson
                else -> throw IllegalArgumentException("Unexpected URL in test transport")
            }
        }
        val geo = JSONObject(geocodeJson)
        val results = geo.optJSONArray("results")
        require(results != null && results.length() > 0) { "No matching place for that location" }
        return lookup("fixture", null, null, canned)
    }

    /** Parses a forecast-only payload for coordinate lookups in tests. */
    @JvmStatic
    @Throws(Exception::class)
    fun parseForecast(place: String, lat: Double, lon: Double, forecastJson: String): Report {
        val canned = Transport { forecastJson }
        return lookup(null, lat, lon, canned)
    }

    @JvmStatic
    fun httpTransport(): Transport = Transport { url ->
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = 8000
        connection.readTimeout = 10000
        connection.setRequestProperty("Accept", "application/json")
        try {
            val code = connection.responseCode
            if (code < 200 || code >= 300) throw Exception("Weather returned HTTP $code")
            connection.inputStream.use { input ->
                BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { reader ->
                    val body = StringBuilder()
                    val buffer = CharArray(4096)
                    while (true) {
                        val n = reader.read(buffer)
                        if (n == -1) break
                        if (body.length + n > 500_000) throw Exception("Weather response is too large")
                        body.append(buffer, 0, n)
                    }
                    body.toString()
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    @JvmStatic
    fun describeCode(code: Int): String = when {
        code == 0 -> "clear"
        code in 1..3 -> "partly cloudy"
        code == 45 || code == 48 -> "fog"
        code in 51..67 -> "rain"
        code in 71..77 -> "snow"
        code in 80..82 -> "rain showers"
        code in 85..86 -> "snow showers"
        code >= 95 -> "thunderstorm"
        code < 0 -> "unknown"
        else -> "cloudy"
    }
}

private fun String?.isNullOrBlankTrim(): Boolean = this == null || trim { it <= ' ' }.isEmpty()
