package io.openorcha.mobile.alerts

import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TaskMessageDto
import kotlin.test.Test
import kotlin.test.assertEquals

/** One alert per new item, and none again after a laptop slept (iPhone: `SeenAlertsTests`). */
class AlertItemsTest {
    private fun box(id: String = "p", me: String? = "me", alias: String? = "Kedar") =
        StoredContainer(id, "Project", "http://x", humanAgentId = me, humanAlias = alias)

    private fun snap(
        id: String = "p",
        tasks: List<TaskDto> = emptyList(),
        requests: List<RequestDto> = emptyList(),
        agents: List<AgentDto> = emptyList(),
    ) = ContainerSnapshot(ContainerDto(id, "Project"), agents = agents, tasks = tasks, requests = requests)

    private fun answer(cid: String, ids: List<String>?) = ProjectAnswer(
        cid,
        ids?.let { alertItems(snap(cid, requests = it.map { r -> RequestDto(id = r, targetId = "me") }), box(cid)) },
    )

    /** Runs the checks one after the other; gives the alerts of each. */
    private fun alerts(vararg checks: Map<String, List<String>?>): List<List<String>> {
        var seen = emptySet<String>()
        return checks.map { check ->
            val changes = compareAlerts(check.map { answer(it.key, it.value) }, seen)
            seen = changes.seen
            changes.fresh.map { it.key }
        }
    }

    @Test fun eachWaitingItemHasItsOwnWordsAndTarget() {
        val plan = TaskMessageDto(body = "Plan")
        val items = alertItems(
            snap(
                tasks = listOf(
                    TaskDto(id = "t1", title = "Build it", status = "in_progress", planMessage = plan),
                    TaskDto(id = "t2", title = "Runs by itself", status = "in_progress", planMessage = plan, autonomy = "on"),
                    TaskDto(id = "t3", title = "Check it", status = "needs_verification"),
                    TaskDto(id = "t4", title = "Done", status = "completed"),
                ),
                requests = listOf(
                    RequestDto(id = "r1", targetId = "me", payload = "x".repeat(200)),
                    RequestDto(id = "r2", targetId = null, payload = "For anyone"),
                    RequestDto(id = "r3", targetId = "ada", payload = "For an agent"),
                    RequestDto(id = "r4", targetId = "me", status = "answered"),
                ),
            ),
            box(),
        )
        assertEquals(
            listOf(
                AlertItem("p|task|t1|plan", AlertTarget("p", AlertTarget.Kind.Task, "t1"), "Plan approval — Project", "Build it"),
                AlertItem("p|task|t3|verify", AlertTarget("p", AlertTarget.Kind.Task, "t3"), "Verify task — Project", "Check it"),
                AlertItem("p|request|r1", AlertTarget("p", AlertTarget.Kind.Request, "r1"), "Request for you — Project", "x".repeat(140)),
                AlertItem("p|request|r2", AlertTarget("p", AlertTarget.Kind.Request, "r2"), "Request for you — Project", "For anyone"),
            ),
            items,
        )
    }

    @Test fun aProjectThatWasNeverOpenedFindsItsPerson() {
        val mine = listOf(RequestDto(id = "r", targetId = "h2"))
        val one = listOf(AgentDto(id = "h2", alias = "Kedar", kind = "human"), AgentDto(id = "ada", alias = "Ada"))
        val two = one + AgentDto(id = "h3", alias = "Alex", kind = "human")
        assertEquals(1, alertItems(snap(requests = mine, agents = one), box(me = null, alias = null)).size)
        assertEquals(1, alertItems(snap(requests = mine, agents = two), box(me = null)).size)
        // Several people and no name to match: no guess.
        assertEquals(0, alertItems(snap(requests = mine, agents = two), box(me = null, alias = null)).size)
    }

    @Test fun aProjectThatDidNotAnswerDoesNotAlertAgain() {
        assertEquals(
            listOf(listOf("awake|request|a1", "asleep|request|s1", "asleep|request|s2"), emptyList(), emptyList()),
            alerts(
                mapOf("awake" to listOf("a1"), "asleep" to listOf("s1", "s2")),
                mapOf("awake" to listOf("a1"), "asleep" to null),
                mapOf("awake" to listOf("a1"), "asleep" to listOf("s1", "s2")),
            ),
        )
    }

    @Test fun aNewItemAfterTheSleepAlertsOnce() {
        assertEquals(
            listOf(listOf("p|request|s1"), emptyList(), listOf("p|request|s2"), emptyList()),
            alerts(mapOf("p" to listOf("s1")), mapOf("p" to null), mapOf("p" to listOf("s1", "s2")), mapOf("p" to listOf("s1", "s2"))),
        )
    }

    @Test fun aFinishedItemLeavesTheSeenListAndAlertsAgainWhenItComesBack() {
        val seen = setOf("p|request|r1", "p|request|r2")
        assertEquals(setOf("p|request|r2"), compareAlerts(listOf(answer("p", listOf("r2"))), seen).seen)
        assertEquals(
            listOf(listOf("p|request|r1"), emptyList(), listOf("p|request|r1")),
            alerts(mapOf("p" to listOf("r1")), mapOf("p" to emptyList()), mapOf("p" to listOf("r1"))),
        )
    }

    @Test fun aProjectThatIsNoLongerPairedLeavesTheSeenList() {
        val seen = setOf("gone|request|g1", "p|request|r1", "p2|request|x")
        assertEquals(setOf("p|request|r1"), compareAlerts(listOf(answer("p", null)), seen).seen)
    }
}
