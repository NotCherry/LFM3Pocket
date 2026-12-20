package com.notcherry.lfm3pocket

import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** Clamped 0..1000 normalised image box emitted by Mirage. */
data class MirageBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

data class MirageScene(
    val background: String,
    val style: String,
)

data class MirageObject(
    val id: Int,
    val name: String,
    val bbox: MirageBox? = null,
    val score: Double? = null,
    val position: String? = null,
    val description: Map<String, String> = emptyMap(),
    val attributes: Map<String, String> = emptyMap(),
)

data class MirageTextLine(
    val id: Int,
    val text: String,
    val bbox: MirageBox? = null,
    val score: Double? = null,
)

data class MirageRelation(
    val subject: String,
    val predicate: String,
    val objectName: String,
    val score: Double? = null,
)

sealed class MirageFormValue {
    data class Text(val value: String) : MirageFormValue()
    data class Number(val value: Double) : MirageFormValue()
    data class Box(val box: MirageBox) : MirageFormValue()
    data class ListValue(val values: List<String>) : MirageFormValue()
}

data class MirageFormField(
    val name: String,
    val value: MirageFormValue?,
    val probability: Double?,
    val probabilities: Map<String, Double>,
) {
    val abstained: Boolean
        get() = value == null
}

data class MirageForm(val fields: List<MirageFormField>) {
    fun field(name: String): MirageFormField? = fields.firstOrNull { it.name == name }
}

/**
 * Tolerant, pure-Kotlin Mirage record. IDs are assigned sequentially starting
 * at 1 (upstream ids duplicate in the wild). The upstream `reasoning` section
 * is never read: it can contradict the record and must not reach the chat
 * model (issue #583).
 */
data class MirageRecord(
    val scene: MirageScene?,
    val objects: List<MirageObject>,
    val text: List<MirageTextLine>,
    val relations: List<MirageRelation>,
    val form: MirageForm?,
) {
    companion object {
        @JvmStatic
        fun parse(raw: String?): MirageRecordParseResult = MirageRecordParser.parse(raw)
    }
}

enum class MirageRecordErrorKind {
    MALFORMED_JSON,
    INVALID_ROOT,
}

sealed class MirageRecordParseResult {
    data class Success(val record: MirageRecord) : MirageRecordParseResult()

    data class Error(
        val kind: MirageRecordErrorKind,
        val message: String,
    ) : MirageRecordParseResult()
}

@Suppress("TooManyFunctions", "SwallowedException", "TooGenericExceptionCaught", "ReturnCount")
internal object MirageRecordParser {
    private val JSON = Json {
        isLenient = false
        ignoreUnknownKeys = true
        allowTrailingComma = false
    }

    fun parse(raw: String?): MirageRecordParseResult {
        if (raw.isNullOrBlank()) {
            return MirageRecordParseResult.Error(
                MirageRecordErrorKind.MALFORMED_JSON,
                "Empty Mirage record",
            )
        }
        val root = try {
            JSON.parseToJsonElement(raw)
        } catch (failed: Exception) {
            return MirageRecordParseResult.Error(
                MirageRecordErrorKind.MALFORMED_JSON,
                failed.message ?: "Malformed Mirage JSON",
            )
        }
        val obj = root as? JsonObject
            ?: return MirageRecordParseResult.Error(
                MirageRecordErrorKind.INVALID_ROOT,
                "Mirage record must be a JSON object",
            )
        return try {
            MirageRecordParseResult.Success(
                MirageRecord(
                    scene = parseScene(obj["scene"]),
                    objects = parseObjects(obj["objects"]),
                    text = parseText(obj["text"]),
                    relations = parseRelations(obj["relations"]),
                    form = parseForm(obj["form"]),
                ),
            )
        } catch (failed: Exception) {
            MirageRecordParseResult.Error(
                MirageRecordErrorKind.MALFORMED_JSON,
                failed.message ?: "Could not parse Mirage record",
            )
        }
    }

    private fun parseScene(element: JsonElement?): MirageScene? {
        val primitive = element as? JsonPrimitive
        if (primitive != null && primitive.isString) {
            return MirageScene(background = primitive.content, style = "")
        }
        val obj = element as? JsonObject ?: return null
        return MirageScene(
            background = stringValue(obj["background"]),
            style = stringValue(obj["style"]),
        )
    }

    private fun parseObjects(element: JsonElement?): List<MirageObject> {
        val array = element as? JsonArray ?: return emptyList()
        val out = ArrayList<MirageObject>(array.size)
        for (item in array) {
            val obj = item as? JsonObject ?: continue
            out.add(
                MirageObject(
                    id = out.size + 1,
                    name = stringValue(obj["name"] ?: obj["label"]),
                    bbox = parseBox(obj["bbox"]),
                    score = scoreValue(obj["score"]),
                    position = stringValueOrNull(obj["position"]),
                    description = parseDescription(obj["description"]),
                    attributes = parseDescription(obj["attributes"]),
                ),
            )
        }
        return out
    }

