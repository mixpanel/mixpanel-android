package com.mixpanel.android.sessionreplay.sensitive_views

import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.mixpanel.android.identifier.mpIdentifier
import com.mixpanel.android.sessionreplay.wireframe.WireframeElement
import com.mixpanel.android.sessionreplay.wireframe.WireframeType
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

    private fun wireframeOf(view: View): List<WireframeElement> {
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

    // Group elements

    private fun visibleContainer(identifier: String?, vararg children: View): FrameLayout {
        val container = spyk(FrameLayout(context))
        container.mpIdentifier = identifier
        children.forEach { container.addView(it) }
        every { container.isShown } returns true
        every { container.getGlobalVisibleRect(any()) } answers {
            firstArg<Rect>().set(0, 0, 300, 200)
            true
        }
        return container
    }

    @Test
    fun `identified container without a role becomes a textless group`() {
        val elements = wireframeOf(visibleContainer("account_email", visibleTextView(null, text = "Email")))

        val group = elements.single { it.id == "account_email" }
        assertEquals(WireframeType.Group, group.type)
        assertNull(group.text)
        assertEquals(300, group.w)
        // The text inside keeps its own element; the group only adds the name.
        assertEquals("Email", elements.single { it.type == WireframeType.Text }.text)
    }

    @Test
    fun `identified view with a role carries the id and adds no group`() {
        val elements = wireframeOf(visibleTextView("welcome_title", text = "Welcome"))
        assertFalse(elements.any { it.type == WireframeType.Group })
    }

    @Test
    fun `container named only by its resource id is not a group`() {
        val container = visibleContainer(null, visibleTextView(null, text = "Email"))
        container.id = android.R.id.content
        assertFalse(wireframeOf(container).any { it.type == WireframeType.Group })
    }

    @Test
    fun `masked group keeps its identifier and masks the text inside`() {
        SensitiveViewManager.setRemoteMaskingPatterns(listOf("account_*"))
        val elements = wireframeOf(visibleContainer("account_email", visibleTextView(null, text = "Email")))
        assertEquals(WireframeType.Group, elements.single { it.id == "account_email" }.type)
        assertNull(elements.single { it.type == WireframeType.Text }.text)
    }
}
