package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TaskMessageDto
import io.openorcha.mobile.domain.CommentAttachments
import io.openorcha.mobile.ui.components.Bubble
import io.openorcha.mobile.ui.components.BubbleKind
import io.openorcha.mobile.ui.theme.OrchaTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** GH #423: comment attachments on the task page (Activity) and in a thread bubble. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommentAttachmentsUiTest {
    @get:Rule val rule = createComposeRule()

    private val task = TaskDto(id = "9f8e7d6c-0000-4000-8000-000000000002", title = "This task")
    private val long = "A long comment that the Activity list collapses to six lines. ".repeat(40)
    private val pdf = buildJsonObject {
        put("id", "0c2d_report.pdf"); put("name", "report.pdf"); put("size", 1536)
        put("content_type", "application/pdf"); put("kind", "file"); put("url", "/api/tasks/t1/attachments/0c2d_report.pdf")
    }
    private val png = buildJsonObject {
        put("id", "0a1b_screen.png"); put("name", "screen.png"); put("size", 2048)
        put("content_type", "image/png"); put("kind", "image"); put("url", "/api/tasks/t1/attachments/0a1b_screen.png")
    }

    @Test fun collapsedActivityCommentStillShowsItsAttachments() {
        val message = TaskMessageDto(messageId = "c1", authorAlias = "Kedar", isHuman = true, body = long, attachments = listOf(png, pdf))
        val asked = mutableListOf<String>()
        rule.setContent {
            OrchaTheme {
                Column(Modifier.width(360.dp)) {
                    TaskDetailPanes(
                        task = task, messages = listOf(message), runs = emptyList(), agents = emptyList(),
                        tasks = listOf(task), pane = DetailPane.Activity, onSelectPane = {},
                        onOpenThread = {}, onOpenTask = {}, onOpenRun = {},
                        loadAttachment = { url -> asked += url; throw IllegalStateException("offline") },
                    )
                }
            }
        }
        rule.onNodeWithText("Show more").assertExists() // the text is collapsed…
        rule.onNodeWithTag(COMMENT_ATTACHMENTS_TAG, useUnmergedTree = true).assertExists() // …and the files still show
        rule.onNodeWithText("report.pdf", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("1.5 KB", useUnmergedTree = true).assertExists()
        rule.waitForIdle()
        // the image preview asked the authenticated loader for the server path, and failed gracefully
        assertEquals(listOf("/api/tasks/t1/attachments/0a1b_screen.png"), asked)
        rule.onNodeWithText("Couldn't load this image.", useUnmergedTree = true).assertExists()
    }

    @Test fun commentWithoutAttachmentsShowsNoAttachmentRow() {
        val message = TaskMessageDto(messageId = "c2", authorAlias = "Andrew", body = "plain")
        rule.setContent {
            OrchaTheme {
                TaskDetailPanes(
                    task = task, messages = listOf(message), runs = emptyList(), agents = emptyList(),
                    tasks = listOf(task), pane = DetailPane.Activity, onSelectPane = {},
                    onOpenThread = {}, onOpenTask = {}, onOpenRun = {},
                )
            }
        }
        rule.onNodeWithText("plain", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag(COMMENT_ATTACHMENTS_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun threadBubbleShowsFileChipAndTapOpensTheViewer() {
        val log = buildJsonObject {
            put("id", "0e3f_run.log"); put("name", "run.log"); put("size", 15)
            put("content_type", "text/plain; charset=utf-8"); put("kind", "file"); put("url", "/api/tasks/t1/attachments/0e3f_run.log")
        }
        val atts = CommentAttachments.parse(listOf(log))
        rule.setContent {
            OrchaTheme {
                Bubble(BubbleKind.Theirs, "", author = "Kedar", trailingContent = {
                    CommentAttachmentList(atts, { "hello from file".toByteArray() })
                })
            }
        }
        rule.onNodeWithContentDescription("File attachment run.log, 15 B").assertExists().performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Share run.log").assertExists()
        rule.onNodeWithText("hello from file").assertExists()
        rule.onNodeWithContentDescription("Close").performClick()
        rule.waitForIdle()
        rule.onAllNodesWithContentDescription("Share run.log").assertCountEquals(0)
    }
}
