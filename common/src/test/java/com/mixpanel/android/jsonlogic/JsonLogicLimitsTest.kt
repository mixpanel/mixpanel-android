package com.mixpanel.android.jsonlogic

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonLogicLimitsTest {

    private val emptyData = JSONObject()

    private fun nestedOperators(operator: String, levels: Int): String =
        "{\"$operator\":[".repeat(levels) + "true" + "]}".repeat(levels)

    private fun nestedArrays(levels: Int): String =
        "{\"===\":[" + "[".repeat(levels) + "]".repeat(levels) + ",1]}"

    @Test
    fun `parse - rejects very deep and nesting without stack overflow`() {
        val error = runCatching { JsonLogicParser.parse(nestedOperators("and", 200_000)) }.exceptionOrNull()
        assertTrue(error is InvalidExpressionException)
    }

    @Test
    fun `parse - rejects very deep or nesting without stack overflow`() {
        val error = runCatching { JsonLogicParser.parse(nestedOperators("or", 200_000)) }.exceptionOrNull()
        assertTrue(error is InvalidExpressionException)
    }

    @Test
    fun `parse - rejects very deep bare array nesting without stack overflow`() {
        val error = runCatching { JsonLogicParser.parse(nestedArrays(200_000)) }.exceptionOrNull()
        assertTrue(error is InvalidExpressionException)
    }

    @Test
    fun `parse - rejects nesting one level past the limit`() {
        val levels = JsonLogicParser.MAX_NESTING_DEPTH / 2 + 1
        val error = runCatching { JsonLogicParser.parse(nestedOperators("and", levels)) }.exceptionOrNull()
        assertTrue(error is InvalidExpressionException)
    }

    @Test
    fun `parse - accepts nesting exactly at the limit and evaluates it`() {
        val levels = JsonLogicParser.MAX_NESTING_DEPTH / 2
        val rule = JsonLogicParser.parse(nestedOperators("and", levels))
        assertEquals(true, JsonLogicEvaluator.evaluate(rule, emptyData))
    }

    @Test
    fun `parse - brackets inside strings do not count toward depth`() {
        val brackets = "[".repeat(JsonLogicParser.MAX_NESTING_DEPTH * 4)
        val rule = JsonLogicParser.parse("""{"in":["$brackets","x$brackets"]}""")
        assertEquals(true, JsonLogicEvaluator.evaluate(rule, emptyData))
    }

    @Test
    fun `parse - escaped quotes do not end a string early`() {
        val rule = JsonLogicParser.parse("""{"in":["a\"[[[[","xa\"[[[["]}""")
        assertEquals(true, JsonLogicEvaluator.evaluate(rule, emptyData))
    }

    @Test
    fun `parse - single quoted string cannot hide nesting from the depth check`() {
        val hostile = "{'a':'\"', 'b':" + "[".repeat(1_000) + "]".repeat(1_000) + "}"
        val error = runCatching { JsonLogicParser.parse(hostile) }.exceptionOrNull()
        assertTrue(error is InvalidExpressionException)
        assertTrue(error!!.message!!.contains("nested deeper than"))
    }

    @Test
    fun `parse - comments cannot hide nesting from the depth check`() {
        val hostile = "{/* \" */\"and\":" + "[".repeat(1_000) + "]".repeat(1_000) + "}"
        val error = runCatching { JsonLogicParser.parse(hostile) }.exceptionOrNull()
        assertTrue(error is InvalidExpressionException)
        assertTrue(error!!.message!!.contains("comments are not allowed"))
    }

    @Test
    fun `parse - rejects input longer than the size limit`() {
        val padding = "a".repeat(JsonLogicParser.MAX_INPUT_LENGTH)
        val error = runCatching { JsonLogicParser.parse("""{"in":["a","$padding"]}""") }.exceptionOrNull()
        assertTrue(error is InvalidExpressionException)
    }

    @Test
    fun `parse - accepts a large flat rule below the size limit`() {
        val members = (1..5_000).joinToString(",") { "\"member-$it\"" }
        val rule = JsonLogicParser.parse("""{"in":["member-4999",[$members]]}""")
        assertEquals(true, JsonLogicEvaluator.evaluate(rule, emptyData))
    }

    @Test
    fun `evaluate - rejects a hand built rule deeper than the evaluation limit`() {
        var rule: JsonLogicRule = LiteralRule(true)
        repeat(100_000) { rule = AndRule(listOf(rule)) }
        val error = runCatching { JsonLogicEvaluator.evaluate(rule, emptyData) }.exceptionOrNull()
        assertTrue(error is InvalidExpressionException)
    }

    @Test
    fun `evaluate - accepts a rule at the evaluation depth limit`() {
        var rule: JsonLogicRule = LiteralRule(true)
        repeat(JsonLogicEvaluator.MAX_EVALUATION_DEPTH) { rule = AndRule(listOf(rule)) }
        assertEquals(true, JsonLogicEvaluator.evaluate(rule, emptyData))
    }

    @Test
    fun `evaluate - typical trigger rule is unchanged`() {
        val rule = JsonLogicParser.parse(
            """{"and":[{"===":[{"var":"plan"},"pro"]},{"or":[{">":[{"var":"count"},3]},{"in":["x",{"var":"tags"}]}]}]}"""
        )
        val data = JSONObject("""{"plan":"pro","count":1,"tags":["x","y"]}""")
        assertEquals(true, JsonLogicEvaluator.evaluate(rule, data))
    }
}
