package io.openorcha.mobile.ui.screens

import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.ui.theme.SkinMode
import io.openorcha.mobile.ui.theme.ThemeMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Linear redesign helpers for Settings, the GitHub hub off-state and pairing. */
class SettingsGitHubPairingLinearTest {

    @Test
    fun executionSummaryShowsOnlyProjectWakeState() {
        assertEquals("Paused", executionSummary(false))
        assertEquals("Running", executionSummary(true))
        assertEquals("Running", executionSummary(null))
    }

    @Test
    fun devicesGroupOncePerServer() {
        val a = StoredContainer(id = "a", displayName = "Alpha", baseUrl = "https://box:8001")
        val b = StoredContainer(id = "b", displayName = "Beta", baseUrl = "https://box:8001")
        val c = StoredContainer(id = "c", displayName = "Cloud", baseUrl = "https://cloud.example")
        val groups = groupByServer(listOf(a, c, b))
        assertEquals(2, groups.size)
        assertEquals(listOf("a", "b"), groups[0].ids)
        assertEquals("https://box:8001", groups[0].title)
        assertEquals("Alpha, Beta", groups[0].subtitle)
        assertEquals("Cloud", groups[1].title)
        assertEquals("https://cloud.example", groups[1].subtitle)
    }

    @Test
    fun themeOptionsCallAutoSystem() {
        assertEquals(listOf("System", "Light", "Dark"), THEME_OPTIONS.map { it.second })
        assertEquals(ThemeMode.Auto, THEME_OPTIONS.first().first)
    }

    @Test
    fun skinOptionsPutLinearFirst() {
        assertEquals(SkinMode.Classic, SKIN_OPTIONS.first().first)
        assertEquals("Linear", SKIN_OPTIONS.first().second)
        assertEquals(SkinMode.entries.size, SKIN_OPTIONS.size)
    }

    @Test
    fun missingGitHubAppGetsFriendlyCopyWithoutJargon() {
        val (title, message) = githubUnavailableCopy("no_token", "No GitHub installation token is wired")
        assertEquals("GitHub isn't connected on this server", title)
        assertEquals("An admin can install the Embodent GitHub App from the portal under Settings › Integrations.", message)
        assertFalse(message.contains("token", ignoreCase = true))
        assertFalse(message.contains("wired", ignoreCase = true))
        // Unknown reason but a jargon detail is still the missing-app case.
        assertTrue(isGitHubAppMissing(null, "installation token missing"))
    }

    @Test
    fun otherUnavailableReasonsKeepTheirMeaning() {
        assertFalse(isGitHubAppMissing("repo_not_connected", null))
        assertEquals("No repository connected", githubUnavailableCopy("repo_not_connected", null).first)
        assertTrue(githubUnavailableCopy("rate_limited", null).second.contains("rate-limiting"))
        assertFalse(githubUnavailableCopy("unreachable", null).second.contains("Orcha"))
    }

    @Test
    fun aRepositoryThatGitHubDoesNotShowIsNamed() {
        val phase = io.openorcha.mobile.domain.GitHubHubUx.phase(
            io.openorcha.mobile.data.GitHubPullsResponse(available = false, reason = "repo_not_connected", repo = "acme/shop"),
        ) as io.openorcha.mobile.domain.GitHubPullsPhase.Unavailable
        val issues = io.openorcha.mobile.domain.GitHubHubUx.phase(
            io.openorcha.mobile.data.GitHubIssuesResponse(available = false, reason = "repo_not_connected", repo = "acme/shop"),
        ) as io.openorcha.mobile.domain.GitHubIssuesPhase.Unavailable
        assertEquals("acme/shop", issues.repo)
        assertEquals(
            "Can't reach acme/shop" to "GitHub does not show this repository to Embodent. It may be renamed, deleted or private. " +
                "Check the name, then check Settings › Integrations on the portal.",
            githubUnavailableCopy(phase.reason, phase.detail, phase.repo),
        )
        // No repository: the words stay. Other reasons keep their words, with or without a name.
        assertEquals(githubUnavailableCopy("repo_not_connected", null), githubUnavailableCopy("repo_not_connected", null, ""))
        assertEquals("No repository connected", githubUnavailableCopy("repo_not_connected", null, null).first)
        for (reason in listOf("unreachable", "rate_limited", "no_token")) {
            assertEquals(githubUnavailableCopy(reason, null), githubUnavailableCopy(reason, null, "acme/shop"))
        }
    }

    @Test
    fun pairingStepperHasThreeSteps() {
        assertEquals(listOf("Address", "Sign in", "Connected"), PairingStep.entries.map { it.title })
        assertEquals("Your agents, approvals and reviews — in your pocket.", PAIRING_TAGLINE)
    }
}
