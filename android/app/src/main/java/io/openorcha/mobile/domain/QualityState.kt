package io.openorcha.mobile.domain

/* Pure Quality state (unit-tested): the section and filter choice that survives leaving the
   Quality screen (kept in memory per project), one loaded thing with its age and its last
   error, the Home card numbers, and where each Home count row lands. Same rules as iOS. */

import io.openorcha.mobile.data.QaRequestDto

/** Filters of each section. A null chip means "All". */
data class QaFilters(
    val section: QaSection = QaSection.Runs,
    val runsPlatform: String? = null,
    val runsStatus: String? = null,
    val runsKind: String? = null,
    val findingsStatus: String? = null,
    val findingsPlatform: String? = null,
    val findingsSeverity: String? = null,
    val draftsPlatform: String? = null,
    val draftsStatus: String = "draft",
    val requests: QaRequestChip = QaRequestChip.All,
) {
    /**
     * The chips the server is asked with for [section]. The Findings and Requests chips filter
     * on the phone. A held list belongs to the query it was loaded with.
     */
    fun serverQuery(section: QaSection): List<String?> = when (section) {
        QaSection.Runs -> listOf(runsPlatform, runsStatus, runsKind)
        QaSection.Drafts -> listOf(draftsPlatform, draftsStatus)
        QaSection.Findings, QaSection.Requests -> emptyList()
    }

    /** Names the list a section shows under its chips. A saved scroll position belongs to one such list. */
    fun listKey(section: QaSection): String = when (section) {
        QaSection.Runs -> listOf(runsPlatform, runsStatus, runsKind)
        QaSection.Findings -> listOf(findingsStatus, findingsPlatform, findingsSeverity)
        QaSection.Drafts -> listOf(draftsPlatform, draftsStatus)
        QaSection.Requests -> listOf(requests.name)
    }.joinToString("|", prefix = "${section.name}|") { it ?: "" }

    /** Home "Runs going": Runs with Status Running; the section's other chips clear so the list matches the number. */
    fun runsGoing(): QaFilters = copy(section = QaSection.Runs, runsStatus = "running", runsPlatform = null, runsKind = null)

    /** Home "Drafts to review": Drafts with Status Draft. */
    fun draftsToReview(): QaFilters = copy(section = QaSection.Drafts, draftsStatus = "draft", draftsPlatform = null)

    /** Home "Open findings": Findings with Status Open. */
    fun openFindings(): QaFilters = copy(section = QaSection.Findings, findingsStatus = "open", findingsPlatform = null, findingsSeverity = null)

    /** Home "Waiting on you" with more than one time limit: Requests with Open. */
    fun openRequests(): QaFilters = copy(section = QaSection.Requests, requests = QaRequestChip.Open)
}

/** Why a Quality load did not land (design README section 4). */
sealed interface QaLoadError {
    /** The laptop cannot be reached: the last loaded data stays under the warn banner. */
    data object Offline : QaLoadError

    /** The route or the item answered 404: an older Orcha, or a removed item. */
    data object NotFound : QaLoadError

    /** The sign-in for a remote address ended. */
    data object SignIn : QaLoadError

    /** Anything else: "Couldn't load ..." and Try again. */
    data class Failed(val message: String) : QaLoadError
}

/**
 * One loaded thing, when it loaded and why the last load failed. The value stays when a later
 * load fails, so an offline screen keeps the last data at full contrast.
 */
data class QaResource<T>(
    val value: T? = null,
    val loadedAtMs: Long? = null,
    val error: QaLoadError? = null,
    val loading: Boolean = false,
) {
    val isOffline: Boolean get() = error == QaLoadError.Offline

    /** The last load failed for a reason that ends when the project answers again. */
    val waitsForConnection: Boolean get() = !loading && (error == QaLoadError.Offline || error == QaLoadError.SignIn)

    /** The first load is still out: draw the skeleton. */
    val showsSkeleton: Boolean get() = value == null && error == null

    fun loaded(value: T, nowMs: Long): QaResource<T> = QaResource(value, nowMs, null, false)

    /** A failed load keeps the last value and its age. */
    fun failed(error: QaLoadError): QaResource<T> = copy(error = error, loading = false)

    /**
     * The same load state without the value: for a list that was loaded under other chips.
     * Its rows are not this filter's rows, so they are not drawn or counted under it.
     */
    fun withoutValue(): QaResource<T> = copy(value = null, loadedAtMs = null)
}

