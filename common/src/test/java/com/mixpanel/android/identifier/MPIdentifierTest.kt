package com.mixpanel.android.identifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MPIdentifierTest {

    @Test
    fun sanitizedDropsNullAndEmpty() {
        assertNull(MPIdentifier.sanitized(null))
        assertNull(MPIdentifier.sanitized(""))
        assertNull(MPIdentifier.sanitized("\n\t"))
    }

    @Test
    fun sanitizedRemovesControlCharacters() {
        assertEquals("card_number", MPIdentifier.sanitized("card\u0000_num\nber"))
    }

    @Test
    fun sanitizedCapsLength() {
        val long = "a".repeat(MPIdentifier.MAX_LENGTH + 50)
        assertEquals(MPIdentifier.MAX_LENGTH, MPIdentifier.sanitized(long)?.length)
        val exact = "b".repeat(MPIdentifier.MAX_LENGTH)
        assertEquals(exact, MPIdentifier.sanitized(exact))
    }

    /** The same vectors are used by the iOS and dashboard matchers. */
    @Test
    fun matchesSharedPatternVectors() {
        val vectors = listOf(
            Triple("card_*", "card_number", true),
            Triple("card_*", "card_", true),
            Triple("card_*", "card", false),
            Triple("*_btn", "submit_btn", true),
            Triple("*_btn", "submit_button", false),
            Triple("a*c", "abc", true),
            Triple("a*c", "ac", true),
            Triple("a*c", "abd", false),
            Triple("a*b*c", "axxbyyc", true),
            Triple("a*b*c", "axxcyyb", false),
            Triple("exact", "exact", true),
            Triple("exact", "Exact", false),
            Triple("exact", "exactly", false),
            Triple("*", "anything", true),
            Triple("**", "anything", true),
            Triple("a.b", "aXb", false),
            Triple("a.b", "a.b", true),
            Triple("a?b", "axb", false),
            Triple("", "anything", false)
        )
        for ((pattern, identifier, expected) in vectors) {
            assertEquals("pattern $pattern against $identifier", expected, MPIdentifier.matches(pattern, identifier))
        }
    }

    @Test
    fun emptyPatternNeverMatchesEvenAnEmptyIdentifier() {
        assertFalse(MPIdentifier.matches("", ""))
        assertTrue(MPIdentifier.matches("*", ""))
    }
}
