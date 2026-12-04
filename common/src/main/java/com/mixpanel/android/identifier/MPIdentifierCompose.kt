package com.mixpanel.android.identifier

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics

/** The semantics property that carries a composable's [mpIdentifier]. */
val mpIdentifierPropKey = SemanticsPropertyKey<String>("MPIdentifier")
private var SemanticsPropertyReceiver.mpIdentifier by mpIdentifierPropKey

/**
 * Names this composable for the Mixpanel SDKs, for example so a session replay masking rule can
 * refer to it. The identifier is cleaned with [MPIdentifier.sanitized] and may leave the device
 * in clear text, so do not put personal data in it.
 *
 * ```kotlin
 * TextField(value, onValueChange, modifier = Modifier.mpIdentifier("card_number"))
 * ```
 */
fun Modifier.mpIdentifier(identifier: String): Modifier {
    val cleaned = MPIdentifier.sanitized(identifier) ?: return this
    return this.semantics { mpIdentifier = cleaned }
}