/** Where a Quality list stood when the person left it: the first row on screen and its offset. */
data class QaScroll(val index: Int = 0, val offset: Int = 0)

/** The Home card numbers and the QA rows for Needs you, from the last Home load. */
data class QaHomeData(
    val available: Boolean,
    val runningCount: Int = 0,
    val draftCount: Int = 0,
    val draftPlatforms: List<String> = emptyList(),
    val openFindingCount: Int = 0,
    /** QA requests whose time limit waits for a person, oldest first. */
    val waitingRequests: List<QaRequestDto> = emptyList(),
) {
    val waitingCount: Int get() = QaRules.waitingCount(waitingRequests, draftCount)
    val waitingTarget: QaWaitingTarget get() = QaRules.waitingTarget(waitingRequests, draftCount)

    /** Nothing to show in any count row. */
    val isQuiet: Boolean get() = waitingCount == 0 && runningCount == 0 && draftCount == 0 && openFindingCount == 0
}

/** What frames the list of the Quality screen: the pill row and the filter chips. */
data class QaChrome(val pills: Boolean, val chips: Boolean) {
    companion object {
        /**
         * Older Orcha on the laptop (README section 4, rule R5; the designer's check): the chips
         * filter nothing once the section answers 404, so they go. The pill row goes too when
         * Quality itself is missing (readiness 404, the signal that hides the Home card): the
         * message stands alone. The pill row stays when only this section's route is missing,
         * and while the readiness answer is still out ([qualityMissing] null).
         */
        fun of(sectionNotFound: Boolean, qualityMissing: Boolean?): QaChrome =
            if (!sectionNotFound) QaChrome(pills = true, chips = true) else QaChrome(pills = qualityMissing != true, chips = false)
    }
}

/** What an item 404 lands on: the update ask, the readiness check still out, or the removed item. */
enum class QaNotFoundLanding { UpdateOrcha, Checking, Removed }

/** The words of a Quality item screen that has nothing loaded to show (README section 3; the same words as iOS). */
object QaLandingWords {
    const val GONE_TITLE = "This item is no longer available"
    const val GONE_MESSAGE = "It was removed from this project."
    const val OPEN_QUALITY = "Open Quality"
    const val UPDATE_TITLE = "Update Embodent on your laptop"
    const val UPDATE_MESSAGE = "This Embodent has no Quality for phones yet. Update it, then try again."
    const val OFFLINE_TITLE = "Can't reach this Embodent"
    const val SIGN_IN_TITLE = "Sign in again to open this"
    const val SIGN_IN = "Sign in"
    const val TRY_AGAIN = "Try again"
    const val OPENING = "Opening"

    /**
     * An item answered 404. [checksQuality]: ask the readiness route whether Quality itself is
     * missing (an older Orcha on the laptop) before the screen says the item was removed.
     * [readinessMissing] is null until that answer is back.
     */
    fun notFound(checksQuality: Boolean, readinessMissing: Boolean?): QaNotFoundLanding = when {
        readinessMissing == true -> QaNotFoundLanding.UpdateOrcha
        checksQuality && readinessMissing == null -> QaNotFoundLanding.Checking
        else -> QaNotFoundLanding.Removed
    }

    /** [itemName] names the item when known ("This run"). */
    fun offlineMessage(itemName: String?): String = (itemName?.takeIf { it.isNotBlank() } ?: "This item") + " opens when your laptop is back."

    fun signInMessage(projectName: String?): String = "Your sign-in for " + (projectName?.takeIf { it.isNotBlank() } ?: "this project") + " ended."

    /** The button under an ended sign-in: "Sign in" when the screen can start it, else "Try again". */
    fun signInAction(canSignIn: Boolean): String = if (canSignIn) SIGN_IN else TRY_AGAIN

    /** A list with no held rows while the laptop cannot be reached: "Runs show when your laptop is back." */
    fun sectionOfflineMessage(section: QaSection): String = "${section.name} show when your laptop is back."
}

