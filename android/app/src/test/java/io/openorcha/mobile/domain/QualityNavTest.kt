package io.openorcha.mobile.domain

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Quality screen stack: what a link lands on and what Back pops. */
class QualityNavTest {
    private val sid = "11111111-2222-3333-4444-555555555555"

    @Test
    fun backFromALinkedFindingPopsFindingRunQualityHome() {
        var stack = QaNav.forLink(QaLinkTarget.RunFinding(sid, 2))
        assertEquals(listOf(QaScreen.Quality, QaScreen.Run(sid, checkRun = true), QaScreen.Finding(sid, number = 2)), stack)
        stack = QaNav.back(stack)
        assertEquals(QaScreen.Run(sid, checkRun = true), stack.last())
        stack = QaNav.back(stack)
        assertEquals(listOf<QaScreen>(QaScreen.Quality), stack)
        stack = QaNav.back(stack)
        assertTrue(stack.isEmpty()) // Home shows
        assertTrue(QaNav.back(stack).isEmpty())
    }

    @Test
    fun eachLinkLandsAboveQuality() {
        assertEquals(listOf<QaScreen>(QaScreen.Quality), QaNav.forLink(QaLinkTarget.Section(QaSection.Drafts)))
        assertEquals(
            listOf(QaScreen.Quality, QaScreen.Run(sid, part = "findings", checkRun = true)),
            QaNav.forLink(QaLinkTarget.Run(sid, part = "findings", checkRun = true)),
        )
        assertEquals(listOf(QaScreen.Quality, QaScreen.Draft(sid)), QaNav.forLink(QaLinkTarget.Scenario(sid)))
        assertEquals(listOf(QaScreen.Quality, QaScreen.Request(sid)), QaNav.forLink(QaLinkTarget.Request(sid)))
        assertEquals(listOf(QaScreen.Quality, QaScreen.Unavailable), QaNav.forLink(QaLinkTarget.Unavailable))
    }

    @Test
    fun parsedLinkAndStackAgree() {
        val target = QaLinks.parse("/qa?view=sessions&session=$sid&sub=run&finding=3")
        assertEquals(QaScreen.Finding(sid, number = 3), QaNav.forLink(target!!).last())
    }

    @Test
    fun openDoesNotStackTheSameScreenTwice() {
        val one = QaNav.open(listOf(QaScreen.Quality), QaScreen.Run(sid))
        assertEquals(one, QaNav.open(one, QaScreen.Run(sid)))
        assertEquals(3, QaNav.open(one, QaScreen.Finding(sid, findingId = "f-1")).size)
        // Home's "Approve time limit" row opens the request directly above Home.
        assertEquals(listOf<QaScreen>(QaScreen.Request(sid)), QaNav.open(emptyList(), QaScreen.Request(sid)))
    }

    @Test
    fun aLinkSelectsItsSectionAndOnlyPlatformChangesAChip() {
        val left = QaFilters(section = QaSection.Findings, runsStatus = "running", findingsSeverity = "major", draftsPlatform = "web")
        assertEquals(left.copy(section = QaSection.Runs), QaNav.filtersForLink(QaLinkTarget.Section(QaSection.Runs), left))
        assertEquals(
            left.copy(section = QaSection.Runs, runsPlatform = "ios"),
            QaNav.filtersForLink(QaLinkTarget.Section(QaSection.Runs, "ios"), left),
        )
        assertEquals(
            left.copy(section = QaSection.Drafts, draftsPlatform = "android"),
            QaNav.filtersForLink(QaLinkTarget.Section(QaSection.Drafts, "android"), left),
        )
        assertEquals(left.copy(section = QaSection.Requests), QaNav.filtersForLink(QaLinkTarget.Section(QaSection.Requests, "web"), left))
        // A link to an item selects the section under it and changes no chip.
        assertEquals(left.copy(section = QaSection.Runs), QaNav.filtersForLink(QaLinkTarget.Run(sid), left))
        assertEquals(left.copy(section = QaSection.Runs), QaNav.filtersForLink(QaLinkTarget.RunFinding(sid, 1), left))
        assertEquals(left.copy(section = QaSection.Drafts), QaNav.filtersForLink(QaLinkTarget.Scenario(sid), left))
        assertEquals(left.copy(section = QaSection.Requests), QaNav.filtersForLink(QaLinkTarget.Request(sid), left))
        assertEquals(left, QaNav.filtersForLink(QaLinkTarget.Unavailable, left))
    }

