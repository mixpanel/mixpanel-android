package com.mixpanel.android.sessionreplay

import com.mixpanel.android.sessionreplay.models.RecordingEventTrigger
import com.mixpanel.android.sessionreplay.utils.RecordingEventTriggerEvaluator
import com.mixpanel.android.sessionreplay.utils.TriggerRuleLimits
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RecordingEventTriggerEvaluatorTest {

    private fun parseFilters(filters: String): JsonElement = Json.parseToJsonElement(filters)

    private fun nestedOperators(levels: Int): JsonElement {
        var rule: JsonElement = JsonPrimitive(true)
        repeat(levels) { rule = JsonObject(mapOf("and" to JsonArray(listOf(rule)))) }
        return rule
    }

    private fun nestedArrays(levels: Int): JsonElement {
        var rule: JsonElement = JsonArray(emptyList())
        repeat(levels) { rule = JsonArray(listOf(rule)) }
        return JsonObject(mapOf("===" to JsonArray(listOf(rule, JsonPrimitive(1)))))
    }

    private fun nestedArraysOnly(levels: Int): JsonElement {
        var rule: JsonElement = JsonArray(emptyList())
        repeat(levels - 1) { rule = JsonArray(listOf(rule)) }
        return rule
    }

    private fun evaluatorFor(filters: JsonElement) = RecordingEventTriggerEvaluator(
        mapOf("purchase" to RecordingEventTrigger(percentage = 100.0, propertyFilters = filters))
    )

    @Test
    fun deeplyNestedFiltersFailClosed() {
        val evaluator = evaluatorFor(nestedOperators(100_000))

        assertNull(evaluator.shouldStartRecording("purchase", JSONObject()))
    }

    @Test
    fun deeplyNestedBareArraysFailClosed() {
        val evaluator = evaluatorFor(nestedArrays(100_000))

        assertNull(evaluator.shouldStartRecording("purchase", JSONObject()))
    }

    @Test
    fun typicalFiltersStillMatch() {
        val evaluator = evaluatorFor(parseFilters("""{"and":[{"===":[{"var":"plan"},"pro"]},{">":[{"var":"count"},3]}]}"""))

        assertEquals(100.0, evaluator.shouldStartRecording("purchase", JSONObject("""{"plan":"pro","count":5}""")))
        assertNull(evaluator.shouldStartRecording("purchase", JSONObject("""{"plan":"free","count":5}""")))
    }

    @Test
    fun limitsAcceptRuleAtMaximumNesting() {
        assertTrue(TriggerRuleLimits.isWithinLimits(nestedArraysOnly(TriggerRuleLimits.MAX_NESTING_DEPTH)))
        assertFalse(TriggerRuleLimits.isWithinLimits(nestedArraysOnly(TriggerRuleLimits.MAX_NESTING_DEPTH + 1)))
    }

    @Test
    fun limitsAcceptLargeListOfPrimitives() {
        val values = (0 until 60_000).joinToString(",") { "\"p$it\"" }

        assertTrue(TriggerRuleLimits.isWithinLimits(parseFilters("""{"in":[{"var":"plan"},[$values]]}""")))
    }

    @Test
    fun limitsRejectRuleWithTooManyContainers() {
        val containers = List(TriggerRuleLimits.MAX_NODE_COUNT) { "[]" }.joinToString(",")

        assertFalse(TriggerRuleLimits.isWithinLimits(parseFilters("[$containers]")))
    }
}
