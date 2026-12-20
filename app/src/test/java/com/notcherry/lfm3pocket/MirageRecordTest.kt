package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MirageRecordTest {
    private fun success(raw: String): MirageRecord {
        val result = MirageRecord.parse(raw)
        assertTrue("expected success, got $result", result is MirageRecordParseResult.Success)
        return (result as MirageRecordParseResult.Success).record
    }

    @Test
    fun parsesNoteRecordWithPolishDiacriticsAndDropsReasoning() {
        val record = success(
            """
            {
              "scene": {"background": "kartka na stole", "style": "zdjęcie"},
              "objects": [
                {"id": 7, "name": "kartka", "bbox": [100, 120, 900, 880], "score": 0.92,
                 "position": "center", "description": {"color": "biała"},
                 "attributes": {"material": "papier"}},
                {"id": 7, "name": "długopis", "bbox": [10, 10, 200, 60], "score": 0.5}
              ],
              "text": [
                {"string": "Zażółć gęślą jaźń", "bbox": [120, 200, 880, 260], "score": 0.98},
                {"string": "Kupić mleko i chleb", "bbox": [120, 300, 700, 350], "score": 0.9}
              ],
              "relations": [
                {"subject": "długopis", "predicate": "leży na", "object": "kartka", "score": 0.7}
              ],
              "reasoning": "SECRET_REASONING that contradicts the text section",
              "unknown_future_field": {"anything": true}
            }
            """.trimIndent(),
        )
        assertEquals("kartka na stole", record.scene?.background)
        // Upstream duplicate ids are replaced with own sequential ids.
        assertEquals(listOf(1, 2), record.objects.map { it.id })
        assertEquals("kartka", record.objects[0].name)
        assertEquals(0.92, record.objects[0].score!!, 0.0001)
        assertEquals("papier", record.objects[0].attributes["material"])
        assertEquals(listOf(1, 2), record.text.map { it.id })
        assertEquals("Zażółć gęślą jaźń", record.text[0].text)
        assertEquals("leży na", record.relations[0].predicate)
        assertNull(record.form)
        assertFalse(record.toString().contains("SECRET_REASONING"))
    }

    @Test
    fun parsesPosterWithAbstainedForm() {
        val record = success(
            """
            {
              "scene": {"background": "plakat", "style": "grafika"},
              "text": [{"string": "Koncert 12 maja", "bbox": [0, 0, 1000, 200], "score": 0.95}],
              "form": {
                "event_date": {"value": null, "probability": 0.31,
                               "probabilities": {"12 maja": 0.31, "13 maja": 0.2}},
                "count": {"value": 3, "probability": 0.997},
                "indoor": {"abstained": true, "value": "yes", "probability": 0.4}
              }
            }
            """.trimIndent(),
        )
        assertEquals(emptyList<MirageObject>(), record.objects)
        val date = record.form?.field("event_date")
        assertTrue(date!!.abstained)
        assertEquals(0.31, date.probabilities["12 maja"]!!, 0.0001)
        assertEquals(
            MirageFormValue.Number(3.0),
            record.form?.field("count")?.value,
        )
        assertTrue(record.form!!.field("indoor")!!.abstained)
    }

    @Test
    fun missingSectionsAndClampedBoxes() {
        val record = success(
            """{"objects": [{"name": "budynek", "bbox": [1200, -50, 300, 2000], "score": 1.7}]}""",
        )
        assertNull(record.scene)
        assertEquals(emptyList<MirageTextLine>(), record.text)
        assertEquals(emptyList<MirageRelation>(), record.relations)
        assertEquals(MirageBox(left = 300, top = 0, right = 1000, bottom = 1000), record.objects[0].bbox)
        assertEquals(1.0, record.objects[0].score!!, 0.0001)
    }

    @Test
    fun malformedJsonIsTypedError() {
        for (raw in listOf(null, "", "not json", "{\"objects\": [", "[1,2,3]")) {
            val result = MirageRecord.parse(raw)
            assertTrue("raw=$raw", result is MirageRecordParseResult.Error)
        }
        val invalidRoot = MirageRecord.parse("[1,2,3]") as MirageRecordParseResult.Error
        assertEquals(MirageRecordErrorKind.INVALID_ROOT, invalidRoot.kind)
        val malformed = MirageRecord.parse("{oops") as MirageRecordParseResult.Error
        assertEquals(MirageRecordErrorKind.MALFORMED_JSON, malformed.kind)
    }

    @Test
    fun tolerantToWrongSectionTypes() {
        val record = success(
            """{"scene": "ulica", "objects": "none", "text": [42, {"text": "STOP"}],
                "relations": [{"subject": {"name": "znak"}, "predicate": "nad",
                               "object": {"id": 5}}]}""",
        )
        assertEquals("ulica", record.scene?.background)
        assertEquals(emptyList<MirageObject>(), record.objects)
        assertEquals(listOf("STOP"), record.text.map { it.text })
        assertEquals("znak", record.relations[0].subject)
        assertEquals("5", record.relations[0].objectName)
    }
}
