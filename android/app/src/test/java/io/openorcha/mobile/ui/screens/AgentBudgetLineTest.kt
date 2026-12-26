package io.openorcha.mobile.ui.screens

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.openorcha.mobile.data.AgentBudgetDto
import io.openorcha.mobile.ui.AgentSliceStore
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Row 493: the budget card of an agent with no limit of its own names the limit that does apply. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp")
class AgentBudgetLineTest {
    @get:Rule val rule = createComposeRule()

    /** No server listens here: the card shows the budget that the phone read last. */
    private fun show(id: String, budget: AgentBudgetDto) {
        AgentSliceStore.put(id, budget)
        rule.setContent { OrchaTheme { AgentBudgetSection("http://127.0.0.1:9", id, "Ada", "me") } }
    }

    @Test fun aProjectBudgetIsNamed() {
        show("budget-line-1", AgentBudgetDto(blockedBy = "project"))
        rule.onNodeWithText("Ada has no separate limit. The project budget applies.", substring = true).assertExists()
    }

    @Test fun noBudgetAtAllSaysSo() {
        show("budget-line-2", AgentBudgetDto())
        rule.onNodeWithText("Ada can start runs without a spending limit.", substring = true).assertExists()
    }
}
