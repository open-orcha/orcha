package io.openorcha.mobile.ui

import io.ktor.client.plugins.ResponseException
import io.openorcha.mobile.data.QaIncompleteAnswer
import io.openorcha.mobile.data.QaReads
import io.openorcha.mobile.data.QaRequestDto
import io.openorcha.mobile.data.QaRunDto
import io.openorcha.mobile.data.QaScenarioDto
import io.openorcha.mobile.data.QaSessionDto
import io.openorcha.mobile.data.QaTaskDto
import io.openorcha.mobile.data.QaTriageDto
import io.openorcha.mobile.data.isAuthRequired
import io.openorcha.mobile.domain.QaFilters
import io.openorcha.mobile.domain.QaHomeData
import io.openorcha.mobile.domain.QaLoadError
import io.openorcha.mobile.domain.QaPaging
import io.openorcha.mobile.domain.QaResource
import io.openorcha.mobile.domain.QaRules
import io.openorcha.mobile.domain.QaRunsPoll
import io.openorcha.mobile.domain.QaScroll
import io.openorcha.mobile.domain.QaSection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException

/** Everything Quality holds for one project. Kept in memory while the app is open. */
data class QaProjectState(
    val filters: QaFilters = QaFilters(),
    val home: QaResource<QaHomeData> = QaResource(),
    /** Platforms of the project's QA targets, in the order iOS, Android, Web: the Platform chips. */
    val platforms: List<String> = emptyList(),
    /** The Runs rows as last loaded, under the chips in [runsQuery]. Screens read [runs]. */
    val runsHeld: QaResource<List<QaSessionDto>> = QaResource(),
    /** The server chips the held Runs rows were loaded with; null before the first answer. */
    val runsQuery: List<String?>? = null,
    val runsLimit: Int = QaPaging.FIRST,
    val findings: QaResource<QaTriageDto> = QaResource(),
    /** The Drafts rows as last loaded, under the chips in [draftsQuery]. Screens read [drafts]. */
    val draftsHeld: QaResource<List<QaScenarioDto>> = QaResource(),
    /** The server chips the held Drafts rows were loaded with; null before the first answer. */
    val draftsQuery: List<String?>? = null,
    val requests: QaResource<List<QaRequestDto>> = QaResource(),
    val requestsLimit: Int = QaPaging.FIRST,
    val sessions: Map<String, QaResource<QaSessionDto>> = emptyMap(),
    val sessionRuns: Map<String, QaResource<QaRunDto>> = emptyMap(),
    val scenarios: Map<String, QaResource<QaScenarioDto>> = emptyMap(),
    val requestDetails: Map<String, QaResource<QaRequestDto>> = emptyMap(),
    val taskQa: Map<String, QaResource<QaTaskDto>> = emptyMap(),
) {
    /**
     * The Runs list under the current chips: what the screen draws, counts and polls. Rows that
     * were loaded under other chips stay held (they show again when the chips go back and the
     * laptop is still away), but they are never given out under the current chips: a kept row
     * must not change its meaning.
     */
    val runs: QaResource<List<QaSessionDto>>
        get() = if (runsHeld.value == null || runsQuery == filters.serverQuery(QaSection.Runs)) runsHeld else runsHeld.withoutValue()

    /** The Drafts list under the current chips; the same rule as [runs]. */
    val drafts: QaResource<List<QaScenarioDto>>
        get() = if (draftsHeld.value == null || draftsQuery == filters.serverQuery(QaSection.Drafts)) draftsHeld else draftsHeld.withoutValue()
}

/**
 * Quality's read state, per project. Every load is a suspend function that the screen on
 * view calls from its own effect, so a load runs only while a Quality screen, the Home card
 * or the task page's Quality section is on screen, and it stops when that screen leaves.
 * Nothing here joins the app's main poll. A failed load keeps the last value and its age.
 */
