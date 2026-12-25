package io.openorcha.mobile.ui.components

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeepInListTest {
    @get:Rule val rule = createComposeRule()

    private fun rowLeavesTheScreen(keep: Boolean) {
        val list = LazyListState()
        rule.setContent {
            LazyColumn(Modifier.height(200.dp), list) {
                item {
                    if (keep) KeepInList()
                    AlertDialog({}, { Text("Save") }, text = { Text("Who does Rosa report to?") })
                }
                items(60) { Text("Row $it", Modifier.height(50.dp)) }
            }
        }
        rule.onNodeWithText("Who does Rosa report to?").assertExists()
        rule.runOnIdle { runBlocking { list.scrollToItem(40) } }
        rule.waitForIdle()
    }

    @Test fun theSheetStaysWhenItsRowLeavesTheScreen() {
        rowLeavesTheScreen(keep = true)
        rule.onNodeWithText("Who does Rosa report to?").assertExists()
    }

    /** Shows that the list takes the sheet away without the rule. */
    @Test fun withoutTheRuleTheSheetGoesWithItsRow() {
        rowLeavesTheScreen(keep = false)
        rule.onNodeWithText("Who does Rosa report to?").assertDoesNotExist()
    }
}
