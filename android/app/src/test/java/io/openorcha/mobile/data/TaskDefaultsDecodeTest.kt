package io.openorcha.mobile.data

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Autonomy and Send to QA on the wire: with the new fields, and from a server that has none of them. */
class TaskDefaultsDecodeTest {
    /** Same tolerant reader settings as `createOrchaHttpClient`. */
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    private fun task(extra: String) = json.decodeFromString<TaskDto>("""{"id":"t1","title":"Ship it","status":"needs_verification"$extra}""")

    @Test
    fun `task fields decode`() {
        val t = task(
            ""","autonomy":"on","autonomy_revision":2,"autonomy_source":"project","workflow_id":"w1",
               "helper_parent_task_id":"p1","helper_level":1,
               "qa_hold":{"state":"stopped","failed":3,"tries":0,"reason":"3 rounds failed","at":"2026-12-22T10:00:00+00:00"}""",
        )
        assertEquals("on", t.autonomy)
        assertEquals(2, t.autonomyRevision)
        assertEquals("project", t.autonomySource)
        assertEquals("w1", t.workflowId)
        assertEquals("p1", t.helperParentTaskId)
        assertEquals(1, t.helperLevel)
        assertEquals(QaHoldDto("stopped", 3, "3 rounds failed"), t.qaHold)
    }

    @Test
    fun `task from an older server decodes with no new values`() {
        val t = task("")
        assertNull(t.autonomy)
        assertNull(t.autonomyRevision)
        assertNull(t.autonomySource)
        assertNull(t.qaHold)
        assertNull(t.workflowId)
        assertNull(t.helperParentTaskId)
        assertNull(t.helperLevel)
    }

    @Test
    fun `qa_hold reads JSON text and never breaks the task`() {
        assertEquals(QaHoldDto("waiting"), task(""","qa_hold":"{\"state\":\"waiting\",\"failed\":0,\"reason\":null}"""").qaHold)
        assertEquals(QaHoldDto("retry"), task(""","qa_hold":{"state":"retry"}""").qaHold)
        listOf("null", "\"\"", "\"not json\"", "{}", "[]", "7").forEach { assertNull(task(""","qa_hold":$it""").qaHold, it) }
    }

    @Test
    fun `project settings decode`() {
        val d = json.decodeFromString<TaskDefaultsDto>(
            """{"container_id":"c1","autonomy":"on","send_to_qa":"on","max_failed_qa_rounds":5,"revision":4,
                "updated_at":"2026-12-22T10:00:00+00:00","updated_by_agent_id":"h1","updated_by_alias":"Kedar",
                "qa_agent_id":"q1","qa_agent_alias":"QA","open_autonomous_tasks":2,"tasks_turned_off":["t1"]}""",
        )
        assertTrue(d.autonomyOn)
        assertTrue(d.sendToQaOn)
        assertEquals(5, d.maxFailedQaRounds)
        assertEquals("QA", d.qaAgentAlias)
        assertEquals(2, d.openAutonomousTasks)
        assertEquals(listOf("t1"), d.tasksTurnedOff)
        val bare = json.decodeFromString<TaskDefaultsDto>("{}")
        assertFalse(bare.autonomyOn)
        assertFalse(bare.sendToQaOn)
        assertEquals(3, bare.maxFailedQaRounds)
    }

    @Test
    fun `on_done tells an older server from a task with no choice`() {
        fun qa(body: String) = json.decodeFromString<QaTaskDto>(body).onDone
        assertEquals(QaOnDone(supported = false), qa("""{"task_id":"t1"}"""))
        assertEquals(QaOnDone(supported = true, enabled = null), qa("""{"on_done":null}"""))
        assertEquals(QaOnDone(supported = true, enabled = true), qa("""{"on_done":{"enabled":true,"platform":"ios","device":null,"kind":null}}"""))
        assertEquals(QaOnDone(supported = true, enabled = false), qa("""{"on_done":{"enabled":false}}"""))
    }

    @Test
    fun `refusal reads the server's words from both shapes of detail`() {
        val coded = workflowErrorFrom(409, """{"detail":{"code":"qa_agent_required","message":"Send to QA needs a QA agent."}}""", true)
        assertEquals("qa_agent_required", coded.code)
        assertEquals("Send to QA needs a QA agent.", coded.message)
        assertEquals("only a person can change this setting", workflowErrorFrom(403, """{"detail":"only a person can change this setting"}""", true).message)
    }

    @Test
    fun `a change sends only what changes`() {
        assertEquals("""{"send_to_qa":"off","actor_agent_id":"h1"}""", TaskDefaultsChange(sendToQa = false).toJson("h1").toString())
        assertEquals(
            """{"autonomy":"off","also_open_tasks":true,"actor_agent_id":"h1"}""",
            TaskDefaultsChange(autonomy = false, alsoOpenTasks = true).toJson("h1").toString(),
        )
        assertEquals(
            """{"max_failed_qa_rounds":4,"qa_agent_id":"q1","create_qa_agent":true}""",
            TaskDefaultsChange(maxFailedQaRounds = 4, qaAgentId = "q1", createQaAgent = true).toJson(null).toString(),
        )
    }
}
