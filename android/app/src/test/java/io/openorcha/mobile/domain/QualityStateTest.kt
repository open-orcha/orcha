package io.openorcha.mobile.domain

import io.openorcha.mobile.data.QaRequestDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Quality filter state, the Home card numbers and the loaded-thing rules (design README sections 1 and 4). */
class QualityStateTest {
    @Test
    fun `sections are in pill order and Runs is the default`() {
        assertEquals(listOf("Runs", "Findings", "Drafts", "Requests"), QaSection.entries.map { it.name })
        assertEquals(QaSection.Runs, QaFilters().section)
        assertEquals("draft", QaFilters().draftsStatus)
        assertEquals(QaRequestChip.All, QaFilters().requests)
    }

    @Test
    fun `a Home count row opens its section and clears the other chips of that section`() {
        val set = QaFilters(
            runsPlatform = "ios", runsKind = "check", findingsPlatform = "web", findingsSeverity = "major",
            draftsPlatform = "android", draftsStatus = "retired", requests = QaRequestChip.Failed,
        )
        val runs = set.runsGoing()
        assertEquals(listOf(QaSection.Runs, "running", null, null), listOf(runs.section, runs.runsStatus, runs.runsPlatform, runs.runsKind))
        assertEquals("web", runs.findingsPlatform) // another section keeps its chips
        val drafts = set.draftsToReview()
        assertEquals(listOf(QaSection.Drafts, "draft", null), listOf(drafts.section, drafts.draftsStatus, drafts.draftsPlatform))
        val findings = set.openFindings()
        assertEquals(listOf(QaSection.Findings, "open", null, null), listOf(findings.section, findings.findingsStatus, findings.findingsPlatform, findings.findingsSeverity))
        val requests = set.openRequests()
        assertEquals(listOf(QaSection.Requests, QaRequestChip.Open), listOf(requests.section, requests.requests))
    }

    @Test
    fun `the Home card counts one row per waiting time limit and one row for all drafts`() {
        val waiting = QaRequestDto(id = "r1", kind = "check", platform = "ios", status = "requested", minutes = 60.0)
        val data = QaHomeData(available = true, runningCount = 1, draftCount = 6, draftPlatforms = listOf("ios"), openFindingCount = 9, waitingRequests = listOf(waiting))
        assertEquals(2, data.waitingCount)
        assertEquals(QaWaitingTarget.OpenRequests, data.waitingTarget)
        assertFalse(data.isQuiet)
        assertTrue(QaHomeData(available = true).isQuiet)
        assertEquals(QaWaitingTarget.Request("r1"), QaHomeData(available = true, waitingRequests = listOf(waiting)).waitingTarget)
    }

    @Test
    fun `a failed load keeps the last value and its age`() {
        val empty = QaResource<List<String>>()
        assertTrue(empty.showsSkeleton)
        val loaded = empty.loaded(listOf("a"), nowMs = 1_000)
        assertFalse(loaded.showsSkeleton)
        val offline = loaded.copy(loading = true).failed(QaLoadError.Offline)
        assertEquals(listOf("a"), offline.value)
        assertEquals(1_000L, offline.loadedAtMs)
        assertTrue(offline.isOffline)
        assertFalse(offline.loading)
        assertFalse(empty.failed(QaLoadError.Failed("x")).showsSkeleton)
        assertEquals(null, loaded.loaded(listOf("b"), nowMs = 2_000).error)
    }

