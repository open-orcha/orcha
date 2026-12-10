package io.openorcha.mobile.ui

import io.openorcha.mobile.data.QaOverviewDto
import io.openorcha.mobile.data.QaOverviewPlatformDto
import io.openorcha.mobile.data.QaScenarioCountsDto
import io.openorcha.mobile.domain.QaScroll
import io.openorcha.mobile.domain.QaSection
import io.openorcha.mobile.data.QaReadinessDto
import io.openorcha.mobile.data.QaReads
import io.openorcha.mobile.data.QaRequestDto
import io.openorcha.mobile.data.QaRunDto
import io.openorcha.mobile.data.QaScenarioDto
import io.openorcha.mobile.data.QaSessionDto
import io.openorcha.mobile.data.QaTargetDto
import io.openorcha.mobile.data.QaTaskDto
import io.openorcha.mobile.data.QaTriageDto
import io.openorcha.mobile.domain.QaLoadError
import io.openorcha.mobile.domain.QaRequestChip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Quality state holder against a fake server: which calls go out, and what stays after a failure. */
class QualityControllerTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val cid = "c-1"

    private class Fake : QaReads {
        val calls = mutableListOf<String>()
        var available = true
        var overview = QaOverviewDto(platforms = mapOf("ios" to QaOverviewPlatformDto(scenarios = QaScenarioCountsDto(draft = 0), openFindings = 0)))
        var targets: List<QaTargetDto> = emptyList()
        var sessions: (status: String?, limit: Int?) -> List<QaSessionDto> = { _, _ -> emptyList() }
        var requests: List<QaRequestDto> = emptyList()
        var fail: Throwable? = null

        /** When set, each sessions call waits for the next gate, so a test decides which answer lands first. */
        var sessionGates: ArrayDeque<kotlinx.coroutines.CompletableDeferred<List<QaSessionDto>>>? = null

        private fun <T> answer(call: String, value: () -> T): T {
            calls += call
            fail?.let { throw it }
            return value()
        }

        override suspend fun readiness(cid: String) = answer("readiness") { QaReadinessDto(available = available) }
        override suspend fun overview(cid: String) = answer("overview") { overview }
        override suspend fun targets(cid: String) = answer("targets") { targets }
        override suspend fun triage(cid: String) = answer("triage") { QaTriageDto() }
        override suspend fun sessions(cid: String, kind: String?, status: String?, platform: String?, limit: Int?): List<QaSessionDto> {
            val call = "sessions kind=$kind status=$status platform=$platform limit=$limit"
            sessionGates?.removeFirstOrNull()?.let { gate ->
                calls += call
                return gate.await()
            }
            return answer(call) { sessions(status, limit) }
        }
        override suspend fun scenarios(cid: String, status: String?, platform: String?) =
            answer("scenarios status=$status platform=$platform") { emptyList<QaScenarioDto>() }
        override suspend fun requests(cid: String, status: String?, limit: Int?) = answer("requests status=$status limit=$limit") { requests }
        override suspend fun session(sid: String) = answer("session $sid") { QaSessionDto(id = sid) }
        override suspend fun run(sid: String) = answer("run $sid") { QaRunDto() }
        override suspend fun scenario(scid: String) = answer("scenario $scid") { QaScenarioDto(id = scid) }
        override suspend fun request(rid: String) = answer("request $rid") { QaRequestDto(id = rid) }
        override suspend fun taskQa(tid: String) = answer("taskQa $tid") { QaTaskDto() }
        var frameSize = 0
        override suspend fun frame(fid: String) = answer("frame $fid") { ByteArray(frameSize) }
    }

    private fun run(id: String, status: String, startedAt: String) = QaSessionDto(id = id, kind = "explore", status = status, startedAt = startedAt)

    @Test
    fun homeLoadAsksReadinessThenThreeCallsAndCounts() = runTest {
        val fake = Fake()
        fake.overview = json.decodeFromString(
            """{"platforms":{"web":{"scenarios":{"draft":1},"open_findings":2},"ios":{"scenarios":{"draft":2},"open_findings":1},"android":{"scenarios":{"draft":0},"open_findings":0}}}""",
        )
        fake.sessions = { _, _ -> listOf(run("a", "running", "2026-12-10T10:00:00+00:00"), run("b", "running", "2026-12-10T09:00:00+00:00")) }
        fake.requests = listOf(
            QaRequestDto(id = "r-new", status = "requested", createdAt = "2026-12-10T11:00:00+00:00"),
            QaRequestDto(id = "r-old", status = "requested", createdAt = "2026-12-10T08:00:00+00:00"),
            QaRequestDto(id = "r-approved", status = "requested", approvedByAgentId = "agent-1"),
            QaRequestDto(id = "r-workflow", status = "requested", sourceWorkflowId = "wf-1"),
        )
        val c = QualityController(fake, now = { 1_000L })
        c.loadHome(cid)

        assertEquals("readiness", fake.calls.first())
        assertEquals(
            setOf("overview", "sessions kind=null status=running platform=null limit=10", "requests status=requested limit=200"),
            fake.calls.drop(1).toSet(),
        )
        val home = c.state(cid).home
        assertEquals(1_000L, home.loadedAtMs)
        val data = home.value!!
        assertTrue(data.available)
        assertEquals(2, data.runningCount)
        assertEquals(3, data.draftCount)
        assertEquals(listOf("ios", "web"), data.draftPlatforms)
        assertEquals(3, data.openFindingCount)
        assertEquals(listOf("r-old", "r-new"), data.waitingRequests.map { it.id })
        assertEquals(3, data.waitingCount) // two time limits and one drafts row
    }

    @Test
    fun homeWithoutQaSendsOnlyReadiness() = runTest {
        val fake = Fake().apply { available = false }
        val c = QualityController(fake)
        c.loadHome(cid)
        assertEquals(listOf("readiness"), fake.calls)
        assertFalse(c.state(cid).home.value!!.available)
    }

    @Test
    fun failedLoadKeepsTheLastRowsAndTheirAge() = runTest {
        val fake = Fake()
        fake.sessions = { _, _ -> listOf(run("a", "done", "2026-12-10T10:00:00+00:00")) }
        var clock = 5_000L
        val c = QualityController(fake, now = { clock })
        c.loadRuns(cid)
        clock = 9_000L
        fake.fail = IOException("no route to host")
        c.loadRuns(cid)

        val runs = c.state(cid).runs
        assertEquals(listOf("a"), runs.value!!.map { it.id })
        assertEquals(5_000L, runs.loadedAtMs)
        assertEquals(QaLoadError.Offline, runs.error)
        assertTrue(runs.isOffline)
        assertFalse(runs.loading)
    }

    @Test
    fun cancelledLoadIsNotAnError() = runTest {
        val fake = Fake().apply { fail = CancellationException("screen left") }
        val c = QualityController(fake)
        assertFailsWith<CancellationException> { c.loadFindings(cid) }
        val findings = c.state(cid).findings
        assertNull(findings.error)
        assertFalse(findings.loading)
    }

    @Test
    fun runsPagingAsksFiftyThenOneHundredThenTwoHundred() = runTest {
        val fake = Fake()
        fake.sessions = { _, limit -> List(minOf(limit ?: 50, 130)) { run("s-$it", "done", "2026-12-10T10:00:00+00:00") } }
        val c = QualityController(fake)
        c.setFilters(cid) { it.copy(runsPlatform = "ios", runsKind = "check") }
        c.loadRuns(cid)
        c.loadMoreRuns(cid) // 50 rows at limit 50: more may exist
        c.loadMoreRuns(cid) // 100 rows at limit 100: more may exist
        c.loadMoreRuns(cid) // 130 rows at limit 200: the list has ended
        assertEquals(
            listOf(50, 100, 200).map { "sessions kind=check status=null platform=ios limit=$it" },
            fake.calls,
        )
        assertEquals(130, c.state(cid).runs.value!!.size)
        c.reloadRuns(cid)
        assertEquals(50, c.state(cid).runsLimit)
    }

    @Test
    fun pollSendsNothingWithoutARunningRow() = runTest {
        val fake = Fake()
        fake.sessions = { _, _ -> listOf(run("a", "done", "2026-12-10T10:00:00+00:00")) }
        val c = QualityController(fake)
        c.pollRunningRuns(cid) // nothing loaded yet
        c.loadRuns(cid)
        c.pollRunningRuns(cid)
        assertEquals(1, fake.calls.size)
    }

    @Test
    fun aFailedPollKeepsTheRowsAndTheirAgeAndRecordsWhy() = runTest {
        val fake = Fake()
        fake.sessions = { _, _ -> listOf(run("a", "running", "2026-12-10T10:00:00+00:00")) }
        val c = QualityController(fake)
        c.loadRuns(cid)
        val loadedAt = c.state(cid).runs.loadedAtMs

        // The laptop went away: the rows and their age stay, and the list knows it is stale.
        fake.fail = IOException("no route")
        c.pollRunningRuns(cid)
        assertEquals(listOf("a"), c.state(cid).runs.value!!.map { it.id })
        assertEquals(loadedAt, c.state(cid).runs.loadedAtMs)
        assertEquals(QaLoadError.Offline, c.state(cid).runs.error)
        assertTrue(c.state(cid).runs.isOffline)

        // A real cancel is no failure: it passes on and records nothing new.
        fake.fail = CancellationException("left the screen")
        assertFailsWith<CancellationException> { c.pollRunningRuns(cid) }
        assertEquals(QaLoadError.Offline, c.state(cid).runs.error)

        // The laptop is back: the next poll clears the stale state.
        fake.fail = null
        c.pollRunningRuns(cid)
        assertNull(c.state(cid).runs.error)
        assertEquals(listOf("a"), c.state(cid).runs.value!!.map { it.id })
    }

    @Test
    fun pollMergesRunningRunsAndReloadsOnceWhenOneLeaves() = runTest {
        val fake = Fake()
        fake.sessions = { _, _ -> listOf(run("a", "running", "2026-12-10T10:00:00+00:00"), run("z", "done", "2026-12-10T08:00:00+00:00")) }
        val c = QualityController(fake)
        c.setFilters(cid) { it.copy(runsPlatform = "android") }
        c.loadRuns(cid)

        // A new run started: the poll asks for running runs only, with no limit, and merges.
        fake.sessions = { _, _ -> listOf(run("a", "running", "2026-12-10T10:00:00+00:00"), run("b", "running", "2026-12-10T11:00:00+00:00")) }
        c.pollRunningRuns(cid)
        assertEquals("sessions kind=null status=running platform=android limit=null", fake.calls.last())
        assertEquals(listOf("b", "a", "z"), c.state(cid).runs.value!!.map { it.id })
        assertEquals(2, fake.calls.size)

        // Both runs left the answer: one list re-load with the list's own filters and limit.
        fake.sessions = { status, _ -> if (status == "running") emptyList() else listOf(run("b", "done", "2026-12-10T11:00:00+00:00"), run("a", "failed", "2026-12-10T10:00:00+00:00")) }
        c.pollRunningRuns(cid)
        assertEquals(
            listOf("sessions kind=null status=running platform=android limit=null", "sessions kind=null status=null platform=android limit=50"),
            fake.calls.takeLast(2),
        )
        assertEquals(listOf("done", "failed"), c.state(cid).runs.value!!.map { it.status })

        // No Running row is left: the next tick sends nothing.
        c.pollRunningRuns(cid)
        assertEquals(4, fake.calls.size)
    }

    @Test
    fun anAnswerOfAnOlderLoadIsDropped() = runTest {
        val fake = Fake()
        val old = kotlinx.coroutines.CompletableDeferred<List<QaSessionDto>>()
        val new = kotlinx.coroutines.CompletableDeferred<List<QaSessionDto>>()
        fake.sessionGates = ArrayDeque(listOf(old, new))
        val c = QualityController(fake)
        val first = launch { c.loadRuns(cid) }
        testScheduler.runCurrent()
        c.setFilters(cid) { it.copy(runsPlatform = "ios") } // the chip changed while the first load was out
        val second = launch { c.reloadRuns(cid) }
        testScheduler.runCurrent()
        new.complete(listOf(run("ios-run", "done", "2026-12-10T10:00:00+00:00")))
        testScheduler.runCurrent()
        old.complete(listOf(run("any-run", "done", "2026-12-10T09:00:00+00:00")))
        testScheduler.runCurrent()
        first.join()
        second.join()
        assertEquals(listOf("ios-run"), c.state(cid).runs.value!!.map { it.id })
        assertFalse(c.state(cid).runs.loading)
    }

    @Test
    fun aPollAnswerForAnOlderListIsDropped() = runTest {
        val fake = Fake()
        fake.sessions = { _, _ -> listOf(run("a", "running", "2026-12-10T10:00:00+00:00")) }
        val c = QualityController(fake)
        c.loadRuns(cid)
        val pollAnswer = kotlinx.coroutines.CompletableDeferred<List<QaSessionDto>>()
        fake.sessionGates = ArrayDeque(listOf(pollAnswer))
        val poll = launch { c.pollRunningRuns(cid) }
        testScheduler.runCurrent()
        c.setFilters(cid) { it.copy(runsKind = "check") } // the chip changed while the poll was out
        pollAnswer.complete(listOf(run("b", "running", "2026-12-10T11:00:00+00:00")))
        testScheduler.runCurrent()
        poll.join()
        // The held rows did not take the late answer, and they are not given out under the new chip.
        assertEquals(listOf("a"), c.state(cid).runsHeld.value!!.map { it.id })
        assertNull(c.state(cid).runs.value)
    }

    @Test
    fun requestsListSendsNoStatusAndPagesTheUnfilteredAnswer() = runTest {
        val fake = Fake()
        fake.requests = List(50) { QaRequestDto(id = "r-$it", status = "passed") }
        val c = QualityController(fake)
        c.setFilters(cid) { it.copy(requests = QaRequestChip.Open) }
        c.loadRequests(cid)
        c.loadMoreRequests(cid)
        assertEquals(listOf("requests status=null limit=50", "requests status=null limit=100"), fake.calls)
    }

    @Test
    fun draftsCallCarriesTheChips() = runTest {
        val fake = Fake()
        val c = QualityController(fake)
        c.setFilters(cid) { it.copy(draftsPlatform = "web") }
        c.loadDrafts(cid)
        assertEquals(listOf("scenarios status=draft platform=web"), fake.calls)
    }

    @Test
    fun platformChipsComeFromTheTargetsInOneOrder() = runTest {
        val fake = Fake()
        fake.targets = listOf(QaTargetDto(platform = "web"), QaTargetDto(platform = "ios"), QaTargetDto(platform = "web"), QaTargetDto(platform = ""))
        val c = QualityController(fake)
        c.loadPlatforms(cid)
        assertEquals(listOf("ios", "web"), c.state(cid).platforms)
        fake.fail = IOException("offline")
        c.loadPlatforms(cid)
        assertEquals(listOf("ios", "web"), c.state(cid).platforms)
    }

    @Test
    fun detailsAreKeptPerIdAndPerProject() = runTest {
        val fake = Fake()
        val c = QualityController(fake, now = { 7L })
        c.loadSession(cid, "s-1")
        c.loadRequest("c-2", "r-1")
        assertEquals("s-1", c.state(cid).sessions.getValue("s-1").value!!.id)
        assertTrue(c.state(cid).requestDetails.isEmpty())
        assertEquals("r-1", c.state("c-2").requestDetails.getValue("r-1").value!!.id)
        fake.fail = IOException("offline")
        c.loadSession(cid, "s-1")
        val kept = c.state(cid).sessions.getValue("s-1")
        assertEquals("s-1", kept.value!!.id)
        assertEquals(QaLoadError.Offline, kept.error)
    }

    @Test
    fun loadErrorsAreSorted() {
        assertEquals(QaLoadError.Offline, QualityController.classify(IOException("x")))
        assertNull(QualityController.classify(CancellationException("x")))
        // A request that ran out of time is a failure to show and retry, not a cancel.
        val timeout = runCatching {
            kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(1) { kotlinx.coroutines.delay(5_000) } }
        }.exceptionOrNull()
        assertTrue(timeout is kotlinx.coroutines.TimeoutCancellationException)
        assertEquals(QaLoadError.Offline, QualityController.classify(timeout!!))
        assertEquals(QaLoadError.Failed("bad row"), QualityController.classify(IllegalStateException("bad row")))
    }

    @Test
    fun aPictureIsAskedForOneTimeAndThenComesFromMemory() = runTest {
        val fake = Fake().apply { frameSize = 10 }
        val frames = QualityController(fake).frames
        assertEquals(null, frames.cached("f-1"))
        val first = frames.bytes("f-1")
        val second = frames.bytes("f-1")
        assertTrue(first === second)
        assertEquals(listOf("frame f-1"), fake.calls)
        // A picture opened before still shows when the laptop cannot be reached.
        fake.fail = java.io.IOException("no route")
        assertTrue(frames.bytes("f-1") === first)
    }

    @Test
    fun aPictureThatFailedIsNotKeptAndIsAskedForAgain() = runTest {
        val fake = Fake().apply { frameSize = 10; fail = java.io.IOException("no route") }
        val frames = QaFrameStore(fake)
        assertTrue(runCatching { frames.bytes("f-1") }.isFailure)
        assertEquals(null, frames.cached("f-1"))
        fake.fail = null
        assertEquals(10, frames.bytes("f-1").size)
        assertEquals(listOf("frame f-1", "frame f-1"), fake.calls)
    }

    @Test
    fun theLeastRecentlyUsedPicturesLeaveWhenTheStoreIsFull() = runTest {
        val fake = Fake().apply { frameSize = 10 }
        val frames = QaFrameStore(fake, maxBytes = 25)
        frames.bytes("a")
        frames.bytes("b")
        frames.bytes("a") // "a" is used again, so "b" is the oldest
        frames.bytes("c")
        assertEquals(null, frames.cached("b"))
        assertTrue(frames.cached("a") != null && frames.cached("c") != null)
        // One picture larger than the store is still returned and held alone.
        fake.frameSize = 40
        assertEquals(40, frames.bytes("big").size)
        assertTrue(frames.cached("big") != null)
        assertEquals(null, frames.cached("a"))
    }

    @Test
    fun thePageLimitMovesOnlyWhenTheLargerAnswerLands() = runTest {
        val fake = Fake()
        fake.sessions = { _, limit -> List(limit ?: 0) { QaSessionDto(id = "s$it") } }
        fake.requests = List(50) { QaRequestDto(id = "r$it") }
        val c = QualityController(fake)
        c.loadRuns(cid)
        c.loadRequests(cid)
        assertEquals(listOf(50, 50), listOf(c.state(cid).runsLimit, c.state(cid).requestsLimit))

        // "Load more" fails (the laptop went away): the 50 held rows still fill the limit, so
        // the pill shows no number and the end-of-list row stays.
        fake.fail = IOException("no route")
        c.loadMoreRuns(cid)
        c.loadMoreRequests(cid)
        val s = c.state(cid)
        assertEquals(listOf(50, 50), listOf(s.runsLimit, s.requestsLimit))
        assertEquals(listOf(50, 50), listOf(s.runs.value!!.size, s.requests.value!!.size))
        assertEquals(QaLoadError.Offline, s.runs.error)
        assertNull(io.openorcha.mobile.domain.QaRules.pillCount(50, s.runs.value!!.size, s.runsLimit))
        assertEquals(100, io.openorcha.mobile.domain.QaPaging.nextLimit(s.runsLimit, s.runs.value!!.size))
        assertEquals(100, io.openorcha.mobile.domain.QaPaging.nextLimit(s.requestsLimit, s.requests.value!!.size))

        // The laptop is back: the larger answer lands and the limit moves with it.
        fake.fail = null
        c.loadMoreRuns(cid)
        assertEquals(100, c.state(cid).runsLimit)
        assertEquals(100, c.state(cid).runs.value!!.size)
        assertTrue(fake.calls.last().endsWith("limit=100"))
    }

    @Test
    fun aMissingHomeCountFailsTheCardLoadAndNeverReadsAsZero() = runTest {
        val fake = Fake()
        // The first answer is whole: 2 drafts, 1 open finding.
        fake.overview = json.decodeFromString("""{"platforms":{"android":{"scenarios":{"draft":2},"open_findings":1}}}""")
        var clock = 1_000L
        val c = QualityController(fake, now = { clock })
        c.loadHome(cid)
        assertEquals(2, c.state(cid).home.value!!.draftCount)

        // Then answers that decode but lack a count: no counts at all, no open-findings count,
        // a platform entry that cannot be read, and no platform at all.
        listOf(
            """{"platforms":{"android":{}}}""",
            """{"platforms":{"android":{"scenarios":{"draft":0}}}}""",
            """{"platforms":{"android":{"scenarios":{"draft":0},"open_findings":0},"ios":"not an object"}}""",
            """{"platforms":{}}""",
        ).forEach { answer ->
            clock += 1_000L
            fake.overview = json.decodeFromString(answer)
            c.loadHome(cid)
            val home = c.state(cid).home
            assertTrue(home.error is QaLoadError.Failed, answer)
            // The last good numbers and their age stay; nothing became zero.
            assertEquals(2, home.value!!.draftCount, answer)
            assertEquals(1, home.value!!.openFindingCount, answer)
            assertFalse(home.value!!.isQuiet, answer)
            assertEquals(1_000L, home.loadedAtMs, answer)
        }

        // With nothing loaded before, the card has no numbers at all (the error card), not zeros.
        val fresh = QualityController(Fake().apply { overview = json.decodeFromString("""{"platforms":{"android":{}}}""") })
        fresh.loadHome(cid)
        assertNull(fresh.state(cid).home.value)
        assertTrue(fresh.state(cid).home.error is QaLoadError.Failed)
    }

    @Test
    fun rowsLoadedUnderOtherChipsAreNotShownUnderANewFilter() = runTest {
        val fake = Fake()
        fake.sessions = { _, _ -> listOf(run("android-1", "running", "2026-12-10T10:00:00+00:00")) }
        val c = QualityController(fake, now = { 5_000L })
        c.setFilters(cid) { it.copy(runsPlatform = "android") }
        c.loadRuns(cid)
        assertEquals(listOf("android-1"), c.state(cid).runs.value!!.map { it.id })

        // The person picks iOS and the new load fails: the Android rows must not show as iOS rows.
        c.setFilters(cid) { it.copy(runsPlatform = "ios") }
        assertNull(c.state(cid).runs.value) // not even before the new load answers
        fake.fail = IOException("no route to host")
        c.loadRuns(cid)
        val shown = c.state(cid).runs
        assertNull(shown.value)
        assertNull(shown.loadedAtMs)
        assertEquals(QaLoadError.Offline, shown.error)
        // No poll goes out for rows that are not on screen.
        fake.calls.clear()
        fake.fail = null
        c.pollRunningRuns(cid)
        assertEquals(emptyList(), fake.calls)

        // Back on Android while the laptop is still away: the held Android rows show again, with their age.
        fake.fail = IOException("no route to host")
        c.setFilters(cid) { it.copy(runsPlatform = "android") }
        c.loadRuns(cid)
        val back = c.state(cid).runs
        assertEquals(listOf("android-1"), back.value!!.map { it.id })
        assertEquals(5_000L, back.loadedAtMs)
        assertTrue(back.isOffline)

        // A chip that the phone filters by (Findings, Requests) or another section's chip changes nothing here.
        c.setFilters(cid) { it.copy(findingsSeverity = "high", section = QaSection.Findings) }
        assertEquals(listOf("android-1"), c.state(cid).runs.value!!.map { it.id })
    }

    @Test
    fun draftsLoadedUnderOtherChipsAreNotShownUnderANewFilter() = runTest {
        val fake = Fake()
        val c = QualityController(fake)
        c.loadDrafts(cid)
        assertEquals(emptyList(), c.state(cid).drafts.value)

        fake.fail = IOException("no route to host")
        c.setFilters(cid) { it.copy(draftsStatus = "validated") }
        c.loadDrafts(cid)
        assertNull(c.state(cid).drafts.value)
        assertEquals(QaLoadError.Offline, c.state(cid).drafts.error)

        fake.fail = null
        c.loadDrafts(cid)
        assertEquals(emptyList(), c.state(cid).drafts.value)
        assertNull(c.state(cid).drafts.error)
    }

    @Test
    fun theListPlaceIsKeptPerProjectAndPerList() {
        val c = QualityController(Fake())
        val f = c.state(cid).filters
        val runs = f.listKey(QaSection.Runs)
        assertEquals(QaScroll(0, 0), c.scroll(cid, runs))

        c.saveScroll(cid, runs, QaScroll(index = 30, offset = 12))
        assertEquals(QaScroll(30, 12), c.scroll(cid, runs))
        // Another section, the same section under other chips, and another project start at the top.
        assertEquals(QaScroll(), c.scroll(cid, f.listKey(QaSection.Findings)))
        assertEquals(QaScroll(), c.scroll(cid, f.copy(runsPlatform = "ios").listKey(QaSection.Runs)))
        assertEquals(QaScroll(), c.scroll("c-2", runs))
        // Loading the list again (Back re-loads it) does not move the saved place.
        assertEquals(QaScroll(30, 12), c.scroll(cid, c.state(cid).filters.listKey(QaSection.Runs)))
    }
}
