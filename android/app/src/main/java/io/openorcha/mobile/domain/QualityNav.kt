package io.openorcha.mobile.domain

/* Pure Quality navigation (unit-tested): the stack of Quality screens above Home. System
   Back pops one screen, so a finding opened from a link pops Finding, Run, Quality, Home. */

/** One Quality screen on the stack. */
sealed interface QaScreen {
    /** The Quality screen with the pill row Runs / Findings / Drafts / Requests. */
    data object Quality : QaScreen

    /** Run detail: an exploration or a check run. [part] is where a link asked to scroll. */
    data class Run(val sessionId: String, val part: String? = null, val checkRun: Boolean = false) : QaScreen

    /**
     * Finding detail. It opens from its run: [findingId] from a list row, or [number], the
     * 1-based position in the run's findings, from a link.
     */
    data class Finding(val sessionId: String, val findingId: String? = null, val number: Int? = null) : QaScreen

    /** Draft review, read only. [fromList]: opened from a Drafts list row ("Draft 2 of 6"); a link opens it as "Scenario". */
    data class Draft(val scenarioId: String, val fromList: Boolean = false) : QaScreen

    /** QA request detail, read only. */
    data class Request(val requestId: String) : QaScreen

    /** A link named an item that cannot exist: "This item is no longer available". */
    data object Unavailable : QaScreen
}

/** What the app shows for a stack of Quality screens. */
sealed interface QaShown {
    /** The top Quality screen. */
    data class Screen(val screen: QaScreen) : QaShown

    /** No Quality screen is left: the task page that opened Quality shows again. */
    data class Task(val taskId: String) : QaShown

    /** No Quality screen is left and no task page opened Quality: Home. */
    data object Home : QaShown
}

/** The landing of an OS link: the project to show ([switchProject]: open it first) and the target in it. */
data class QaOsEntry(val containerId: String, val switchProject: Boolean, val target: QaLinkTarget)

object QaNav {
    /** Opens [screen] on top; the same screen is not stacked twice in a row. */
    fun open(stack: List<QaScreen>, screen: QaScreen): List<QaScreen> = if (stack.lastOrNull() == screen) stack else stack + screen

    /** System Back: one screen less. An empty stack means Home shows. */
    fun back(stack: List<QaScreen>): List<QaScreen> = stack.dropLast(1)

    /**
     * What shows for [stack]: its top screen. With no screen left, the task page that opened
     * Quality ([returnTaskId]) when the app still holds that task ([taskKnown]), else Home.
     */
    fun shown(stack: List<QaScreen>, returnTaskId: String?, taskKnown: (String) -> Boolean): QaShown {
        val top = stack.lastOrNull()
        return when {
            top != null -> QaShown.Screen(top)
            returnTaskId != null && taskKnown(returnTaskId) -> QaShown.Task(returnTaskId)
            else -> QaShown.Home
        }
    }

    /**
     * The stack a link lands on. The screens under the landing screen are there too, so Back
     * from a linked finding goes to its run, then Quality, then Home.
     */
    fun forLink(target: QaLinkTarget): List<QaScreen> = when (target) {
        is QaLinkTarget.Section -> listOf(QaScreen.Quality)
        is QaLinkTarget.Run -> listOf(QaScreen.Quality, QaScreen.Run(target.sessionId, target.part, target.checkRun))
        is QaLinkTarget.RunFinding ->
            // The run under a linked finding opens on its result list (the web's `sub=run`), as on iOS.
            listOf(QaScreen.Quality, QaScreen.Run(target.sessionId, checkRun = true), QaScreen.Finding(target.sessionId, number = target.number))
        is QaLinkTarget.Scenario -> listOf(QaScreen.Quality, QaScreen.Draft(target.scenarioId))
        is QaLinkTarget.Request -> listOf(QaScreen.Quality, QaScreen.Request(target.requestId))
        QaLinkTarget.Unavailable -> listOf(QaScreen.Quality, QaScreen.Unavailable)
    }

    /**
     * The stack after a tap on a Quality link chip inside the app (a thread, a chat, a request).
     * A section link shows the Quality screen. An item link opens just the item (as iOS): on
     * top of the Quality screens when one shows now ([onQuality]), else alone, so Back
     * returns to where the chip was.
     */
    fun forChip(target: QaLinkTarget, stack: List<QaScreen>, onQuality: Boolean): List<QaScreen> {
        if (target is QaLinkTarget.Section) return listOf(QaScreen.Quality)
        val item = forLink(target).last()
        return if (onQuality) open(stack, item) else listOf(item)
    }

    /**
     * What an OS link (`orcha://qa/<cid>?…`) does. [openId] is the project that is open now,
     * [pairedIds] the projects this phone has paired. A link to the open project or to a paired
     * one lands on its item. A link to a project this phone has not paired keeps the open
     * project and says the item is not available (same rule as iOS). With no project open
     * and none that matches, the link does nothing.
     */
    fun forOsLink(link: QaOsLink, openId: String?, pairedIds: Collection<String>): QaOsEntry? = when {
        link.containerId == openId -> QaOsEntry(link.containerId, switchProject = false, target = link.target)
        link.containerId in pairedIds -> QaOsEntry(link.containerId, switchProject = true, target = link.target)
        openId != null -> QaOsEntry(openId, switchProject = false, target = QaLinkTarget.Unavailable)
        else -> null
    }

    /**
     * The filter state after a link (same rule as iOS). A link selects the section of the
     * Quality screen under it: a run or a finding selects Runs, a scenario Drafts, a request
     * Requests. Only `platform=` on a section link changes a chip (the Platform chip of that
     * section; Requests has none). A link that names no real item changes nothing.
     */
    fun filtersForLink(target: QaLinkTarget, filters: QaFilters): QaFilters = when (target) {
        is QaLinkTarget.Run, is QaLinkTarget.RunFinding -> filters.copy(section = QaSection.Runs)
        is QaLinkTarget.Scenario -> filters.copy(section = QaSection.Drafts)
        is QaLinkTarget.Request -> filters.copy(section = QaSection.Requests)
        QaLinkTarget.Unavailable -> filters
        is QaLinkTarget.Section -> {
            val selected = filters.copy(section = target.section)
            when (target.platform?.let { target.section }) {
                QaSection.Runs -> selected.copy(runsPlatform = target.platform)
                QaSection.Findings -> selected.copy(findingsPlatform = target.platform)
                QaSection.Drafts -> selected.copy(draftsPlatform = target.platform)
                QaSection.Requests, null -> selected
            }
        }
    }
}
