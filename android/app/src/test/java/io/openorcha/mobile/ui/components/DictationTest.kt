package io.openorcha.mobile.ui.components

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.openorcha.mobile.ui.screens.ChatComposer
import io.openorcha.mobile.ui.screens.TaskCommentComposer
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/** The microphone in the task comment box and in the chat box: words land in the box, nothing is sent by itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictationTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val mic = "Dictate a message"
    private var draft by mutableStateOf("")
    private val sent = mutableListOf<String>()

    private fun addSpeechService() {
        val name = ComponentName("com.example.speech", "Speech")
        shadowOf(rule.activity.packageManager).run {
            addActivityIfNotPresent(name)
            addIntentFilterForActivity(name, IntentFilter(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply { addCategory(Intent.CATEGORY_DEFAULT) })
        }
    }

    private fun show(canSend: Boolean = true) = rule.setContent {
        OrchaTheme {
            TaskCommentComposer(
                assignee = "Ada", busy = false, onSend = if (canSend) ({ sent += it }) else null,
                onOpenThread = {}, draftState = draft to { draft = it },
            )
        }
    }

    private fun speak(words: String?, code: Int = Activity.RESULT_OK) {
        rule.onNodeWithContentDescription(mic).performClick()
        val started = shadowOf(rule.activity).nextStartedActivityForResult
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, started.intent.action)
        val data = words?.let { Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf(it)) }
        rule.runOnUiThread { shadowOf(rule.activity).receiveResult(started.intent, code, data) }
        rule.waitForIdle()
    }

    @Test
    fun wordsGoAfterTheTypedText() {
        addSpeechService(); show()
        speak("use blue paint")
        assertEquals("use blue paint", draft)
        draft = "Hello Ada, "
        speak("use blue paint")
        assertEquals("Hello Ada, use blue paint", draft)
        rule.onNode(hasSetTextAction()).performTextInput(" today")
        assertEquals("Hello Ada, use blue paint today", draft)
        assertEquals(emptyList(), sent)
    }

    @Test
    fun theChatBoxHasTheSameMicrophone() {
        addSpeechService()
        rule.setContent { OrchaTheme { ChatComposer(draft, { draft = it }, "Message Ada", canSend = true, onSend = { sent += draft }) } }
        draft = "Hello Ada, "
        speak("use blue paint")
        assertEquals("Hello Ada, use blue paint", draft)
        rule.onNode(hasSetTextAction()).performTextInput(" today")
        assertEquals("Hello Ada, use blue paint today", draft)
        assertEquals(emptyList(), sent)
    }

    @Test
    fun aCancelledSpeechWindowChangesNothing() {
        addSpeechService(); show()
        draft = "Keep this"
        speak(null, Activity.RESULT_CANCELED)
        speak("  ")
        assertEquals("Keep this", draft)
    }

    @Test
    fun noButtonWithoutASpeechService() {
        show()
        rule.onAllNodesWithContentDescription(mic).assertCountEquals(0)
    }

    @Test
    fun noButtonWhenTheBoxOnlyOpensTheThread() {
        addSpeechService(); show(canSend = false)
        rule.onAllNodesWithContentDescription(mic).assertCountEquals(0)
    }
}
