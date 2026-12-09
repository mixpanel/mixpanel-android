package com.mixpanel.android.sessionreplay.tracking

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.mixpanel.android.sessionreplay.debug.DebugMaskOverlayView

/**
 * A capture target: the window to render, plus the first window, which defines the
 * full-screen coordinate space when [rootView] is a sub-window such as a dialog.
 */
internal data class CaptureTarget(
    val rootView: View,
    val fullScreenView: View
)

/**
 * Chooses which attached window may be captured.
 *
 * Sensitive-view masking only walks views that are shown, while drawing a root to a canvas
 * ignores its visibility. A root that is attached but not visible would therefore be rendered
 * with no masks applied, so such roots are never eligible for capture.
 */
internal object CaptureRootSelector {
    /**
     * Picks the topmost capturable window from [rootViews], ordered bottom to top as in
     * `Curtains.rootViews`. Returns null when no window is capturable.
     *
     * The full-screen reference is the first window whether or not it is capturable: it is
     * only measured, never drawn, and touches are offset by the same window
     * (`TouchEventRecorder.windowOffsetProvider`), so frames and touches share one space.
     */
    fun select(rootViews: List<View>): CaptureTarget? {
        val windows = rootViews.filter { it !is DebugMaskOverlayView }
        val rootView = windows.lastOrNull { isCapturable(it) } ?: return null
        return CaptureTarget(rootView, windows.first())
    }

    /**
     * True when [rootView] is shown and not fully transparent, its window is visible, and its
     * hosting activity (when one can be determined) has not been stopped or destroyed.
     */
    fun isCapturable(rootView: View): Boolean {
        if (!rootView.isShown || rootView.alpha <= 0f || rootView.windowVisibility != View.VISIBLE) return false
        val activity = rootView.context.findActivity() ?: return true
        if (activity.isDestroyed) return false
        val lifecycleOwner = activity as? LifecycleOwner ?: return true
        return lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }

    private fun Context?.findActivity(): Activity? {
        var current = this
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }
}
