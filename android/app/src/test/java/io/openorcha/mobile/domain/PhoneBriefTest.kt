package io.openorcha.mobile.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The answers of the phone's model: good, bad and empty ones. */
class PhoneBriefTest {
    private val plan = "Ada proposes a new price list. Rosa adds the table. Milo compares the prices. Juno agrees before the switch. The export is deleted."

    @Test fun aPlanAnswerIsRead() {
        val b = assertNotNull(PhoneBrief.plan(
            """
            SUMMARY: Ada proposes to read the prices from the new database.
            STEP: Rosa | Rosa adds a prices table and fills it from the spreadsheet
            STEP: - | change the price list page so that it reads the table
            GATE: Juno agrees on the comparison before the switch
            RISK: The spreadsheet export is deleted for good
            """.trimIndent(), plan,
        ))
        assertEquals("Ada proposes to read the prices from the new database.", b.summary)
        assertEquals(listOf(
            PhoneBrief.Step("Rosa", "adds a prices table and fills it from the spreadsheet"),
            PhoneBrief.Step("", "change the price list page so that it reads the table"),
        ), b.steps)
        assertEquals(listOf("Juno agrees on the comparison before the switch"), b.gates)
        assertEquals(listOf("The spreadsheet export is deleted for good"), b.risks)
    }

    @Test fun marksThatTheModelAddsAreIgnored() {
        val b = assertNotNull(PhoneBrief.plan("Here is the brief:\n\n**SUMMARY:** Ada proposes a new price list.\n1. **Step**: **Milo** | compares all prices\n* RISK : deletes the export\nI hope this helps!", plan))
        assertEquals("Ada proposes a new price list.", b.summary)
        assertEquals(listOf(PhoneBrief.Step("Milo", "compares all prices")), b.steps)
        assertEquals(listOf("deletes the export"), b.risks)
    }

    @Test fun anEmptyOrStrangeAnswerGivesNoCard() {
        listOf("", "   \n", "I cannot help with that.", "SUMMARY:", "SUMMARY: none", "STEP: Rosa | adds a table", "{\"summary\":\"x\"}").forEach {
            assertNull(PhoneBrief.plan(it, plan), "plan: $it")
            assertNull(PhoneBrief.workspace(it, "AGENT Ada (Dev) status=idle"), "workspace: $it")
            assertNull(PhoneBrief.catchUp(it), "away: $it")
            assertNull(PhoneBrief.run(it), "run: $it")
        }
        assertNull(PhoneBrief.run("OUTCOME: The run ended well."), "a run card needs its points")
    }

    @Test fun wordsForNothingAreNoFact() {
        val b = assertNotNull(PhoneBrief.plan("SUMMARY: Ada proposes a list.\nGATE: None\nGATE: none stated.\nRISK: N/A\nRISK: (none)\nRISK: -", plan))
        assertEquals(emptyList(), b.gates)
        assertEquals(emptyList(), b.risks)
        assertEquals("", PhoneBrief.catchUp("HEADLINE: Two tasks finished.\nNEEDS YOU: Nothing.")!!.needsYou)
    }

    @Test fun aPlanCardNeverSaysHowToDecide() {
        assertNull(PhoneBrief.plan("SUMMARY: You should approve this plan.", plan))
        val b = assertNotNull(PhoneBrief.plan("SUMMARY: Ada proposes a list.\nGATE: I recommend to reject it\nGATE: Approve it now\nGATE: The plan is safe to approve\nGATE: Kedar approves the design before the merge", plan))
        assertEquals(listOf("Kedar approves the design before the merge"), b.gates)
    }

    @Test fun aGateOrARiskWithTheWordApproveIsAFact() {
        listOf(
            "GATE: A human must approve the migration before the deploy", "GATE: The plan must be approved before work starts",
            "GATE: The supervisor must approve step 3 before the merge", "RISK: Reject path deletes the old rows",
            "RISK: Accept button starts a production deploy", "STEP: Rosa | adds tests for the suggested acceptance criteria",
        ).forEach { line ->
            val b = assertNotNull(PhoneBrief.plan("SUMMARY: Ada proposes a list.\n$line", plan))
            assertEquals(1, b.steps.size + b.gates.size + b.risks.size, line)
        }
        assertNotNull(PhoneBrief.plan("SUMMARY: Ada proposes a migration that a human must approve before the deploy.", plan))
        listOf(
            "This plan looks good and should be approved.", "Ada proposes a list; approval is recommended.", "Ada proposes a list. Approving it is safe.",
            "We recommend that you approve the list.", "I suggest accepting it.", "You can accept the list.",
        ).forEach { assertNull(PhoneBrief.plan("SUMMARY: $it", plan), it) }
    }

