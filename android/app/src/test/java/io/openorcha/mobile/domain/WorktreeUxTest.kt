package io.openorcha.mobile.domain

import io.openorcha.mobile.data.AgentWorktreesResponse
import io.openorcha.mobile.data.WorktreeItemDto
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** Rows 295-298: Agent worktrees list, grace period and words (iPhone AgentWorktreesScreen). */
class WorktreeUxTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun decodesInventoryItems() {
        val raw = """{"settings":{"auto_cleanup":true,"grace_days":45},"inventory":{"host":"mac","counts":{"clean":1},
            "total_bytes":2048,"reclaimable_bytes":1024,"items":[
            {"path":"/w/a","name":"task-Atlas-1","agent":"Atlas","task_title":"Fix login","state":"clean","size_bytes":1048576,"extra":1},
            {"path":"/w/b","name":"chat-Probe","kind":"resident","agent":"Probe","state":"in-use"}]}}"""
        val r = json.decodeFromString<AgentWorktreesResponse>(raw)
        assertEquals(45, r.settings.graceDays)
        assertEquals(listOf("task-Atlas-1", "chat-Probe"), r.inventory!!.items.map { it.name })
        assertEquals("Atlas · Fix login · 1.0 MB", WorktreeUx.subtitle(r.inventory!!.items[0]))
        assertEquals("Probe · Conversation", WorktreeUx.subtitle(r.inventory!!.items[1]))
    }

    @Test
    fun sortsCleanFirstThenBiggest() {
        val items = listOf(
            WorktreeItemDto("/1", "u", state = "unmerged", sizeBytes = 9),
            WorktreeItemDto("/2", "c-small", state = "clean", sizeBytes = 1),
            WorktreeItemDto("/3", "c-big", state = "clean", sizeBytes = 5),
            WorktreeItemDto("/4", "x", state = "odd-state"),
        )
        assertEquals(listOf("c-big", "c-small", "u", "x"), WorktreeUx.sorted(items).map { it.name })
    }

    @Test
    fun graceAndLabels() {
        assertEquals(90, WorktreeUx.clampGrace(120))
        assertEquals(0, WorktreeUx.clampGrace(-1))
        assertEquals("Grace period: 1 day", WorktreeUx.graceLabel(1))
        assertEquals("Grace period: 45 days", WorktreeUx.graceLabel(45))
        assertEquals("Unmerged commits", WorktreeUx.stateLabel("unmerged"))
        assertEquals("Odd State", WorktreeUx.stateLabel("odd-state"))
        assertEquals("Not an agent worktree · —".substringBefore(" ·"), WorktreeUx.subtitle(WorktreeItemDto("/n", "n", state = "not-quorate")))
        assertEquals("Clean up agent worktrees automatically", WorktreeUx.AUTO_TITLE)
    }
}