    @Test
    fun `the Home card keeps the last good numbers with the stale mark after a failed reload`() {
        val now = 10_000_000L
        val good = QaResource(QaHomeData(available = true, draftCount = 2, openFindingCount = 1), loadedAtMs = now - 12 * 60_000)
        // A good load: the numbers, the plain age line, no banner.
        assertEquals(QaHomeCardView.Numbers(good.value!!, offlineBanner = false, updatedLine = "Updated 12 min ago"), QaHomeCardView.of(good, now))
        // A server error and an answer with a missing count: the numbers stay, marked stale, with no banner.
        listOf(QaLoadError.Failed("HTTP 500"), QaLoadError.Failed("The overview answer is incomplete")).forEach { error ->
            assertEquals(
                QaHomeCardView.Numbers(good.value!!, offlineBanner = false, updatedLine = "Updated 12 min ago · may be out of date"),
                QaHomeCardView.of(good.failed(error), now), error.message,
            )
        }
        // An unreachable laptop: the same line, under the warn banner.
        assertEquals(
            QaHomeCardView.Numbers(good.value!!, offlineBanner = true, updatedLine = "Updated 12 min ago · may be out of date"),
            QaHomeCardView.of(good.failed(QaLoadError.Offline), now),
        )
        // An ended sign-in keeps the numbers as before (not ruled yet).
        assertEquals(QaHomeCardView.Numbers(good.value!!, offlineBanner = false, updatedLine = "Updated 12 min ago"), QaHomeCardView.of(good.failed(QaLoadError.SignIn), now))
    }

    @Test
    fun `a 404 hides the Home card with or without numbers from an earlier load`() {
        val empty = QaResource<QaHomeData>()
        val good = QaResource(QaHomeData(available = true, draftCount = 2), loadedAtMs = 1_000)
        assertEquals(QaHomeCardView.Hidden, QaHomeCardView.of(empty.failed(QaLoadError.NotFound), 2_000))
        assertEquals(QaHomeCardView.Hidden, QaHomeCardView.of(good.failed(QaLoadError.NotFound), 2_000))
        // The next good load shows the card again.
        assertTrue(QaHomeCardView.of(good.failed(QaLoadError.NotFound).loaded(good.value!!, 3_000), 3_000) is QaHomeCardView.Numbers)
        // With no good numbers: the error card for each other failure, the skeleton before the first answer.
        listOf(QaLoadError.Failed("HTTP 500"), QaLoadError.Offline, QaLoadError.SignIn).forEach { error ->
            assertEquals(QaHomeCardView.Error, QaHomeCardView.of(empty.failed(error), 2_000), error.toString())
        }
        assertEquals(QaHomeCardView.Loading, QaHomeCardView.of(empty, 2_000))
    }

    @Test
    fun `a list with no held rows and no laptop is a landing state without the banner`() {
        val empty = QaResource<List<String>>()
        val held = QaResource(listOf("a"), loadedAtMs = 1_000)
        // No rows held: no banner (nothing was "last loaded"), the landing state with one line per section.
        assertEquals(QaListState.OfflineEmpty, QaListState.of(empty.failed(QaLoadError.Offline)))
        assertFalse(QaListState.showsOfflineBanner(empty.failed(QaLoadError.Offline)))
        assertEquals("Can't reach this Embodent", QaLandingWords.OFFLINE_TITLE)
        assertEquals(
            listOf(
                "Runs show when your laptop is back.", "Findings show when your laptop is back.",
                "Drafts show when your laptop is back.", "Requests show when your laptop is back.",
            ),
            QaSection.entries.map(QaLandingWords::sectionOfflineMessage),
        )
        assertEquals("Try again", QaLandingWords.TRY_AGAIN)
        // A chip with no loaded rows is the same case: the held list of other chips is not shown.
        assertEquals(QaListState.OfflineEmpty, QaListState.of(held.failed(QaLoadError.Offline).withoutValue()))
        // Rows held: the rows under the banner and the age line, as before.
        assertEquals(QaListState.Rows, QaListState.of(held.failed(QaLoadError.Offline)))
        assertTrue(QaListState.showsOfflineBanner(held.failed(QaLoadError.Offline)))
        assertFalse(QaListState.showsOfflineBanner(held))
        // The other states of a list.
        assertEquals(QaListState.Rows, QaListState.of(held))
        assertEquals(QaListState.Skeleton, QaListState.of(empty))
        assertEquals(QaListState.UpdateOrcha, QaListState.of(held.failed(QaLoadError.NotFound)))
        assertEquals(QaListState.Error, QaListState.of(held.failed(QaLoadError.Failed("HTTP 500"))))
    }

