package com.mixpanel.sessionreplaydemo

import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.mixpanel.android.identifier.mpIdentifier

/**
 * Names views of an inflated layout so session replay remote masking rules can target them.
 *
 * Identifiers are stable, lowercase snake_case and prefixed by control type (`label_*`,
 * `button_*`, `text_field_*`, `image_*`, ...). They leave the device in clear text, so they must
 * never contain personal data.
 */
internal fun View.applyMpIdentifiers(vararg identifiers: Pair<Int, String>) {
    for ((id, identifier) in identifiers) {
        findViewById<View>(id)?.mpIdentifier = identifier
    }
}

/** Names the title, message and positive button of a shown dialog. Call after `show()`. */
internal fun AlertDialog.applyMpIdentifiers(title: String, message: String, positiveButton: String) {
    findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.mpIdentifier = title
    findViewById<View>(android.R.id.message)?.mpIdentifier = message
    getButton(AlertDialog.BUTTON_POSITIVE)?.mpIdentifier = positiveButton
}
