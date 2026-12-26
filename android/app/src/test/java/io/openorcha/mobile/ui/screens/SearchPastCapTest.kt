package io.openorcha.mobile.ui.screens

import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerTaskPage
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.ui.TaskPagesController
import io.openorcha.mobile.ui.theme.OrchaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Row 500: the Search tab finds a task past the snapshot's 1000 rows, when the phone has read it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp")
class SearchPastCapTest {
    @get:Rule val rule = createComposeRule()

    private val project = StoredContainer("c", "Shop", "http://0.0.0.0:9", humanAgentId = "me")
    private val far = TaskDto(id = "t1001", title = "Paint the far fence", status = "completed")
    private val opened = mutableListOf<String>()
    private var fail = false
    private val pages = TaskPagesController(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) { _, _ ->
        if (fail) error("offline") else ContainerTaskPage(listOf(far), total = 1001, hasMore = false)
    }
    private val rows = (1..1000).map { TaskDto(id = "t$it", title = "Task $it", status = "ready") }

    private fun search(query: String, total: Int) = rule.setContent {
        OrchaTheme {
            SearchTab(
                ContainerSnapshot(ContainerDto(id = "c", name = "Shop"), tasks = rows, taskTotal = total), "me", query, {},
                onOpenTask = { opened += it }, onOpenRequest = {}, onOpenAgent = {}, container = project, taskPages = pages,
            )
        }
    }
    private val notAll = "Nothing matches in the loaded tasks. Load more to search the rest."

    @Test fun aTaskPastTheFirst1000IsFoundAfterLoadMore() {
        search("far fence", total = 1001)
        rule.onNodeWithText(notAll).assertExists()
        fail = true
        rule.onNodeWithText("Load more tasks (1 more)").performClick()
        rule.waitForIdle()
        fail = false
        rule.onNodeWithText("Couldn't load more. Tap to retry.").performClick()
        rule.waitForIdle()
        rule.onNodeWithText(notAll).assertDoesNotExist()
        rule.onNodeWithText("Load more", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Paint the far fence").performClick()
        assertEquals(listOf("t1001"), opened)
    }

    @Test fun aTaskThatTheTasksTabReadIsFoundAtOnce() {
        rule.runOnUiThread { pages.loadMore(project, rows) }
        search("far fence", total = 1001)
        rule.onNodeWithText("Paint the far fence").assertExists()
    }

    @Test fun aProjectOf1000TasksHasNoSuchRow() {
        search("far fence", total = 1000)
        rule.onNodeWithText("Nothing matches “far fence”. Try a title, an agent, or a status.").assertExists()
        rule.onNodeWithText("Load more", substring = true).assertDoesNotExist()
    }

    @Test fun nothingShowsBeforeAWordIsTyped() {
        search("", total = 1001)
        rule.onNodeWithText("Load more", substring = true).assertDoesNotExist()
    }
}