    private fun parseText(element: JsonElement?): List<MirageTextLine> {
        val array = element as? JsonArray ?: return emptyList()
        val out = ArrayList<MirageTextLine>(array.size)
        for (item in array) {
            val obj = item as? JsonObject ?: continue
            val text = stringValue(obj["string"] ?: obj["text"])
            out.add(
                MirageTextLine(
                    id = out.size + 1,
                    text = text,
                    bbox = parseBox(obj["bbox"]),
                    score = scoreValue(obj["score"]),
                ),
            )
        }
        return out
    }

    private fun parseRelations(element: JsonElement?): List<MirageRelation> {
        val array = element as? JsonArray ?: return emptyList()
        val out = ArrayList<MirageRelation>(array.size)
        for (item in array) {
            val obj = item as? JsonObject ?: continue
            out.add(
                MirageRelation(
                    subject = endpointValue(obj["subject"]),
                    predicate = stringValue(obj["predicate"]),
                    objectName = endpointValue(obj["object"]),
                    score = scoreValue(obj["score"] ?: obj["confidence"]),
                ),
            )
        }
        return out
    }

    private fun parseForm(element: JsonElement?): MirageForm? {
        val obj = element as? JsonObject ?: return null
        val fields = ArrayList<MirageFormField>(obj.size)
        for ((name, rawField) in obj) {
            fields.add(parseFormField(name, rawField))
        }
        return MirageForm(fields)
    }

    private fun parseFormField(name: String, rawField: JsonElement): MirageFormField {
        val field = rawField as? JsonObject
            ?: return MirageFormField(
                name = name,
                value = parseFormValue(rawField),
                probability = null,
                probabilities = emptyMap(),
            )
        val abstained = (field["abstained"] as? JsonPrimitive)?.content == "true"
        return MirageFormField(
            name = name,
            value = if (abstained) null else parseFormValue(field["value"]),
            probability = scoreValue(field["probability"]),
            probabilities = parseProbabilities(field["probabilities"]),
        )
    }

    private fun parseFormValue(element: JsonElement?): MirageFormValue? {
        if (element == null || element is JsonNull) return null
        return when (element) {
            is JsonPrimitive -> {
                if (element.isString) {
                    MirageFormValue.Text(element.content)
                } else {
                    element.doubleOrNull?.let { MirageFormValue.Number(it) }
                }
            }
            is JsonArray -> parseBox(element)?.let { MirageFormValue.Box(it) }
                ?: MirageFormValue.ListValue(element.mapNotNull { primitiveContent(it) })
            is JsonObject -> MirageFormValue.Text(element.toString())
        }
    }

    private fun parseProbabilities(element: JsonElement?): Map<String, Double> {
        val obj = element as? JsonObject ?: return emptyMap()
        val out = LinkedHashMap<String, Double>()
        for ((key, value) in obj) {
            scoreValue(value)?.let { out[key] = it }
        }
        return out
    }

    private fun parseDescription(element: JsonElement?): Map<String, String> {
        if (element == null || element is JsonNull) return emptyMap()
        val primitive = element as? JsonPrimitive
        if (primitive != null) {
            return mapOf("value" to primitive.content)
        }
        val array = element as? JsonArray
        if (array != null) {
            val out = LinkedHashMap<String, String>()
            for (item in array) {
                primitiveContent(item)?.let { out[it] = "" }
            }
            return out
        }
        val obj = element as? JsonObject ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((key, value) in obj) {
            primitiveContent(value)?.let { out[key] = it }
        }
        return out
    }

    private fun parseBox(element: JsonElement?): MirageBox? {
        val array = element as? JsonArray ?: return null
        if (array.size < 4) return null
        val coordinates = IntArray(4)
        for (index in 0 until 4) {
            val primitive = array[index] as? JsonPrimitive ?: return null
            val number = primitive.doubleOrNull ?: return null
            if (!number.isFinite()) return null
            coordinates[index] = number.roundToInt().coerceIn(0, 1000)
        }
        return MirageBox(
            left = minOf(coordinates[0], coordinates[2]),
            top = minOf(coordinates[1], coordinates[3]),
            right = maxOf(coordinates[0], coordinates[2]),
            bottom = maxOf(coordinates[1], coordinates[3]),
        )
    }

    private fun stringValue(element: JsonElement?): String = stringValueOrNull(element) ?: ""

    private fun stringValueOrNull(element: JsonElement?): String? {
        val primitive = element as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        return primitive.content
    }

    private fun primitiveContent(element: JsonElement): String? =
        stringValueOrNull(element)

    private fun endpointValue(element: JsonElement?): String {
        val obj = element as? JsonObject ?: return stringValue(element)
        return stringValue(obj["name"] ?: obj["label"] ?: obj["id"])
    }

    private fun scoreValue(element: JsonElement?): Double? =
        doubleValue(element)?.coerceIn(0.0, 1.0)

    private fun doubleValue(element: JsonElement?): Double? {
        val primitive = element as? JsonPrimitive ?: return null
        if (primitive.isString) return null
        val value = primitive.doubleOrNull ?: return null
        return if (value.isFinite()) value else null
    }
}