    @Test
    fun aChipInsideTheAppOpensJustTheItem() {
        // Not on a Quality screen (a thread, a chat): the item opens alone, so Back returns to where the chip was.
        assertEquals(listOf<QaScreen>(QaScreen.Run(sid)), QaNav.forChip(QaLinkTarget.Run(sid), emptyList(), onQuality = false))
        assertEquals(
            listOf<QaScreen>(QaScreen.Finding(sid, number = 2)),
            QaNav.forChip(QaLinkTarget.RunFinding(sid, 2), listOf(QaScreen.Quality), onQuality = false),
        )
        // On a Quality screen: the item opens on top of the screens that show now.
        val shown = listOf(QaScreen.Quality, QaScreen.Request(sid))
        assertEquals(shown + QaScreen.Draft(sid), QaNav.forChip(QaLinkTarget.Scenario(sid), shown, onQuality = true))
        // The same item is not stacked twice.
        assertEquals(shown, QaNav.forChip(QaLinkTarget.Request(sid), shown, onQuality = true))
        // A section link shows the Quality screen alone.
        assertEquals(listOf<QaScreen>(QaScreen.Quality), QaNav.forChip(QaLinkTarget.Section(QaSection.Drafts), shown, onQuality = true))
        assertEquals(listOf<QaScreen>(QaScreen.Unavailable), QaNav.forChip(QaLinkTarget.Unavailable, emptyList(), onQuality = false))
    }

    @Test
    fun anOsLinkLandsInItsProjectOrSaysTheItemIsNotAvailable() {
        val open = "aaaaaaaa-0000-4000-8000-000000000001"
        val other = "aaaaaaaa-0000-4000-8000-000000000002"
        val unknown = "aaaaaaaa-0000-4000-8000-000000000003"
        val target = QaLinkTarget.Request(sid)
        // The open project: no project change.
        assertEquals(QaOsEntry(open, switchProject = false, target = target), QaNav.forOsLink(QaOsLink(open, target), open, listOf(open, other)))
        // Another paired project: it opens first.
        assertEquals(QaOsEntry(other, switchProject = true, target = target), QaNav.forOsLink(QaOsLink(other, target), open, listOf(open, other)))
        assertEquals(QaOsEntry(other, switchProject = true, target = target), QaNav.forOsLink(QaOsLink(other, target), null, listOf(open, other)))
        // A project this phone has not paired: the open project stays and the item is not available.
        assertEquals(
            QaOsEntry(open, switchProject = false, target = QaLinkTarget.Unavailable),
            QaNav.forOsLink(QaOsLink(unknown, target), open, listOf(open, other)),
        )
        // No project open and none that matches: the link does nothing.
        assertEquals(null, QaNav.forOsLink(QaOsLink(unknown, target), null, listOf(open)))
        assertEquals(null, QaNav.forOsLink(QaOsLink(unknown, target), null, emptyList()))
    }

    @Test
    fun backFromTheLastQualityScreenReturnsToTheTaskPageThatOpenedIt() {
        val task = "bbbbbbbb-0000-4000-8000-000000000009"
        val known: (String) -> Boolean = { it == task }
        // A Quality screen is left: it shows.
        assertEquals(QaShown.Screen(QaScreen.Run(sid)), QaNav.shown(listOf(QaScreen.Quality, QaScreen.Run(sid)), task, known))
        // The system Back order of a linked finding: Finding, Run, Quality, then Home.
        var stack = QaNav.forLink(QaLinkTarget.RunFinding(sid, 2))
        val order = mutableListOf<QaShown>()
        while (true) {
            val shown = QaNav.shown(stack, null, known)
            order += shown
            if (shown == QaShown.Home) break
            stack = QaNav.back(stack)
        }
        assertEquals(
            listOf(
                QaShown.Screen(QaScreen.Finding(sid, number = 2)),
                QaShown.Screen(QaScreen.Run(sid, checkRun = true)),
                QaShown.Screen(QaScreen.Quality),
                QaShown.Home,
            ),
            order,
        )
        // Quality opened from a task page: Back from the last screen shows that task page again.
        assertEquals(QaShown.Task(task), QaNav.shown(QaNav.back(listOf(QaScreen.Request(sid))), task, known))
        // The app no longer holds that task: Home.
        assertEquals(QaShown.Home, QaNav.shown(emptyList(), "cccccccc-0000-4000-8000-000000000001", known))
        assertEquals(QaShown.Home, QaNav.shown(emptyList(), null, known))
    }
}