    @Test fun aNumberAfterTheWordIsIgnored() {
        val b = PhoneBrief.plan("SUMMARY: Ada proposes a list.\nSTEP 1: Rosa | adds the table\n**STEP 2**: Milo | compares the prices\nRISK #1: The export is deleted", plan)!!
        assertEquals(listOf(PhoneBrief.Step("Rosa", "adds the table"), PhoneBrief.Step("Milo", "compares the prices")), b.steps)
        assertEquals(listOf("The export is deleted"), b.risks)
        assertEquals(listOf("painted the wall", "cleaned the brush"), PhoneBrief.run("DID 1: painted the wall\nDID 2: cleaned the brush\nOUTCOME: The run finished.")!!.points)
    }

    @Test fun aSentenceForNothingWaitsForNobody() {
        fun needs(text: String) = PhoneBrief.catchUp("HEADLINE: Two tasks finished.\nNEEDS YOU: $text")!!.needsYou
        listOf(
            "Nothing waits for you.", "Nothing waits for the person right now.", "None at this time.", "No items wait for you.", "Nothing.",
            "No requests are pending.", "There is nothing waiting for your approval at the moment.", "Nothing needs your attention.",
        ).forEach { assertEquals("", needs(it), it) }
        listOf("Nothing waits except the plan for the door.", "No agent can continue until you answer Ada.", "No plan is approved yet: open the door plan.", "One plan waits for you.")
            .forEach { assertEquals(it, needs(it)) }
        assertEquals("No tasks are waiting.", PhoneBrief.workspace("HEADLINE: No tasks are waiting.", "AGENT Ada (Dev) status=idle")!!.headline)
    }

    @Test fun anInventedNameIsLeftOut() {
        assertEquals(listOf(PhoneBrief.Step("", "writes the tests")), PhoneBrief.plan("SUMMARY: Ada proposes a list.\nSTEP: Bob | writes the tests", plan)!!.steps)
        val w = PhoneBrief.workspace("HEADLINE: Two agents work.\nAGENT: ada | moves the price list\nAGENT: Bob | sleeps\nAGENT: Ada | something else", "AGENT Ada (Dev) status=working\nAGENT Milo (Tester) status=idle")!!
        assertEquals(listOf(PhoneBrief.AgentLine("Ada", "moves the price list")), w.agents)
    }

    /** GH #556: Gemini Nano on a real phone writes a colon (or dash, or role) after the agent name instead of `|`. */
    @Test fun workspaceAgentLinesAcceptColonDashAndRole() {
        val digest = "AGENT Ada (Developer) status=working\nAGENT Juno (Tester) status=idle\nAGENT Front-End (Developer) status=working"
        val realPhone = PhoneBrief.workspace(
            """
            HEADLINE: One agent works on the price list and one rests.
            AGENT: Ada: working · actively running: Move the price list to the new database
            AGENT: Juno: idle
            """.trimIndent(),
            digest,
        )!!
        assertEquals(
            listOf(
                PhoneBrief.AgentLine("Ada", "working · actively running: Move the price list to the new database"),
                PhoneBrief.AgentLine("Juno", "idle"),
            ),
            realPhone.agents,
        )

        val variants = PhoneBrief.workspace(
            """
            HEADLINE: Team status update.
            AGENT: Ada - moving the price list
            AGENT: Juno (Developer): waiting for review
            AGENT: Front-End - updating the header: part two
            AGENT: Bob: sleeps
            AGENT: Bob (Developer): sleeps
            AGENT: Bob: Ada | sleeps
            AGENT: Ada is working
            """.trimIndent(),
            digest,
        )!!
        assertEquals(
            listOf(
                PhoneBrief.AgentLine("Ada", "moving the price list"),
                PhoneBrief.AgentLine("Juno", "waiting for review"),
                PhoneBrief.AgentLine("Front-End", "updating the header: part two"),
            ),
            variants.agents,
        )

        val more = PhoneBrief.workspace(
            """
            HEADLINE: Team status update.
            AGENT: Ada (Developer) | moving the price list
            AGENT: Juno: idle | queue empty
            AGENT: Front-End — building navigation
            """.trimIndent(),
            digest,
        )!!
        assertEquals(
            listOf(
                PhoneBrief.AgentLine("Ada", "moving the price list"),
                PhoneBrief.AgentLine("Juno", "idle | queue empty"),
                PhoneBrief.AgentLine("Front-End", "building navigation"),
            ),
            more.agents,
        )
    }

