package com.mixpanel.android.sessionreplay.tracking

import android.content.Context
import android.content.ContextWrapper
import android.view.View
import androidx.activity.ComponentActivity
import com.mixpanel.android.sessionreplay.debug.DebugMaskOverlayView
import com.mixpanel.android.sessionreplay.debug.DebugOverlayColors
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 28])
class CaptureRootSelectorTest {
    private lateinit var context: Context

    /** A root whose visibility is fixed, since a detached test view cannot be genuinely shown. */
    private class FakeRoot(
        context: Context,
        private val shown: Boolean = true,
        private val windowVisibilityValue: Int = VISIBLE
    ) : View(context) {
        override fun isShown(): Boolean = shown

        override fun getWindowVisibility(): Int = windowVisibilityValue
    }

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
    }

    @Test
    fun select_skipsHiddenLastRoot_andChoosesTopmostShownRoot() {
        val activityRoot = FakeRoot(context)
        val shownDialog = FakeRoot(context)
        val hiddenDialog = FakeRoot(context, shown = false)

        val target = CaptureRootSelector.select(listOf(activityRoot, shownDialog, hiddenDialog))

        assertNotNull(target)
        assertSame(shownDialog, target!!.rootView)
        assertSame(activityRoot, target.fullScreenView)
    }

    @Test
    fun select_skipsRootWithInvisibleWindow() {
        val activityRoot = FakeRoot(context)
        val invisibleWindowRoot = FakeRoot(context, windowVisibilityValue = View.INVISIBLE)
        val goneWindowRoot = FakeRoot(context, windowVisibilityValue = View.GONE)

        val target = CaptureRootSelector.select(listOf(activityRoot, invisibleWindowRoot, goneWindowRoot))

        assertSame(activityRoot, target!!.rootView)
    }

    @Test
    fun select_returnsNull_whenNoRootIsShown() {
        val hiddenRoots = listOf(
            FakeRoot(context, shown = false),
            FakeRoot(context, windowVisibilityValue = View.GONE)
        )

        assertNull(CaptureRootSelector.select(hiddenRoots))
    }

    @Test
    fun select_returnsNull_whenThereAreNoRoots() {
        assertNull(CaptureRootSelector.select(emptyList()))
    }

    @Test
    fun select_normalCase_choosesLastRootAndFirstRootAsFullScreen() {
        val activityRoot = FakeRoot(context)
        val dialog = FakeRoot(context)

        val target = CaptureRootSelector.select(listOf(activityRoot, dialog))

        assertSame(dialog, target!!.rootView)
        assertSame(activityRoot, target.fullScreenView)
    }

    @Test
    fun select_singleShownRoot_isBothRootAndFullScreenView() {
        val activityRoot = FakeRoot(context)

        val target = CaptureRootSelector.select(listOf(activityRoot))

        assertSame(activityRoot, target!!.rootView)
        assertSame(activityRoot, target.fullScreenView)
    }

    @Test
    fun select_fullScreenViewIsFirstRoot_whenFirstRootIsHidden() {
        val hiddenFirst = FakeRoot(context, shown = false)
        val shownMiddle = FakeRoot(context)
        val shownLast = FakeRoot(context)

        val target = CaptureRootSelector.select(listOf(hiddenFirst, shownMiddle, shownLast))

        assertSame(shownLast, target!!.rootView)
        assertSame(hiddenFirst, target.fullScreenView)
    }

    @Test
    fun select_ignoresDebugOverlayRoots() {
        val activityRoot = FakeRoot(context)
        val overlay = DebugMaskOverlayView(context, DebugOverlayColors(), activityRoot)

        val target = CaptureRootSelector.select(listOf(activityRoot, overlay))

        assertSame(activityRoot, target!!.rootView)
        assertNull(CaptureRootSelector.select(listOf(overlay)))
    }

    @Test
    fun isCapturable_requiresShownAndVisibleWindow() {
        assertTrue(CaptureRootSelector.isCapturable(FakeRoot(context)))
        assertFalse(CaptureRootSelector.isCapturable(FakeRoot(context, shown = false)))
        assertFalse(CaptureRootSelector.isCapturable(FakeRoot(context, windowVisibilityValue = View.INVISIBLE)))
    }

    @Test
    fun select_keepsFirstRootAsFullScreenView_whenItIsNotCapturable() {
        // Touches are offset by the first root (TouchEventRecorder.windowOffsetProvider), so the
        // dialog must still be placed in that root's space, even when the root itself isn't drawn.
        val transparentActivityRoot = FakeRoot(context).apply { alpha = 0f }
        val dialog = FakeRoot(context)

        val target = CaptureRootSelector.select(listOf(transparentActivityRoot, dialog))

        assertSame(dialog, target!!.rootView)
        assertSame(transparentActivityRoot, target.fullScreenView)
    }

    @Test
    fun select_skipsFullyTransparentRoot() {
        val activityRoot = FakeRoot(context)
        val transparentDialog = FakeRoot(context).apply { alpha = 0f }

        val target = CaptureRootSelector.select(listOf(activityRoot, transparentDialog))

        assertSame(activityRoot, target!!.rootView)
        assertFalse(CaptureRootSelector.isCapturable(transparentDialog))
        assertTrue(CaptureRootSelector.isCapturable(FakeRoot(context).apply { alpha = 0.01f }))
    }

    @Test
    fun isCapturable_followsHostActivityLifecycle() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        val root = FakeRoot(activity)

        assertFalse("created but not started", CaptureRootSelector.isCapturable(root))
        controller.start()
        assertTrue(CaptureRootSelector.isCapturable(root))
        controller.resume()
        assertTrue(CaptureRootSelector.isCapturable(root))
        controller.pause()
        assertTrue("paused activities stay visible", CaptureRootSelector.isCapturable(root))
        controller.stop()
        assertFalse("stopped", CaptureRootSelector.isCapturable(root))
        controller.destroy()
        assertFalse("destroyed", CaptureRootSelector.isCapturable(root))
    }

    @Test
    fun isCapturable_resolvesActivityThroughContextWrappers() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create().start().resume()
        val dialogLikeRoot = FakeRoot(ContextWrapper(ContextWrapper(controller.get())))

        assertTrue(CaptureRootSelector.isCapturable(dialogLikeRoot))
        controller.pause().stop()
        assertFalse(CaptureRootSelector.isCapturable(dialogLikeRoot))
    }

    @Test
    fun select_skipsShownRootOfStoppedActivity() {
        val foreground = Robolectric.buildActivity(ComponentActivity::class.java).create().start().resume()
        val stopped = Robolectric.buildActivity(ComponentActivity::class.java).create().start().resume()
        val foregroundRoot = FakeRoot(foreground.get())
        val stoppedRoot = FakeRoot(stopped.get())
        stopped.pause().stop()

        val target = CaptureRootSelector.select(listOf(foregroundRoot, stoppedRoot))

        assertSame(foregroundRoot, target!!.rootView)
    }
}