class QualityController(
    private val reads: QaReads,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** The screenshot files, by frame id. A picture loads only when a tile or the viewer shows it. */
    val frames = QaFrameStore(reads)

    private val _projects = MutableStateFlow<Map<String, QaProjectState>>(emptyMap())
    val projects: StateFlow<Map<String, QaProjectState>> = _projects

    fun state(cid: String): QaProjectState = _projects.value[cid] ?: QaProjectState()

    private fun update(cid: String, change: (QaProjectState) -> QaProjectState) {
        _projects.update { all -> all + (cid to change(all[cid] ?: QaProjectState())) }
    }

    fun setFilters(cid: String, change: (QaFilters) -> QaFilters) = update(cid) {
        val old = it.filters
        val next = change(old)
        // A Runs chip is a server filter: the list starts again at its first page.
        val runsChanged = next.serverQuery(QaSection.Runs) != old.serverQuery(QaSection.Runs)
        it.copy(filters = next, runsLimit = if (runsChanged) QaPaging.FIRST else it.runsLimit)
    }

    /** Where each list stood when its screen left, by project and list (section + chips). Not screen state: reading it draws nothing. */
    private val scrolls = java.util.concurrent.ConcurrentHashMap<String, QaScroll>()

    /** The saved place of the list [listKey] (see QaFilters.listKey); the top when nothing was saved for it. */
    fun scroll(cid: String, listKey: String): QaScroll = scrolls["$cid|$listKey"] ?: QaScroll()

    fun saveScroll(cid: String, listKey: String, at: QaScroll) {
        scrolls["$cid|$listKey"] = at
    }

    /** The newest load per project and resource; an older load that answers late is dropped. */
    private val generations = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private fun generation(cid: String, slot: String): Int = generations["$cid|$slot"] ?: 0

    /**
     * Runs one load into a resource: the old value stays on failure, the time is set on
     * success. Each load of a [slot] takes a new generation; an answer or a failure that comes
     * back after a newer load of the same slot started is dropped (a chip change while the
     * list loads must not show the old chip's rows).
     */
    private suspend fun <T> load(
        cid: String,
        slot: String,
        get: (QaProjectState) -> QaResource<T>,
        set: (QaProjectState, QaResource<T>) -> QaProjectState,
        /** Applied with the new value in one step (a list records the chips it was loaded with). */
        loaded: (QaProjectState) -> QaProjectState = { it },
        fetch: suspend () -> T,
    ) {
        val mine = generations.merge("$cid|$slot", 1, Int::plus) ?: 1
        update(cid) { set(it, get(it).copy(loading = true)) }
        try {
            val value = fetch()
            if (generation(cid, slot) == mine) update(cid) { loaded(set(it, get(it).loaded(value, now()))) }
        } catch (e: Throwable) {
            val error = classify(e)
            if (generation(cid, slot) == mine) {
                update(cid) { set(it, if (error == null) get(it).copy(loading = false) else get(it).failed(error)) }
            }
            if (error == null) throw e
        }
    }

    private suspend fun <T> loadKeyed(
        cid: String,
        slot: String,
        id: String,
        get: (QaProjectState) -> Map<String, QaResource<T>>,
        set: (QaProjectState, Map<String, QaResource<T>>) -> QaProjectState,
        fetch: suspend () -> T,
    ) = load(cid, "$slot:$id", { get(it)[id] ?: QaResource() }, { s, r -> set(s, get(s) + (id to r)) }, fetch = fetch)

    // ── Home card ──────────────────────────────────────────────────────────────

    /** The Home card numbers and the QA rows of Needs you: readiness first, then three calls at once. */
    suspend fun loadHome(cid: String) = load(cid, "home", { it.home }, { s, r -> s.copy(home = r) }) {
        if (!reads.readiness(cid).available) return@load QaHomeData(available = false)
        coroutineScope {
            val overview = async { reads.overview(cid) }
            val running = async { reads.sessions(cid, status = "running", limit = HOME_RUNNING_LIMIT) }
            val requested = async { reads.requests(cid, status = "requested", limit = QaPaging.MAX) }
            val o = overview.await()
            // A missing count is unknown, not zero: the card must not say "All clear" on it.
            // The load fails instead (error card with Try again; the last good numbers stay).
            val drafts = o.draftsToReview ?: throw QaIncompleteAnswer("overview")
            val findings = o.openFindings ?: throw QaIncompleteAnswer("overview")
            QaHomeData(
                available = true,
                runningCount = running.await().size,
                draftCount = drafts,
                draftPlatforms = o.platforms.filter { (it.value.scenarios?.draft ?: 0) > 0 }.keys.sortedBy(::platformRank),
                openFindingCount = findings,
                waitingRequests = QaRules.waitingRequests(requested.await()),
            )
        }
    }

    // ── Sections ───────────────────────────────────────────────────────────────

    /** The Platform chips. A failure keeps the chips of the last load. */
    suspend fun loadPlatforms(cid: String) {
        val targets = try {
            reads.targets(cid)
        } catch (e: Throwable) {
            if (classify(e) == null) throw e
            return
        }
        val list = targets.map { it.platform }.filter { it.isNotBlank() }.distinct().sortedBy(::platformRank)
        update(cid) { it.copy(platforms = list) }
    }

    suspend fun loadRuns(cid: String, limit: Int? = null) {
        val f = state(cid).filters
        val lim = limit ?: state(cid).runsLimit
        val query = f.serverQuery(QaSection.Runs)
        // The limit moves only when its answer lands: while a larger page is out, or after it
        // failed, the held rows still fill the old limit, so they never read as a whole list.
        load(cid, "runs", { it.runsHeld }, { s, r -> s.copy(runsHeld = r) }, loaded = { it.copy(runsQuery = query, runsLimit = lim) }) {
            reads.sessions(cid, kind = f.runsKind, status = f.runsStatus, platform = f.runsPlatform, limit = lim)
        }
    }

    /** The filters changed: start again at the first page. */
    suspend fun reloadRuns(cid: String) = loadRuns(cid, QaPaging.FIRST)

    /** The last row came on screen: ask again with the next larger limit (50, 100, 200). */
    suspend fun loadMoreRuns(cid: String) {
        val s = state(cid)
        if (s.runs.loading) return
        val next = QaPaging.nextLimit(s.runsLimit, s.runs.value?.size ?: 0) ?: return
        loadRuns(cid, next)
    }

    /**
     * One 8-second poll. It asks only for the running runs (same Platform and Kind chips, no
     * limit parameter), merges them by id, and re-loads the list once when a run has left
     * Running. With no Running row in the list it sends nothing.
     */
    suspend fun pollRunningRuns(cid: String) {
        val s = state(cid)
        // Rows held for other chips are not on screen: nothing to poll for.
        val rows = s.runs.value ?: return
        if (!QaRunsPoll.needed(rows)) return
        val f = s.filters
        val asked = generation(cid, "runs")
        val fresh = try {
            reads.sessions(cid, kind = f.runsKind, status = "running", platform = f.runsPlatform)
        } catch (e: Throwable) {
            // A real cancel (the screen went away) passes on.
            val error = classify(e) ?: throw e
            // A failed poll keeps the rows and their age and records why, so the list shows the
            // stale banner (or the sign-in or error state). A failure for an older list is dropped.
            if (generation(cid, "runs") == asked && state(cid).filters == f) update(cid) { it.copy(runsHeld = it.runsHeld.failed(error)) }
            return
        }
        // The list was re-loaded or its chips changed while the poll was out: this answer is for an older list.
        if (generation(cid, "runs") != asked || state(cid).filters != f) return
        val merged = QaRunsPoll.merge(rows, fresh, f.runsStatus)
        if (merged.reload) loadRuns(cid) else update(cid) { it.copy(runsHeld = it.runsHeld.loaded(merged.rows, now())) }
    }

    suspend fun loadFindings(cid: String) = load(cid, "findings", { it.findings }, { s, r -> s.copy(findings = r) }) { reads.triage(cid) }

    suspend fun loadDrafts(cid: String) {
        val f = state(cid).filters
        val query = f.serverQuery(QaSection.Drafts)
        load(cid, "drafts", { it.draftsHeld }, { s, r -> s.copy(draftsHeld = r) }, loaded = { it.copy(draftsQuery = query) }) {
            reads.scenarios(cid, status = f.draftsStatus, platform = f.draftsPlatform)
        }
    }

    /**
     * The Requests list loads newest first with no status parameter (the server matches one
     * status exactly); the chip filters on the phone, as the web does.
     */
    suspend fun loadRequests(cid: String, limit: Int? = null) {
        val lim = limit ?: state(cid).requestsLimit
        // As for Runs: the limit moves only when its answer lands.
        load(cid, "requests", { it.requests }, { s, r -> s.copy(requests = r) }, loaded = { it.copy(requestsLimit = lim) }) { reads.requests(cid, limit = lim) }
    }

    suspend fun loadMoreRequests(cid: String) {
        val s = state(cid)
        if (s.requests.loading) return
        val next = QaPaging.nextLimit(s.requestsLimit, s.requests.value?.size ?: 0) ?: return
        loadRequests(cid, next)
    }

    suspend fun loadSection(section: QaSection, cid: String) = when (section) {
        QaSection.Runs -> loadRuns(cid)
        QaSection.Findings -> loadFindings(cid)
        QaSection.Drafts -> loadDrafts(cid)
        QaSection.Requests -> loadRequests(cid)
    }

    // ── Details (kept by id, so an offline screen keeps the last data) ─────────

    suspend fun loadSession(cid: String, sid: String) =
        loadKeyed(cid, "session", sid, { it.sessions }, { s, m -> s.copy(sessions = m) }) { reads.session(sid) }

    suspend fun loadSessionRun(cid: String, sid: String) =
        loadKeyed(cid, "run", sid, { it.sessionRuns }, { s, m -> s.copy(sessionRuns = m) }) { reads.run(sid) }

    suspend fun loadScenario(cid: String, scid: String) =
        loadKeyed(cid, "scenario", scid, { it.scenarios }, { s, m -> s.copy(scenarios = m) }) { reads.scenario(scid) }

    suspend fun loadRequest(cid: String, rid: String) =
        loadKeyed(cid, "request", rid, { it.requestDetails }, { s, m -> s.copy(requestDetails = m) }) { reads.request(rid) }

    suspend fun loadTaskQa(cid: String, tid: String) =
        loadKeyed(cid, "taskQa", tid, { it.taskQa }, { s, m -> s.copy(taskQa = m) }) { reads.taskQa(tid) }

    /**
     * A 404 on an item: ask readiness once. A 404 there too means an older Orcha on the laptop
     * ("Update Orcha on your laptop"); any other answer means the item is gone.
     */
    suspend fun olderLaptop(cid: String): Boolean = try {
        reads.readiness(cid)
        false
    } catch (e: Throwable) {
        when (classify(e)) {
            null -> throw e
            QaLoadError.NotFound -> true
            else -> false
        }
    }

    companion object {
        /** The Home card asks for at most this many running runs. */
        const val HOME_RUNNING_LIMIT = 10

        fun platformRank(platform: String): Int = listOf("ios", "android", "web").indexOf(platform.lowercase()).let { if (it < 0) 3 else it }

        /**
         * Why a load failed; null when the screen left and the load was cancelled (not an
         * error: the caller re-throws it). A call that ran past its time limit counts as
         * "cannot reach the laptop".
         */
        fun classify(e: Throwable): QaLoadError? = when {
            e is TimeoutCancellationException -> QaLoadError.Offline
            e is CancellationException -> null
            isAuthRequired(e) -> QaLoadError.SignIn
            e is ResponseException -> if (e.response.status.value == 404) QaLoadError.NotFound else QaLoadError.Failed("HTTP ${e.response.status.value}")
            e is IOException -> QaLoadError.Offline
            else -> QaLoadError.Failed(e.message ?: e::class.java.simpleName)
        }
    }
}