    @Test
    fun `a list after an ended sign-in uses the words of the item screens`() {
        val held = QaResource(listOf("a"), loadedAtMs = 1_000)
        assertEquals(QaListState.SignIn, QaListState.of(held.failed(QaLoadError.SignIn)))
        assertEquals(QaListState.SignIn, QaListState.of(QaResource<List<String>>().failed(QaLoadError.SignIn)))
        assertEquals("Sign in again to open this", QaLandingWords.SIGN_IN_TITLE)
        assertEquals("Your sign-in for Sample project ended.", QaLandingWords.signInMessage("Sample project"))
        assertEquals("Your sign-in for this project ended.", QaLandingWords.signInMessage(null))
        // "Sign in" when the screen can start it; "Try again" only when it cannot.
        assertEquals("Sign in", QaLandingWords.signInAction(canSignIn = true))
        assertEquals("Try again", QaLandingWords.signInAction(canSignIn = false))
    }

    @Test
    fun `the age line names the age and the offline case`() {
        val now = 10_000_000L
        assertEquals("Updated just now", QaFreshness.updatedLine(now - 20_000, offline = false, nowMs = now))
        assertEquals("Updated 12 min ago · may be out of date", QaFreshness.updatedLine(now - 12 * 60_000, offline = true, nowMs = now))
        assertEquals("Updated 3 h ago", QaFreshness.updatedLine(now - 3 * 3_600_000L - 5, offline = false, nowMs = now))
        assertEquals(null, QaFreshness.updatedLine(null, offline = true, nowMs = now))
        assertEquals("Can't reach this Embodent. Showing the last loaded runs. Changes are off until it's back.", QaFreshness.offlineBanner("runs"))
    }

