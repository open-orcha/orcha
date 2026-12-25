package io.openorcha.mobile.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.StoredContainer
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The widgets as the launcher inflates them, and the link of a tap (rows 7, 8 and 10). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34])
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text sizes
class WidgetsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val store = ContainerStore(app)
    private val widgets = Widgets(app, store)
    private val shop = StoredContainer("s", "Shop", "http://s", humanAgentId = "me", lastOpenedAt = 2)

    private fun shownTexts(v: View): List<String> = when {
        v.visibility != View.VISIBLE -> emptyList()
        v is TextView -> listOf(v.text.toString())
        v is ViewGroup -> (0 until v.childCount).flatMap { shownTexts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun draw(kind: Widgets.Kind, w: Int = kind.width, h: Int = kind.height): List<String> {
        val options = Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, w); putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, w)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, h); putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, h)
        }
        val state = WidgetRules.shown(store.load(), WidgetStore(app).load())
        return shownTexts(widgets.views(kind, state, options).apply(app, FrameLayout(app))).map(WidgetText::loose)
    }

    private fun publish(asks: Int, at: Long = System.currentTimeMillis()) = widgets.publish(
        ContainerSnapshot(ContainerDto("s", "Shop"), requests = List(asks) { RequestDto(id = "$it", targetId = "me") }), shop, at,
    )

    @Test fun noProject() {
        assertEquals(listOf("Embodent", "Needs you", "0", "Open the app to pair"), draw(Widgets.Kind.Needs))
        assertEquals(listOf("No workspace yet", "Open Embodent and pair a workspace"), draw(Widgets.Kind.Glance))
    }

    @Test fun numbersThenSignedOutThenBack() {
        store.save(listOf(shop))
        publish(2)
        assertEquals(listOf("Shop", "Needs you", "2", "2 req"), draw(Widgets.Kind.Needs))
        assertEquals(
            listOf("Shop", "2", "need you", "No verifys waiting", "Verify", "No plans waiting", "Plan", "2 open requests", "Request"),
            draw(Widgets.Kind.Glance).dropLast(1),
        )
        widgets.signedOut("s")
        assertEquals(listOf("Shop", "Needs you", "2", "Signed out"), draw(Widgets.Kind.Needs))
        assertTrue(draw(Widgets.Kind.Glance).last().startsWith("Signed out · Updated "))
        publish(0)
        assertEquals(listOf("Shop", "Needs you", "0", "All clear"), draw(Widgets.Kind.Needs))
        assertTrue("Nothing waits on you" in draw(Widgets.Kind.Glance, h = 388))
    }

    @Test fun aRemovedProjectTakesItsNumbers() {
        store.save(listOf(shop))
        publish(1)
        store.remove("s")
        widgets.projectsChanged()
        assertEquals(emptyMap(), WidgetStore(app).load())
        widgets.signedOut("s") // nothing to mark
        assertEquals(emptyMap(), WidgetStore(app).load())
    }

    @Test fun theLinkNamesTheProject() {
        assertEquals("orcha://needs/s", Widgets.openIntent(app, "s").dataString)
        assertEquals("s", Widgets.projectOf(Widgets.openIntent(app, "s")))
        assertEquals("orcha://open", Widgets.openIntent(app, null).dataString)
        assertNull(Widgets.projectOf(Widgets.openIntent(app, null)))
        for (other in listOf("orcha://qa/s", "orcha://needs", "https://needs/s")) assertNull(Widgets.projectOf(Intent(Intent.ACTION_VIEW, Uri.parse(other))))
    }
}
