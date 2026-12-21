package io.openorcha.mobile.ui.screens

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.openorcha.mobile.data.ModelsResponse
import io.openorcha.mobile.domain.AgentConfigHistoryUx
import io.openorcha.mobile.domain.ModelProvider
import io.openorcha.mobile.domain.UsageFormat
import io.openorcha.mobile.domain.providerFor
import io.openorcha.mobile.ui.components.ModelTag
import io.openorcha.mobile.ui.theme.OrchaTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * GH #432: the server drops Claude Fable 5.1 from `GET /api/models`. The agent model picker must offer
 * exactly the server's catalog — no private fallback list and no re-inserting an agent's saved model —
 * while history (an agent still saved on, or a run/usage row recorded with, `claude-fable-5-1`) stays
 * readable with its Claude mark and a "Fable 5.1" name.
 *
 * Task cbba072e: the same holds for the superseded Codex models (gpt-6-astra, gpt-5.6-*, gpt-5.5,
 * gpt-5.4, gpt-5.4-mini, gpt-5.3-codex-spark). The catalog offers only the newest Codex model of
 * each line; an agent saved on an old id can move to its replacement from the phone, and old ids in
 * history keep their OpenAI mark and raw id.
 *
 * Task 1a67fbe4: Opus 5.6 and Sonnet 5.6 replace Opus 5.5 and Sonnet 5.5. The catalog offers only
 * the 5.6 models; an agent saved on a 5.5 id can move to 5.6 from the phone, and 5.5 ids in runs,
 * usage and config history keep their Claude mark and their own readable name.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModelCatalogRemovalTest {
    @get:Rule val rule = createComposeRule()

    /** The live `/api/models` shape (extra `reasoning_efforts` and `default`) with Fable 5.1, the old Codex ids and the Claude 5.5 ids removed. */
    private val catalogJson = """
        {"models":[
          {"id":"claude-fable-5-2","name":"Fable 5.2","runtime":"claude","reasoning_efforts":["low","medium","high","xhigh","max"]},
          {"id":"claude-opus-5-6","name":"Opus 5.6","runtime":"claude","reasoning_efforts":["low","medium","high","xhigh","max"]},
          {"id":"claude-sonnet-5-6","name":"Sonnet 5.6","runtime":"claude","reasoning_efforts":["low","medium","high","xhigh","max"]},
          {"id":"claude-fable-5","name":"Fable 5","runtime":"claude","reasoning_efforts":["low","medium","high","xhigh","max"]},
          {"id":"gpt-6.3-astra","name":"GPT-6.3 Astra","runtime":"codex","reasoning_efforts":["low","medium","high","xhigh","max","ultra"]},
          {"id":"gpt-6.2-sol","name":"GPT-6.2 Sol","runtime":"codex","reasoning_efforts":["low","medium","high","xhigh","max","ultra"]},
          {"id":"gpt-6.1-terra","name":"GPT-6.1 Terra","runtime":"codex","reasoning_efforts":["low","medium","high","xhigh","max","ultra"]},
          {"id":"gpt-6-luna","name":"GPT-6 Luna","runtime":"codex","reasoning_efforts":["low","medium","high","xhigh","max"]}
        ],"default":"claude-opus-5-6"}
    """.trimIndent()

    /** Same tolerant reader settings as `createOrchaHttpClient`. */
    private val wireJson = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }
    private val catalog = wireJson.decodeFromString(ModelsResponse.serializer(), catalogJson).models
    private val removed = "claude-fable-5-1"
    private var confirmed: String? = null

    private fun mountPicker(current: String?) {
        rule.setContent {
            OrchaTheme {
                ModelPickerSheet(models = catalog, current = current, busy = false, onDismiss = {}) { confirmed = it }
            }
        }
        rule.waitForIdle()
    }

    @Test fun pickerOffersOnlyTheServerCatalogWhenTheSavedModelWasRemoved() {
        mountPicker(current = removed)
        rule.onAllNodesWithText("Fable 5.1").assertCountEquals(0)
        rule.onAllNodesWithText(removed).assertCountEquals(0)
        rule.onAllNodesWithText("Current").assertCountEquals(0) // the saved id is not re-inserted as a row
        catalog.forEach { m -> rule.onNodeWithText(m.name!!).assertExists() }
        rule.onNodeWithText("Pick a different model").performScrollTo().assertIsNotEnabled()
        assertEquals(null, confirmed)
    }

    @Test fun fable52StaysSelectableFromAnAgentSavedOnTheRemovedModel() {
        mountPicker(current = removed)
        rule.onNodeWithText("Fable 5.2").performScrollTo().performClick()
        rule.onNodeWithText("Change to Fable 5.2").performScrollTo().assertIsEnabled().performClick()
        assertEquals("claude-fable-5-2", confirmed)
    }

    /** Control for the removal case: a saved model that IS offered still gets its Current tag. */
    @Test fun aSavedModelStillInTheCatalogIsMarkedCurrent() {
        mountPicker(current = "claude-fable-5-2")
        rule.onNodeWithText("Current").assertExists()
        rule.onNodeWithText("Pick a different model").performScrollTo().assertIsNotEnabled()
    }

    @Test fun historicalFable51KeepsItsClaudeMarkAndRawIdInAModelTag() {
        rule.setContent { OrchaTheme { ModelTag(removed) } }
        rule.onNodeWithText(removed).assertExists()
        rule.onNodeWithContentDescription(ModelProvider.Claude.label).assertExists()
    }

    @Test fun historicalFable51NameStaysReadableWithoutACatalogEntry() {
        val names = catalog.mapNotNull { m -> m.name?.let { m.id to it } }.toMap() // as ProjectMetricsScreen builds it
        assertFalse(removed in names)
        assertEquals("Fable 5.1", UsageFormat.modelName(removed, names))
        assertEquals(ModelProvider.Claude, providerFor(removed))
        assertEquals("Fable 5.2", UsageFormat.modelName("claude-fable-5-2", names))
        assertEquals(ModelProvider.Claude, providerFor("claude-fable-5-2"))
        assertTrue(catalog.any { it.id == "claude-fable-5-2" })
    }

    private val removedCodex = listOf(
        "gpt-6-astra", "gpt-5.6-sol", "gpt-5.6-terra", "gpt-5.6-luna",
        "gpt-5.5", "gpt-5.4", "gpt-5.4-mini", "gpt-5.3-codex-spark",
    )

    @Test fun catalogOffersOnlyTheNewestCodexModels() {
        assertEquals(
            listOf("gpt-6.3-astra", "gpt-6.2-sol", "gpt-6.1-terra", "gpt-6-luna"),
            catalog.filter { it.runtime == "codex" }.map { it.id },
        )
        assertTrue(catalog.none { it.id in removedCodex })
    }

    @Test fun agentOnARemovedCodexModelSeesOnlyTheCatalogAndCanMoveToItsReplacement() {
        mountPicker(current = "gpt-6-astra")
        rule.onAllNodesWithText("gpt-6-astra").assertCountEquals(0)
        rule.onAllNodesWithText("GPT-6 Astra").assertCountEquals(0)
        rule.onAllNodesWithText("Current").assertCountEquals(0)
        catalog.filter { it.runtime == "codex" }.forEach { m -> rule.onNodeWithText(m.name!!).assertExists() }
        rule.onNodeWithText("Pick a different model").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("GPT-6.3 Astra").performScrollTo().performClick()
        rule.onNodeWithText("Change to GPT-6.3 Astra").performScrollTo().assertIsEnabled().performClick()
        assertEquals("gpt-6.3-astra", confirmed)
    }

    @Test fun historicalCodexIdsKeepTheirOpenAIMarkAndRawId() {
        val names = catalog.mapNotNull { m -> m.name?.let { m.id to it } }.toMap()
        removedCodex.forEach { id ->
            assertFalse(id in names)
            assertEquals(ModelProvider.OpenAI, providerFor(id))
            assertEquals(id, UsageFormat.modelName(id, names)) // never the replacement's catalog name
        }
        assertEquals("GPT-6.3 Astra", UsageFormat.modelName("gpt-6.3-astra", names))
        rule.setContent { OrchaTheme { ModelTag("gpt-6-astra") } }
        rule.onNodeWithText("gpt-6-astra").assertExists()
        rule.onNodeWithContentDescription(ModelProvider.OpenAI.label).assertExists()
    }

    private val removedClaude55 = mapOf("claude-opus-5-5" to "Opus 5.5", "claude-sonnet-5-5" to "Sonnet 5.5")

    @Test fun catalogOffersOpusAndSonnet56NotThe55Models() {
        val claude = catalog.filter { it.runtime == "claude" }.map { it.id }
        assertEquals(listOf("claude-fable-5-2", "claude-opus-5-6", "claude-sonnet-5-6"), claude.take(3))
        assertTrue(catalog.none { it.id in removedClaude55.keys })
        assertTrue(catalog.none { it.name in removedClaude55.values })
    }

    @Test fun agentOnOpus55SeesOnlyTheCatalogAndCanMoveToOpus56() {
        mountPicker(current = "claude-opus-5-5")
        rule.onAllNodesWithText("claude-opus-5-5").assertCountEquals(0)
        rule.onAllNodesWithText("Opus 5.5").assertCountEquals(0)
        rule.onAllNodesWithText("Current").assertCountEquals(0) // the saved 5.5 id is not re-inserted as a row
        rule.onNodeWithText("Pick a different model").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Opus 5.6").performScrollTo().performClick()
        rule.onNodeWithText("Change to Opus 5.6").performScrollTo().assertIsEnabled().performClick()
        assertEquals("claude-opus-5-6", confirmed)
    }

    @Test fun agentOnSonnet55CanMoveToSonnet56() {
        mountPicker(current = "claude-sonnet-5-5")
        rule.onAllNodesWithText("Sonnet 5.5").assertCountEquals(0)
        rule.onNodeWithText("Sonnet 5.6").performScrollTo().performClick()
        rule.onNodeWithText("Change to Sonnet 5.6").performScrollTo().assertIsEnabled().performClick()
        assertEquals("claude-sonnet-5-6", confirmed)
    }

    @Test fun historicalClaude55IdsKeepTheirClaudeMarkAndOwnName() {
        val names = catalog.mapNotNull { m -> m.name?.let { m.id to it } }.toMap() // as ProjectMetricsScreen builds it
        removedClaude55.forEach { (id, name) ->
            assertFalse(id in names)
            assertEquals(ModelProvider.Claude, providerFor(id))
            assertEquals(name, UsageFormat.modelName(id, names)) // never the 5.6 successor's catalog name
            assertEquals(id, AgentConfigHistoryUx.value("model", JsonPrimitive(id)))
        }
        assertEquals("Opus 5.6", UsageFormat.modelName("claude-opus-5-6", names))
        assertEquals("Sonnet 5.6", UsageFormat.modelName("claude-sonnet-5-6", names))
        rule.setContent { OrchaTheme { ModelTag("claude-opus-5-5") } }
        rule.onNodeWithText("claude-opus-5-5").assertExists()
        rule.onNodeWithContentDescription(ModelProvider.Claude.label).assertExists()
    }
}