    @Test
    fun `a check run lists its scenarios failed first with one verdict per criterion`() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }
        val run: io.openorcha.mobile.data.QaRunDto = json.decodeFromString(
            """{"session":{"id":"s1","kind":"check","platform":"android","status":"failed"},
                "verdicts":[{"scenario_id":"sc1","criterion_index":0,"verdict":"pass"},{"scenario_id":"sc1","criterion_index":1,"verdict":"fail"},
                            {"scenario_id":"sc2","criterion_index":0,"verdict":"pass"}],
                "scenarios":[{"id":"sc2","name":"Close a task","criteria":["Close works"],"status":"validated","platform":"android"},
                             {"id":"sc1","name":"Pair a phone","criteria":["Opens","Pair turns on","Shows on Home"],"status":"validated","platform":"android"}]}""",
        )
        val results = QaCheckRun.scenarioResults(run)
        assertEquals(listOf("sc1", "sc2"), results.map { it.scenario.id })
        assertEquals(1, results[0].passCount)
        assertEquals(listOf("pass", "fail", null), results[0].criteria.map { it.second })
        assertEquals(listOf("fail", "pass"), results.map { it.worst })
        assertEquals(QaTally(pass = 2, fail = 1), QaRules.tally(run.verdicts.map { it.verdict }))
    }

    @Test
    fun `a verdict word the app does not know is never a pass`() {
        val sc = io.openorcha.mobile.data.QaScenarioDto(id = "sc1", name = "Pair a phone")
        fun worst(vararg verdicts: String?) = QaScenarioResult(sc, verdicts.map { "c" to it }).worst
        assertEquals("pass", worst("pass", "pass"))
        assertEquals("inconclusive", worst("pass", "new-status"))
        assertEquals("inconclusive", worst("pass", null))
        assertEquals("fail", worst("new-status", "fail"))
        assertEquals("blocked", worst("new-status", "blocked", null))
        assertEquals(QaTally(pass = 1, inconclusive = 1), QaRules.tally(listOf("pass", "new-status")))
    }

    @Test
    fun anItem404AsksAboutQualityBeforeItSaysTheItemWasRemoved() {
        // The readiness answer is not back yet: no claim yet.
        assertEquals(QaNotFoundLanding.Checking, QaLandingWords.notFound(checksQuality = true, readinessMissing = null))
        // Quality itself is missing: an older Orcha on the laptop.
        assertEquals(QaNotFoundLanding.UpdateOrcha, QaLandingWords.notFound(checksQuality = true, readinessMissing = true))
        // Quality answers: only the item is gone.
        assertEquals(QaNotFoundLanding.Removed, QaLandingWords.notFound(checksQuality = true, readinessMissing = false))
        // Another Quality read already answered: no question, the item is gone.
        assertEquals(QaNotFoundLanding.Removed, QaLandingWords.notFound(checksQuality = false, readinessMissing = null))
    }

    @Test
    fun anOlderLaptopHidesTheChipsAndThenThePillRow() {
        // The section loads or fails another way: the pill row and the chips stay.
        assertEquals(QaChrome(pills = true, chips = true), QaChrome.of(sectionNotFound = false, qualityMissing = null))
        assertEquals(QaChrome(pills = true, chips = true), QaChrome.of(sectionNotFound = false, qualityMissing = true))
        // The section answers 404, the readiness answer is still out: the chips go, the pill row stays.
        assertEquals(QaChrome(pills = true, chips = false), QaChrome.of(sectionNotFound = true, qualityMissing = null))
        // Only this section's route is missing: another section can load, so the pill row stays.
        assertEquals(QaChrome(pills = true, chips = false), QaChrome.of(sectionNotFound = true, qualityMissing = false))
        // Quality itself is missing: the update message alone.
        assertEquals(QaChrome(pills = false, chips = false), QaChrome.of(sectionNotFound = true, qualityMissing = true))
    }

    @Test
    fun landingWordsNameTheItemAndTheProject() {
        assertEquals("This run opens when your laptop is back.", QaLandingWords.offlineMessage("This run"))
        assertEquals("This item opens when your laptop is back.", QaLandingWords.offlineMessage(null))
        assertEquals("Your sign-in for Acme app ended.", QaLandingWords.signInMessage("Acme app"))
        assertEquals("Your sign-in for this project ended.", QaLandingWords.signInMessage(" "))
        assertEquals("This item is no longer available", QaLandingWords.GONE_TITLE)
        assertEquals("Update Embodent on your laptop", QaLandingWords.UPDATE_TITLE)
    }

    @Test
    fun aHeldListBelongsToTheServerChipsItWasLoadedWith() {
        val f = QaFilters()
        assertEquals(listOf(null, null, null), f.serverQuery(QaSection.Runs))
        assertEquals(listOf("ios", "running", "check"), f.copy(runsPlatform = "ios", runsStatus = "running", runsKind = "check").serverQuery(QaSection.Runs))
        assertEquals(listOf(null, "draft"), f.serverQuery(QaSection.Drafts))
        // The Findings and Requests chips filter on the phone: the same held list serves every chip.
        assertEquals(f.serverQuery(QaSection.Findings), f.copy(findingsSeverity = "high").serverQuery(QaSection.Findings))
        assertEquals(f.serverQuery(QaSection.Requests), f.copy(requests = QaRequestChip.Open).serverQuery(QaSection.Requests))

        // A list name changes with its section and with each of its own chips, not with another section's.
        val keys = listOf(
            f.listKey(QaSection.Runs), f.listKey(QaSection.Findings), f.listKey(QaSection.Drafts), f.listKey(QaSection.Requests),
            f.copy(runsKind = "check").listKey(QaSection.Runs), f.copy(findingsSeverity = "high").listKey(QaSection.Findings),
            f.copy(draftsStatus = "validated").listKey(QaSection.Drafts), f.copy(requests = QaRequestChip.Open).listKey(QaSection.Requests),
        )
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(f.listKey(QaSection.Runs), f.copy(findingsSeverity = "high", section = QaSection.Findings).listKey(QaSection.Runs))
    }

    @Test
    fun aResourceWithoutItsValueKeepsItsLoadState() {
        val held = QaResource(value = listOf("a"), loadedAtMs = 5L, error = QaLoadError.Offline, loading = true)
        val shown = held.withoutValue()
        assertEquals(null, shown.value)
        assertEquals(null, shown.loadedAtMs)
        assertEquals(QaLoadError.Offline, shown.error)
        assertEquals(true, shown.loading)
    }
}
