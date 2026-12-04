package com.mixpanel.android.identifier

import android.annotation.SuppressLint
import android.content.res.Resources
import android.view.View
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Rules for the identifiers the Mixpanel SDKs use to name a view across sessions and releases.
 *
 * An app names a view with [mpIdentifier] on a [View] or `Modifier.mpIdentifier` in Compose.
 * Identifiers are developer-authored and leave the device in clear text (for example in session
 * replay wireframes), so they are cleaned and capped here.
 */
object MPIdentifier {
    /** The most characters an identifier keeps. */
    const val MAX_LENGTH = 128

    private const val MAX_CACHED_RESOURCE_NAMES = 4096
    private const val NO_NAME = ""

    private val resourceEntryNames = ConcurrentHashMap<Int, String>()

    @Volatile
    private var reactTestIdTagId: Int = -1

    /**
     * Removes control characters and keeps at most [MAX_LENGTH] characters.
     *
     * @return the cleaned identifier, or null when nothing is left
     */
    @JvmStatic
    fun sanitized(raw: String?): String? {
        if (raw.isNullOrEmpty()) return null
        val cleaned = StringBuilder(minOf(raw.length, MAX_LENGTH))
        for (character in raw) {
            if (cleaned.length >= MAX_LENGTH) break
            if (Character.getType(character) != Character.CONTROL.toInt()) cleaned.append(character)
        }
        return if (cleaned.isEmpty()) null else cleaned.toString()
    }

    /**
     * Matches [identifier] against [pattern], where `*` stands for any run of characters,
     * including none. Matching is case-sensitive and every other character is literal. The iOS
     * and dashboard implementations share the same test vectors.
     *
     * @param pattern the pattern, for example `card_*`. An empty pattern matches nothing.
     */
    @JvmStatic
    fun matches(pattern: String, identifier: String): Boolean {
        if (pattern.isEmpty()) return false

        var patternIndex = 0
        var identifierIndex = 0
        var lastWildcardIndex = -1
        var wildcardResumeIndex = 0

        while (identifierIndex < identifier.length) {
            if (patternIndex < pattern.length && pattern[patternIndex] == '*') {
                lastWildcardIndex = patternIndex
                wildcardResumeIndex = identifierIndex
                patternIndex++
            } else if (patternIndex < pattern.length && pattern[patternIndex] == identifier[identifierIndex]) {
                patternIndex++
                identifierIndex++
            } else if (lastWildcardIndex != -1) {
                patternIndex = lastWildcardIndex + 1
                wildcardResumeIndex++
                identifierIndex = wildcardResumeIndex
            } else {
                return false
            }
        }

        while (patternIndex < pattern.length && pattern[patternIndex] == '*') patternIndex++
        return patternIndex == pattern.length
    }

    /**
     * The identifier an SDK should report for [view]: [mpIdentifier], then React Native's
     * `testID`, then the view's resource entry name (the `android:id` name from the layout).
     * `contentDescription` is never used, because it is localized and can carry personal data.
     *
     * @return the cleaned identifier, or null when the view has none
     */
    @JvmStatic
    fun resolve(view: View): String? =
        view.mpIdentifier ?: reactTestId(view) ?: resourceEntryName(view)

    /**
     * Like [resolve], but only identifiers a developer set on purpose: [mpIdentifier] or React
     * Native's `testID`. The resource entry name is left out because nearly every layout
     * container has an `android:id`, so it does not mark a region the app chose to name.
     *
     * @return the cleaned identifier, or null when the view has none
     */
    @JvmStatic
    fun resolveExplicit(view: View): String? =
        view.mpIdentifier ?: reactTestId(view)

    private fun resourceEntryName(view: View): String? {
        val id = view.id
        if (id == View.NO_ID) return null

        resourceEntryNames[id]?.let { return if (it === NO_NAME) null else it }

        val name = try {
            sanitized(view.resources?.getResourceEntryName(id))
        } catch (_: Resources.NotFoundException) {
            null
        }
        if (resourceEntryNames.size >= MAX_CACHED_RESOURCE_NAMES) resourceEntryNames.clear()
        resourceEntryNames[id] = name ?: NO_NAME
        return name
    }

    /**
     * React Native keeps `testID` in a view tag. The tag's id is looked up by name because this
     * module does not depend on React Native, and the lookup, which walks the resource table by
     * string, is cached for the common case of an app that is not React Native.
     */
    @SuppressLint("DiscouragedApi")
    private fun reactTestId(view: View): String? {
        var tagId = reactTestIdTagId
        if (tagId == -1) {
            tagId = runCatching {
                val packageName = view.context?.packageName ?: return@runCatching 0
                view.resources?.getIdentifier("react_test_id", "id", packageName) ?: 0
            }.getOrDefault(0)
            reactTestIdTagId = tagId
        }
        if (tagId == 0) return null
        val tag = runCatching { view.getTag(tagId) }.getOrNull() as? CharSequence
        return sanitized(tag?.toString())
    }
}

private val declaredIdentifiers = Collections.synchronizedMap(WeakHashMap<View, String>())

/**
 * The identifier the Mixpanel SDKs use to refer to this view. The value is cleaned with
 * [MPIdentifier.sanitized]; setting null or a blank value clears it. Weakly held, so naming a
 * view never keeps it from being garbage collected.
 *
 * ```kotlin
 * cardNumberInput.mpIdentifier = "card_number"
 * ```
 */
var View.mpIdentifier: String?
    get() = declaredIdentifiers[this]
    set(value) {
        val cleaned = MPIdentifier.sanitized(value)
        if (cleaned == null) {
            declaredIdentifiers.remove(this)
        } else {
            declaredIdentifiers[this] = cleaned
        }
    }
