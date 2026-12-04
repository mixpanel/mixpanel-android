package com.mixpanel.android.sessionreplay.network

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MaskingRulesDecodingTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun decode(configJson: String): SdkConfig = json.decodeFromString(configJson)

    @Test
    fun `decodes masking rules`() {
        val config = decode(
            """{"record_sessions_percent": 50, "masking_rules": [
                {"id": "r1", "pattern": "card_*", "enabled": true},
                {"id": "r2", "pattern": "ssn", "enabled": false}]}"""
        )
        assertEquals(50.0, config.recordSessionsPercent)
        assertEquals(
            listOf(MaskingRule("r1", "card_*", true), MaskingRule("r2", "ssn", false)),
            config.maskingRules
        )
    }

    @Test
    fun `missing masking rules decode as null`() {
        assertNull(decode("""{"record_sessions_percent": 10}""").maskingRules)
    }

    @Test
    fun `a malformed rule is skipped without losing the others or the rest of the config`() {
        val config = decode(
            """{"record_sessions_percent": 25, "masking_rules": [
                {"id": "r1", "pattern": "card_*", "enabled": true},
                {"id": "r2", "enabled": true},
                "not a rule",
                {"id": "r3", "pattern": "ssn", "enabled": true}]}"""
        )
        assertEquals(25.0, config.recordSessionsPercent)
        assertEquals(listOf("r1", "r3"), config.maskingRules?.map { it.id })
    }

    @Test
    fun `masking rules of the wrong type do not break the config`() {
        val config = decode("""{"record_sessions_percent": 40, "masking_rules": "oops"}""")
        assertEquals(40.0, config.recordSessionsPercent)
        assertEquals(emptyList<MaskingRule>(), config.maskingRules)
    }

    @Test
    fun `rules survive the cache round trip`() {
        val original = SdkConfig(
            recordSessionsPercent = 30.0,
            maskingRules = listOf(MaskingRule("r1", "card_*", true))
        )
        val restored = json.decodeFromString<SdkConfig>(json.encodeToString(original))
        assertEquals(original, restored)
    }
}
