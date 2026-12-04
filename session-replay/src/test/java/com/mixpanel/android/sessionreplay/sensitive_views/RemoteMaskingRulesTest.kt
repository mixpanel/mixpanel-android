package com.mixpanel.android.sessionreplay.sensitive_views

import android.graphics.Rect
import android.widget.TextView
import com.mixpanel.android.identifier.mpIdentifier
import com.mixpanel.android.sessionreplay.wireframe.WireframeElement
import io.mockk.every
import io.mockk.spyk
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21])
class RemoteMaskingRulesTest {

    private lateinit var context: android.content.Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        SensitiveViewManager.deinitialize()
        SensitiveViewManager.autoMaskedViews = emptySet()
    }

    @After
    fun tearDown() {
        SensitiveViewManager.deinitialize()
        unmockkAll()
    }

    private fun visibleTextView(identifier: String?, text: String = "Card 4111"): TextView {
        val view = spyk(TextView(context))
        view.text = text
        view.mpIdentifier = identifier
        every { view.isShown } returns true
        every { view.getGlobalVisibleRect(any()) } answers {
            firstArg<Rect>().set(0, 0, 100, 20)
            true
        }
        return view
    }

    private fun wireframeOf(view: TextView): List<WireframeElement> {
        val elements = mutableListOf<WireframeElement>()
        SensitiveViewManager.processSubviews(view, elements)
        return elements
    }

    @Test
    fun `no rules leaves an identified view unmasked`() {
        val result = SensitiveViewManager.processSubviews(visibleTextView("card_number"))
        assertFalse(result.needsMasking)
    }

    @Test
    fun `exact rule masks the matching view`() {
        SensitiveViewManager.setRemoteMaskingPatterns(listOf("card_number"))
        val result = SensitiveViewManager.processSubviews(visibleTextView("card_number"))
        assertTrue(result.needsMasking)
    }

    @Test
    fun `wildcard rule masks matching views only`() {
        SensitiveViewManager.setRemoteMaskingPatterns(listOf("card_*"))
        assertTrue(SensitiveViewManager.processSubviews(visibleTextView("card_expiry")).needsMasking)
        assertFalse(SensitiveViewManager.processSubviews(visibleTextView("title")).needsMasking)
    }

    @Test
    fun `a view without an identifier is never masked by a rule`() {
        SensitiveViewManager.setRemoteMaskingPatterns(listOf("*"))
        assertFalse(SensitiveViewManager.processSubviews(visibleTextView(null)).needsMasking)
    }

    @Test
    fun `rule overrides a developer unmask on the same view`() {
        SensitiveViewManager.setRemoteMaskingPatterns(listOf("card_number"))
        val view = visibleTextView("card_number")
        SensitiveViewManager.addSafeView(view)
        assertTrue(SensitiveViewManager.processSubviews(view).needsMasking)
    }

    @Test
    fun `deinitialize drops the rules`() {
        SensitiveViewManager.setRemoteMaskingPatterns(listOf("card_number"))
        SensitiveViewManager.deinitialize()
        // deinitialize restores the default auto-masked views, which would mask the text view anyway.
        SensitiveViewManager.autoMaskedViews = emptySet()
        assertFalse(SensitiveViewManager.processSubviews(visibleTextView("card_number")).needsMasking)
    }

    @Test
    fun `setting new patterns replaces earlier match results`() {
        SensitiveViewManager.setRemoteMaskingPatterns(listOf("card_number"))
        assertTrue(SensitiveViewManager.processSubviews(visibleTextView("card_number")).needsMasking)
        SensitiveViewManager.setRemoteMaskingPatterns(listOf("other"))
        assertFalse(SensitiveViewManager.processSubviews(visibleTextView("card_number")).needsMasking)
    }

    @Test
    fun `wireframe element carries the identifier`() {
        val elements = wireframeOf(visibleTextView("welcome_title", text = "Welcome"))
        assertEquals("welcome_title", elements.single().id)
    }

    @Test
    fun `wireframe element without an identifier has no id`() {
        assertNull(wireframeOf(visibleTextView(null)).single().id)
    }

    @Test
    fun `masked wireframe element keeps the identifier and drops the text`() {
        SensitiveViewManager.setRemoteMaskingPatterns(listOf("card_number"))
        val element = wireframeOf(visibleTextView("card_number")).single()
        assertEquals("card_number", element.id)
        assertNull(element.text)
    }
}
