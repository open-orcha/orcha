package io.openorcha.mobile.ui.screens

import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.components.LSection
import io.openorcha.mobile.ui.components.MarkdownText
import io.openorcha.mobile.ui.components.RawImagePreview
import io.openorcha.mobile.ui.components.pulseAlpha
import io.openorcha.mobile.ui.theme.OrchaTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Small rows of the parity table: 421, 423, 426, 456, 459 and 464. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmallRowsTest {
    @get:Rule val rule = createComposeRule()

    private fun layoutOf(text: String): TextLayoutResult {
        val out = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(out)
        return out.single()
    }

    @Test fun aSectionTitleNeverBreaksInsideAWord() {
        var width by mutableStateOf(320.dp)
        val note = "Resets on the first of the month"
        rule.setContent {
            OrchaTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                    Box(Modifier.width(width)) { LSection("Budget", trailing = { Text(note) }) {} }
                }
            }
        }
        assertEquals(1, layoutOf("Budget").lineCount)
        assertTrue(rule.onNodeWithText(note).getUnclippedBoundsInRoot().top >= rule.onNodeWithText("Budget").getUnclippedBoundsInRoot().bottom)
        width = 400.dp * 2
        rule.waitForIdle()
        val beside = rule.onNodeWithText(note).getUnclippedBoundsInRoot()
        assertTrue(beside.top < rule.onNodeWithText("Budget").getUnclippedBoundsInRoot().bottom && beside.left > 100.dp)
    }

    @Test fun aTableColumnFollowsItsDelimiter() {
        rule.setContent { OrchaTheme { MarkdownText("| Name | Cost | Mark |\n|---|---:|:---:|\n| Ada | 12 | x |") } }
        val aligns = listOf("Name", "Ada", "Cost", "12", "Mark", "x").map { layoutOf(it).layoutInput.style.textAlign }
        assertEquals(listOf(TextAlign.Start, TextAlign.Start, TextAlign.End, TextAlign.End, TextAlign.Center, TextAlign.Center), aligns)
    }

    @Test fun theOldPictureStaysUntilTheNewVersionIsRead() {
        val png = ByteArrayOutputStream().also {
            android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val second = CompletableDeferred<ByteArray>()
        var version by mutableStateOf("1")
        rule.setContent {
            OrchaTheme { RawImagePreview(key = "a:$version", description = "Picture", holdFor = "a") { if (version == "1") png else second.await() } }
        }
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithContentDescription("Picture").assertExists() }.isSuccess }
        version = "2"
        rule.waitForIdle()
        rule.onNodeWithText("Loading preview…").assertDoesNotExist()
        rule.onNodeWithContentDescription("Picture").assertExists()
        second.completeExceptionally(java.io.IOException("gone"))
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Picture").assertExists()
    }

    @Test fun thePulseStandsStillWithoutAnimations() {
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val seen = mutableSetOf<Float>()
        rule.mainClock.autoAdvance = false
        rule.setContent { OrchaTheme { seen += pulseAlpha() } }
        repeat(10) { rule.mainClock.advanceTimeBy(200) }
        assertEquals(setOf(1f), seen)
    }

    private val ada = AgentDto(id = "a1", alias = "Ada", kind = "ai")

    private fun chat(state: OrchaUiState, onRefresh: () -> Unit = {}) = rule.setContent {
        OrchaTheme { ConversationScreen(state = state, onBack = {}, onRefresh = onRefresh, onSend = {}, onEnd = {}, onOpenRun = {}, onOpenTask = {}) }
    }

    private val base = OrchaUiState(
        selectedContainer = StoredContainer(id = "p", displayName = "P", baseUrl = "http://0.0.0.0:1", humanAgentId = "me"),
        selectedAgent = ada, conversationLoaded = true,
    )

    @Test fun aChatThatDidNotLoadSaysSoAndTriesAgain() {
        var tries = 0
        chat(base.copy(error = "No connection.")) { tries++ }
        rule.onNodeWithText("Couldn't load the conversation").assertExists()
        rule.onNodeWithText("No connection.").assertExists() // one time: not also as a banner
        rule.onNodeWithText("No conversation yet").assertDoesNotExist()
        rule.onNodeWithText("Try again").performClick()
        rule.runOnIdle { assertEquals(1, tries) }
    }

    @Test fun anAgentOnATaskSaysThatTheMessageQueues() {
        chat(base.copy(selectedAgent = ada.copy(status = "working", currentTask = io.openorcha.mobile.data.AgentTaskRef(taskId = "t", title = "Fix it"))))
        rule.onNodeWithText("Ada is on a task — your message queues.").assertExists()
        rule.onNodeWithText("Send a message to wake Ada.").assertExists()
    }
}
