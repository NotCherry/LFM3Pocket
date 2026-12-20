package com.notcherry.lfm3pocket

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Typed options builder for Cactus Mirage `cactus_describe` calls.
 *
 * The ledger defaults request scene/objects/text/relations and object fields
 * without masks: `mask_format` is omitted, never `"none"` (the native parser
 * rejects `"none"`).
 */
data class MirageDescribeOptions(
    val sections: List<String> = DEFAULT_SECTIONS,
    val fields: List<String> = DEFAULT_FIELDS,
    val conf: Double? = null,
    val textConf: Double? = null,
    val maxObjects: Int? = null,
    val maxTextLines: Int? = null,
    val maskFormat: String? = null,
) {
    init {
        require("reasoning" !in sections) {
            "reasoning section is never requested: it must not reach the chat model"
        }
        require(sections.all { it in ALLOWED_SECTIONS }) {
            "sections has an unknown name; allowed: $ALLOWED_SECTIONS"
        }
        require(sections.distinct().size == sections.size) { "sections must not repeat" }
        require(fields.distinct().size == fields.size) { "fields must not repeat" }
        require(fields.all { it in ALLOWED_FIELDS }) {
            "fields has an unknown name; allowed: $ALLOWED_FIELDS"
        }
        require(conf == null || (conf.isFinite() && conf in 0.0..1.0)) {
            "conf must be between 0 and 1"
        }
        require(textConf == null || (textConf.isFinite() && textConf in 0.0..1.0)) {
            "text_conf must be between 0 and 1"
        }
        require(maxObjects == null || maxObjects in 1..MAX_OBJECTS) {
            "max_objects must be between 1 and $MAX_OBJECTS"
        }
        require(maxTextLines == null || maxTextLines in 1..MAX_TEXT_LINES) {
            "max_text_lines must be between 1 and $MAX_TEXT_LINES"
        }
        require(maskFormat == null || maskFormat in ALLOWED_MASK_FORMATS) {
            "mask_format must be largest, merged, polygons or bitmap"
        }
    }

    fun toJson(): JsonObject = buildJsonObject {
        put(
            "sections",
            JsonArray(sections.map { JsonPrimitive(it) }),
        )
        put(
            "fields",
            JsonArray(fields.map { JsonPrimitive(it) }),
        )
        conf?.let { put("conf", JsonPrimitive(it)) }
        textConf?.let { put("text_conf", JsonPrimitive(it)) }
        maxObjects?.let { put("max_objects", JsonPrimitive(it)) }
        maxTextLines?.let { put("max_text_lines", JsonPrimitive(it)) }
        maskFormat?.let { put("mask_format", JsonPrimitive(it)) }
    }

    fun toJsonString(): String = toJson().toString()

    class Builder {
        private var sections: List<String> = DEFAULT_SECTIONS
        private var fields: List<String> = DEFAULT_FIELDS
        private var conf: Double? = null
        private var textConf: Double? = null
        private var maxObjects: Int? = null
        private var maxTextLines: Int? = null
        private var maskFormat: String? = null

        fun sections(values: List<String>): Builder = apply { sections = values }

        fun fields(values: List<String>): Builder = apply { fields = values }

        fun conf(value: Double): Builder = apply { conf = value }

        fun textConf(value: Double): Builder = apply { textConf = value }

        fun maxObjects(value: Int): Builder = apply { maxObjects = value }

        fun maxTextLines(value: Int): Builder = apply { maxTextLines = value }

        fun maskFormat(value: String): Builder = apply { maskFormat = value }

        fun build(): MirageDescribeOptions = MirageDescribeOptions(
            sections = sections,
            fields = fields,
            conf = conf,
            textConf = textConf,
            maxObjects = maxObjects,
            maxTextLines = maxTextLines,
            maskFormat = maskFormat,
        )
    }

    companion object {
        val DEFAULT_SECTIONS: List<String> = listOf("scene", "objects", "text", "relations")
        val DEFAULT_FIELDS: List<String> = listOf("bbox", "score", "position", "description")
        val ALLOWED_SECTIONS: Set<String> =
            setOf("scene", "objects", "text", "regions", "relations", "events")
        val ALLOWED_FIELDS: Set<String> =
            setOf("bbox", "score", "point", "position", "mask", "description")
        val ALLOWED_MASK_FORMATS: Set<String> =
            setOf("largest", "merged", "polygons", "bitmap")

        /** Upstream record caps (issue #583): at most 64 objects, 32 text regions. */
        const val MAX_OBJECTS: Int = 64
        const val MAX_TEXT_LINES: Int = 32

        @JvmStatic
        fun builder(): Builder = Builder()
    }
}

fun buildMirageDescribeOptions(
    block: MirageDescribeOptions.Builder.() -> Unit,
): MirageDescribeOptions = MirageDescribeOptions.builder().apply(block).build()