/**
 * What a Quality list draws for its load state (design README section 4 and the designer's
 * rulings). The warn banner and the age line stand only over held rows ([showsOfflineBanner]):
 * with no rows "Showing the last loaded ..." would be false, so that case is a landing state.
 */
enum class QaListState {
    /** The held rows; under the warn banner and the age line while the laptop cannot be reached. */
    Rows,

    /** Before the first answer. */
    Skeleton,

    /** The section answered 404: "Update Embodent on your laptop". */
    UpdateOrcha,

    /** The sign-in ended: the words and the button of the item screens. */
    SignIn,

    /** The laptop cannot be reached and no row is held for this list. */
    OfflineEmpty,

    /** Any other failure: "Couldn't load ..." and the retry word. */
    Error;

    companion object {
        fun <T> of(resource: QaResource<T>): QaListState = when {
            resource.value != null && (resource.error == null || resource.isOffline) -> Rows
            resource.error == QaLoadError.NotFound -> UpdateOrcha
            resource.error == QaLoadError.SignIn -> SignIn
            resource.isOffline -> OfflineEmpty
            resource.error != null -> Error
            else -> Skeleton
        }

        fun <T> showsOfflineBanner(resource: QaResource<T>): Boolean = resource.isOffline && resource.value != null
    }
}

/** Age line under Quality data: "Updated just now" / "Updated 12 min ago", plus the offline part. */
object QaFreshness {
    const val HOME_OFFLINE_BANNER = "Can't reach this Embodent. Showing what was last loaded."
    const val LOAD_ERROR_HELP = "Check that Embodent is running on your laptop."

    /** Warn banner of a Quality screen while the laptop cannot be reached; [what] names the list ("runs"). */
    fun offlineBanner(what: String): String =
        "Can't reach this Embodent. Showing the last loaded $what. Changes are off until it's back."

    /**
     * "Updated just now" / "Updated 12 min ago"; null before the first load. [offline] adds the
     * stale mark " · may be out of date": the laptop cannot be reached, or (Home card only) the
     * last reload failed, so the numbers on screen are older than they look.
     */
    fun updatedLine(loadedAtMs: Long?, offline: Boolean, nowMs: Long = System.currentTimeMillis()): String? {
        if (loadedAtMs == null) return null
        val mins = (nowMs - loadedAtMs) / 60_000
        val age = when {
            mins < 1 -> "Updated just now"
            mins < 60 -> "Updated $mins min ago"
            mins < 60 * 24 -> "Updated ${mins / 60} h ago"
            else -> "Updated ${mins / (60 * 24)} d ago"
        }
        return if (offline) "$age · may be out of date" else age
    }
}

/**
 * What the Home card draws (board `home`), from the last Home load. The designer's ruling for
 * a reload that fails after an earlier good load (2026-12-10, both apps):
 * - a 404 hides the card, with or without old numbers (README section 4, rule R5);
 * - a server error, an answer with a missing count or an unreachable laptop keeps the last
 *   good numbers, and the age line carries the stale mark so old numbers never look current;
 * - the warn banner (with Try again) stands only for an unreachable laptop;
 * - with no good numbers, each failed load except a 404 draws the error card.
 * An ended sign-in with old numbers keeps them without the mark (not ruled yet).
 */
sealed interface QaHomeCardView {
    data object Hidden : QaHomeCardView
    data object Loading : QaHomeCardView
    data object Error : QaHomeCardView

    /** The last good answer: the count rows, or "Set up Quality on the web" when [data] says not available. */
    data class Numbers(val data: QaHomeData, val offlineBanner: Boolean, val updatedLine: String?) : QaHomeCardView

    companion object {
        fun of(home: QaResource<QaHomeData>, nowMs: Long = System.currentTimeMillis()): QaHomeCardView {
            val data = home.value
            val error = home.error
            return when {
                error == QaLoadError.NotFound -> Hidden
                data != null -> Numbers(
                    data = data,
                    offlineBanner = home.isOffline,
                    updatedLine = QaFreshness.updatedLine(home.loadedAtMs, offline = home.isOffline || error is QaLoadError.Failed, nowMs = nowMs),
                )
                error != null -> Error
                else -> Loading
            }
        }
    }
}
