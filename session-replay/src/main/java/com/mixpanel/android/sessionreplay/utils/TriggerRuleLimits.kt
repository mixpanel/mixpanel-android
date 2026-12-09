package com.mixpanel.android.sessionreplay.utils

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Bounds on server-supplied trigger rules, checked without recursion so a hostile rule cannot
 * overflow the stack before the rule parser has a chance to reject it.
 */
internal object TriggerRuleLimits {
    /** Matches the nesting limit of the JsonLogic parser in mixpanel-android-common. */
    const val MAX_NESTING_DEPTH = 64
    const val MAX_NODE_COUNT = 50_000

    /** Levels the settings envelope adds around a trigger rule. */
    const val SETTINGS_ENVELOPE_DEPTH = 16

    /**
     * Checks the nesting depth of raw settings JSON before it is decoded, because decoding builds
     * a [JsonElement] tree recursively.
     */
    fun isNestingWithinLimits(json: String): Boolean {
        val maxDepth = MAX_NESTING_DEPTH + SETTINGS_ENVELOPE_DEPTH
        var depth = 0
        var isInString = false
        var isEscaped = false
        for (character in json) {
            when {
                isEscaped -> isEscaped = false
                isInString -> when (character) {
                    '\\' -> isEscaped = true
                    '"' -> isInString = false
                }
                character == '"' -> isInString = true
                character == '{' || character == '[' -> if (++depth > maxDepth) return false
                character == '}' || character == ']' -> depth--
            }
        }
        return true
    }

    fun isWithinLimits(rule: JsonElement): Boolean {
        val pendingElements = ArrayDeque<Pair<JsonElement, Int>>()
        pendingElements.addLast(rule to 1)
        var nodeCount = 0
        while (pendingElements.isNotEmpty()) {
            val (element, depth) = pendingElements.removeLast()
            val children = when (element) {
                is JsonObject -> element.values
                is JsonArray -> element
                else -> continue
            }
            // Primitives are bounded by the settings response size cap and evaluate in linear
            // time, so only containers count toward the node limit.
            if (++nodeCount > MAX_NODE_COUNT) return false
            if (depth > MAX_NESTING_DEPTH) return false
            children.forEach {
                if (it is JsonObject || it is JsonArray) pendingElements.addLast(it to depth + 1)
            }
        }
        return true
    }
}