    @Test fun aFactInOtherWordsShowsOnce() {
        val b = PhoneBrief.catchUp("HEADLINE: Rosa finished the spring window.\nCHANGE: Rosa has finished the spring window\nCHANGE: Milo reports 14 phones done\nCHANGE: 14 phones done, Milo reports\nNEEDS YOU: Check the window.")!!
        assertEquals(listOf("Milo reports 14 phones done"), b.changes)
        assertTrue(PhoneBrief.similar("the blue paint is late", "Blue paint late"))
        assertFalse(PhoneBrief.similar("the blue paint is late", "the red door is open"))
        assertFalse(PhoneBrief.similar("", "red"))
    }

    @Test fun longAnswersAreCut() {
        val many = "HEADLINE: Much changed.\n" + listOf("paint", "door", "window", "price", "photo", "floor", "roof").joinToString("\n") { "CHANGE: $it finished" }
        assertEquals(5, PhoneBrief.catchUp(many)!!.changes.size)
        val long = PhoneBrief.catchUp("HEADLINE: " + "word ".repeat(200))!!.headline
        assertTrue(long.length <= 241 && long.endsWith("word…"), long)
    }

    @Test fun aLongTextKeepsItsStartAndItsEnd() {
        assertEquals("abc", PhoneBrief.clip("abc", 3))
        val c = PhoneBrief.clip("a".repeat(500) + "b".repeat(500), 300)
        assertEquals("a".repeat(200) + "\n[…]\n" + "b".repeat(100), c)
        assertTrue(PhoneBrief.planPrompt("x".repeat(50_000), 900).length < 2600)
    }

    @Test fun aShortTextGetsNoSummary() {
        assertFalse(PhoneBrief.isSubstantial("Work saved on branch main."))
        assertTrue(PhoneBrief.isSubstantial("x".repeat(240)))
        assertTrue(PhoneBrief.isSubstantial("a\nb\n\nc\nd"))
        assertFalse(PhoneBrief.isSubstantial("a\nb\n\n \nc"))
    }

    @Test fun onlyWhatChangedGoesToTheModel() {
        val before = "AGENT Ada (Dev) status=idle\nIN PROGRESS: Paint (Ada)\nCOMPLETED: Door"
        val now = "AGENT Ada (Dev) status=idle\nCOMPLETED: Paint\nCOMPLETED: Door"
        val p = assertNotNull(PhoneBrief.catchUpPrompt(before, now, "3 hours"))
        assertTrue("IN PROGRESS: Paint (Ada)" in p && "COMPLETED: Paint" in p && "3 hours" in p)
        assertFalse("Door" in p || "status=idle" in p)
        assertNull(PhoneBrief.catchUpPrompt(now, now, "3 hours"))
    }

    @Test fun theRunLogKeepsWhatSaysSomething() {
        assertEquals("I start\n[error] It broke\n[done] Fixed", PhoneBrief.runLog(listOf("narrate" to "I start", "tool" to "ls", "error" to "It broke", "done" to "Fixed")))
        assertEquals(PhoneBrief.Run(listOf("moved the button"), "The run ended with all tests green."), PhoneBrief.run("DID: moved the button\nOUTCOME: The run ended with all tests green."))
    }

    /** Row 502: "exited" says nothing about the result, and the model repeats it as the result. */
    @Test fun aPlainExitDoesNotGoToTheModel() {
        val log = PhoneBrief.runLog(listOf("narrate" to "I painted the door", "done" to "exited"))
        assertEquals("I painted the door", log)
        val prompt = PhoneBrief.runPrompt(log)
        assertFalse("[done]" in prompt)
        assertTrue("OUTCOME: the result of the run in one full sentence of 5 to 14 words, in the words of the log" in prompt)
        assertTrue("[done] exited with code 1" in PhoneBrief.runPrompt(PhoneBrief.runLog(listOf("done" to "exited with code 1"))))
        assertEquals("", PhoneBrief.runLog(listOf("done" to " Exited ")))
    }
}
