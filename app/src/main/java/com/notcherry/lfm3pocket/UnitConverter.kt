package com.notcherry.lfm3pocket

import java.util.Collections
import java.util.Locale

/** Converts common length, mass, temperature, volume, and speed units. */
object UnitConverter {
    enum class Kind { LENGTH, MASS, TEMPERATURE, VOLUME, SPEED }

    private val FACTORS: Map<String, Factor> = buildFactors()

    private fun buildFactors(): Map<String, Factor> {
        val map = LinkedHashMap<String, Factor>()
        // Length -> metres
        put(map, Kind.LENGTH, 1.0, "m", "meter", "meters", "metre", "metres")
        put(map, Kind.LENGTH, 0.01, "cm", "centimeter", "centimeters", "centimetre", "centimetres")
        put(map, Kind.LENGTH, 0.001, "mm", "millimeter", "millimeters", "millimetre", "millimetres")
        put(map, Kind.LENGTH, 1000.0, "km", "kilometer", "kilometers", "kilometre", "kilometres")
        put(map, Kind.LENGTH, 0.0254, "in", "inch", "inches")
        put(map, Kind.LENGTH, 0.3048, "ft", "foot", "feet")
        put(map, Kind.LENGTH, 0.9144, "yd", "yard", "yards")
        put(map, Kind.LENGTH, 1609.344, "mi", "mile", "miles")
        // Mass -> kilograms
        put(map, Kind.MASS, 1.0, "kg", "kilogram", "kilograms")
        put(map, Kind.MASS, 0.001, "g", "gram", "grams")
        put(map, Kind.MASS, 0.000001, "mg", "milligram", "milligrams")
        put(map, Kind.MASS, 1000.0, "t", "tonne", "tonnes", "metric_ton", "metric_tons")
        put(map, Kind.MASS, 0.45359237, "lb", "lbs", "pound", "pounds")
        put(map, Kind.MASS, 0.028349523125, "oz", "ounce", "ounces")
        // Volume -> litres
        put(map, Kind.VOLUME, 1.0, "l", "liter", "liters", "litre", "litres")
        put(map, Kind.VOLUME, 0.001, "ml", "milliliter", "milliliters", "millilitre", "millilitres")
        put(map, Kind.VOLUME, 3.785411784, "gal", "gallon", "gallons", "us_gallon", "us_gallons")
        put(map, Kind.VOLUME, 0.473176473, "cup", "cups", "us_cup", "us_cups")
        put(map, Kind.VOLUME, 0.01478676478125, "tbsp", "tablespoon", "tablespoons")
        put(map, Kind.VOLUME, 0.00492892159375, "tsp", "teaspoon", "teaspoons")
        // Speed -> metres per second
        put(map, Kind.SPEED, 1.0, "m_s", "m/s", "mps", "meter_per_second", "meters_per_second")
        put(map, Kind.SPEED, 1000.0 / 3600.0, "km_h", "km/h", "kph", "kilometer_per_hour", "kilometers_per_hour")
        put(map, Kind.SPEED, 1609.344 / 3600.0, "mph", "mi/h", "mile_per_hour", "miles_per_hour")
        put(map, Kind.SPEED, 0.514444, "kn", "kt", "knot", "knots")
        // Temperature (special-cased below)
        put(map, Kind.TEMPERATURE, 1.0, "c", "celsius", "centigrade", "deg_c", "°c")
        put(map, Kind.TEMPERATURE, 1.0, "f", "fahrenheit", "deg_f", "°f")
        put(map, Kind.TEMPERATURE, 1.0, "k", "kelvin", "deg_k")
        return Collections.unmodifiableMap(map)
    }

    @JvmStatic
    fun convert(value: Double, fromUnit: String?, toUnit: String?): Double {
        val from = lookup(fromUnit)
        val to = lookup(toUnit)
        if (from.kind != to.kind) {
            throw IllegalArgumentException("Cannot convert " + from.kind + " to " + to.kind)
        }
        if (from.kind == Kind.TEMPERATURE) {
            return fromTemperature(toTemperatureCelsius(value, from.canonical), to.canonical)
        }
        return value * from.toBase / to.toBase
    }

    @JvmStatic
    fun format(value: Double): String {
        if (value.isNaN() || value.isInfinite()) {
            throw IllegalArgumentException("Conversion result is not finite")
        }
        if (Math.abs(value) >= 1e-4 && value == Math.rint(value) && Math.abs(value) < 1e12) {
            return value.toLong().toString()
        }
        return String.format(Locale.ROOT, "%.6g", value)
    }

    private fun lookup(unit: String?): Factor {
        if (unit == null || unit.trim { it <= ' ' }.isEmpty()) {
            throw IllegalArgumentException("Unit is required")
        }
        return FACTORS[normalize(unit)]
            ?: throw IllegalArgumentException("Unsupported unit: " + unit.trim { it <= ' ' })
    }

    private fun normalize(unit: String): String {
        val out = StringBuilder()
        val value = unit.trim { it <= ' ' }.lowercase(Locale.ROOT)
        for (c in value) {
            if (c == '°') continue
            if (c == '-' || c == ' ' || c == '/') out.append('_') else out.append(c)
        }
        var normalized = out.toString()
        while (normalized.contains("__")) normalized = normalized.replace("__", "_")
        if (normalized.startsWith("_")) normalized = normalized.substring(1)
        if (normalized.endsWith("_")) normalized = normalized.substring(0, normalized.length - 1)
        return normalized
    }

    private fun toTemperatureCelsius(value: Double, unit: String): Double = when (unit) {
        "c" -> value
        "f" -> (value - 32.0) * 5.0 / 9.0
        "k" -> {
            if (value < 0) throw IllegalArgumentException("Kelvin cannot be negative")
            value - 273.15
        }
        else -> throw IllegalArgumentException("Unsupported temperature unit")
    }

    private fun fromTemperature(celsius: Double, unit: String): Double = when (unit) {
        "c" -> celsius
        "f" -> celsius * 9.0 / 5.0 + 32.0
        "k" -> celsius + 273.15
        else -> throw IllegalArgumentException("Unsupported temperature unit")
    }

    private fun put(map: MutableMap<String, Factor>, kind: Kind, toBase: Double, vararg aliases: String) {
        val factor = Factor(kind, toBase, aliases[0])
        for (alias in aliases) map[normalize(alias)] = factor
    }

    private class Factor(val kind: Kind, val toBase: Double, val canonical: String)
}
