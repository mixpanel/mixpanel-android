package com.mixpanel.android.sessionreplay.wireframe

import android.graphics.Rect

/**
 * Internal classification of an Android wireframe element. Maps to the role name written
 * into the rrweb Custom event via [wireName]; supported values may differ by platform.
 *
 * A **closed** set, deliberately. The role is the one field the masking pipeline never touches
 * — Layers 1–4 mask, strip and redact `text`, and nothing filters `role` — so a role sourced
 * from developer-supplied text would be a channel that bypasses masking entirely. Every value
 * here is produced by mapping a platform enum, never by forwarding a string, so that channel
 * does not exist.
 *
 * [Text], [Input], [Image] and [Button] come from view type. The rest come from accessibility
 * roles, which are developer-declared intent rather than inference, and are therefore only as
 * complete as the app's own accessibility annotations. Coverage differs by platform on purpose:
 * iOS collapses most of React Native's `accessibilityRole` values to
 * `UIAccessibilityTraitNone`, so it can only distinguish button/link/header, while Android reads
 * its full role enum. Reporting what a platform can actually see beats reporting the
 * intersection.
 */
enum class WireframeType {
    Text,
    Input,
    Image,
    Button,
    Link,
    Header,
    Checkbox,
    Switch,
    Radio,
    Tab,

    /**
     * A region the app named with an explicit identifier (`mpIdentifier`, React Native's
     * `testID`, or a Compose `testTag`) that has no role of its own: a screen root, a card, a
     * row of several views. Always textless, so it carries only bounds and the identifier, which
     * is what lets a dashboard masking rule be offered for it. Never produced by classification,
     * only by an identifier on an otherwise unclassified view or node. Matches iOS's `group`.
     */
    Group
    ;

    fun wireName(): String = when (this) {
        Text -> "text"
        Input -> "input"
        Image -> "image"
        Button -> "button"
        Link -> "link"
        Header -> "header"
        Checkbox -> "checkbox"
        Switch -> "switch"
        Radio -> "radio"
        Tab -> "tab"
        Group -> "group"
    }
}

/**
 * In-memory representation of a single wireframe element captured during the view walk.
 * Converted to [WireframeElementJson] at emit time.
 *
 * [maskDecision] records why (if at all) the element's text was transformed by the
 * masking pipeline. Not serialized to the wire format.
 *
 * [id] is the view's `MPIdentifier`, which the dashboard shows when a masking rule is picked. It
 * is developer-authored and is sent as is, so it is never derived from content.
 *
 * [MaskDecision.DECLARED] marks text authored by the developer via
 * `mpWireframeText(...)` rather than scraped from the view. Declared text is
 * exempt from the Layer 2 geometric strip (including the view's own mask region) so it
 * survives even when the view is masked — masking hides the pixels while the declared text
 * still describes the view for the AI summary. Layer 4 sensitive rules still run over it as
 * a safety net, and may replace the decision with [MaskDecision.RULE_STRIP] /
 * [MaskDecision.RULE_REDACT].
 */
data class WireframeElement(
    val type: WireframeType,
    val text: String?,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    val maskDecision: MaskDecision = MaskDecision.NONE,
    val id: String? = null
) {
    companion object {
        fun fromRect(
            type: WireframeType,
            text: String?,
            rect: Rect,
            maskDecision: MaskDecision = MaskDecision.NONE,
            id: String? = null
        ): WireframeElement =
            WireframeElement(
                type = type,
                text = text,
                x = rect.left,
                y = rect.top,
                w = rect.width(),
                h = rect.height(),
                maskDecision = maskDecision,
                id = id
            )
    }
}
