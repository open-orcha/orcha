package io.openorcha.mobile.domain

import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.PersonSource
import io.openorcha.mobile.data.StoredContainer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class PairedPersonTest {
    private val operator = AgentDto(id = "op", alias = "operator", kind = "human")
    private val kedar = AgentDto(id = "ke", alias = "Kedar", kind = "human")
    private val alex = AgentDto(id = "al", alias = "Alex", kind = "human")
    private val robot = AgentDto(id = "ai", alias = "Kedar", kind = "ai")

    private fun snap(vararg agents: AgentDto) = ContainerSnapshot(ContainerDto(id = "beta", name = "Beta"), agents = agents.toList())
    private fun project(id: String, person: AgentDto? = null, name: String? = person?.alias, source: PersonSource? = null, url: String = "http://a", remote: String? = null) =
        StoredContainer(id, id, url, humanAgentId = person?.id, humanAlias = name, remoteBaseUrl = remote, personSource = source)

    private fun personOf(stored: StoredContainer, snapshot: ContainerSnapshot, vararg paired: StoredContainer) =
        PairedPerson.withPerson(stored, snapshot, paired.toList() + stored).humanAgentId

    @Test fun theNameFromThePairingWinsOverTheFirstHuman() {
        val found = PairedPerson.withPerson(project("beta", name = "Kedar"), snap(robot, operator, kedar), emptyList())
        assertEquals("ke", found.humanAgentId)
        assertEquals(PersonSource.NameMatch, found.personSource)
    }

    @Test fun theOnlyHumanNeedsNoName() {
        val found = PairedPerson.withPerson(project("beta", name = "Kedar"), snap(robot, operator), emptyList())
        assertEquals("op", found.humanAgentId)
        assertEquals("operator", found.humanAlias)
        assertEquals(PersonSource.OnlyHuman, found.personSource)
    }

    @Test fun severalPeopleAndNoMatchIsNobody() {
        val stored = project("beta", name = "Kedar")
        assertSame(stored, PairedPerson.withPerson(stored, snap(operator, alex), emptyList()))
        assertNull(personOf(project("beta"), snap(operator, kedar)))
        assertNull(personOf(stored, snap(robot)))
    }

    @Test fun aRetiredPersonIsNotChosen() {
        val retired = kedar.copy(terminatedAt = "2026-12-01T00:00:00Z")
        assertNull(personOf(project("beta", name = "Kedar"), snap(retired, operator, alex)))
        assertEquals("op", personOf(project("beta", name = "Kedar"), snap(retired, operator)))
    }

    @Test fun aSavedPersonStays() {
        val stored = project("beta", operator)
        assertSame(stored, PairedPerson.withPerson(stored, snap(operator, kedar), listOf(project("alpha", kedar))))
    }

    @Test fun aProjectWithNoNameUsesTheNameOfTheSameServer() {
        val alpha = project("alpha", kedar.copy(id = "ke-alpha"))
        assertEquals("ke", personOf(project("beta"), snap(operator, kedar), alpha))
        assertNull(personOf(project("beta"), snap(operator, kedar), alpha.copy(baseUrl = "http://other")))
        // Alpha answers on its second address now; it is still the same server.
        val moved = alpha.copy(baseUrl = "http://tail", remoteBaseUrl = "http://a")
        assertEquals("ke", personOf(project("beta", remote = "http://tail"), snap(operator, kedar), moved))
    }

    @Test fun twoNamesThatBothFitDecideNothing() {
        assertNull(personOf(project("gamma"), snap(operator, kedar), project("alpha", kedar), project("beta", operator)))
    }

    @Test fun theOnlyHumanOfAnotherProjectIsNotAName() {
        assertNull(personOf(project("beta"), snap(operator, kedar), project("alpha", operator, source = PersonSource.OnlyHuman)))
    }

    @Test fun aConfirmedNameWinsOverAnOldGuess() {
        val alpha = project("alpha", kedar, source = PersonSource.Confirmed)
        assertEquals("ke", personOf(project("gamma"), snap(operator, kedar), alpha, project("beta", operator)))
    }

    // ---- A new code corrects the name (the whole path: PairingPersonTest) ----

    @Test fun onlyTheNameThatWasWrongIsCorrected() {
        val before = project("alpha", operator, source = PersonSource.Confirmed)
        val now = project("alpha", kedar, source = PersonSource.Confirmed)
        val opened = project("beta", operator, source = PersonSource.NameMatch)
        val notOpened = project("gamma", name = "operator")
        val others = listOf(
            opened, notOpened,
            project("other-name", alex, source = PersonSource.NameMatch),
            project("only-human", operator, source = PersonSource.OnlyHuman),
            project("older-app", operator), // asked about on its own screen
        )
        val expected = listOf("beta", "gamma").map { project(it, name = "Kedar") }
        assertEquals(expected, PairedPerson.corrected(others, before, now))
        assertEquals(expected, PairedPerson.corrected(others, before.copy(personSource = null), now))
        // Not wrong: another project confirms it, it did not come from here, or it is the same name.
        val confirmed = project("delta", operator, source = PersonSource.Confirmed)
        assertEquals(emptyList(), PairedPerson.corrected(others + confirmed, before, now))
        for (source in listOf(PersonSource.NameMatch, PersonSource.OnlyHuman)) {
            assertEquals(emptyList(), PairedPerson.corrected(others, before.copy(personSource = source), now))
        }
        assertEquals(emptyList(), PairedPerson.corrected(others, project("alpha", name = "operator"), now))
        assertEquals(emptyList(), PairedPerson.corrected(others, null, now))
        assertEquals(emptyList(), PairedPerson.corrected(others, before, before))
    }

    @Test fun aNameMatchStaysInEveryRefresh() {
        val beta = project("beta", operator, source = PersonSource.NameMatch)
        val alpha = project("alpha", kedar, source = PersonSource.Confirmed)
        assertSame(beta, PairedPerson.withPerson(beta, snap(operator, kedar), listOf(alpha, beta)))
    }

    @Test fun aScannedPersonStaysAfterACodeOfAnotherProject() {
        val beta = project("beta", operator, source = PersonSource.Confirmed)
        val alpha = project("alpha", kedar, source = PersonSource.Confirmed)
        assertSame(beta, PairedPerson.withPerson(beta, snap(operator, kedar), listOf(alpha, beta)))
    }

    // ---- A person that an older app saved ----

    private fun ask(stored: StoredContainer, snapshot: ContainerSnapshot, vararg paired: StoredContainer) =
        PairedPerson.toConfirm(stored, snapshot, paired.toList() + stored).map { it.alias }

    @Test fun anOldGuessIsAskedAbout() {
        assertEquals(listOf("Kedar"), ask(project("beta", operator), snap(operator, kedar, alex), project("alpha", kedar)))
    }

    @Test fun aPersonThatIsNotTheFirstHumanWasNoGuess() {
        assertEquals(emptyList(), ask(project("beta", kedar), snap(operator, kedar), project("alpha", operator)))
    }

    @Test fun noQuestionWithoutAnotherNameInTheProject() {
        assertEquals(emptyList(), ask(project("beta", operator), snap(operator, alex), project("alpha", kedar)))
        assertEquals(emptyList(), ask(project("beta", operator), snap(operator, kedar)))
        assertEquals(emptyList(), ask(project("beta"), snap(operator, kedar), project("alpha", kedar)))
    }

    @Test fun oneAnswerEndsTheQuestion() {
        val beta = project("beta", operator)
        val alpha = project("alpha", kedar)
        assertEquals(emptyList(), ask(PairedPerson.acting(beta, operator, PersonSource.Confirmed), snap(operator, kedar), alpha))
        val changed = PairedPerson.acting(beta, kedar, PersonSource.Confirmed)
        assertEquals("ke" to "Kedar", changed.humanAgentId to changed.humanAlias)
        assertEquals(emptyList(), ask(changed, snap(operator, kedar), alpha))
    }
}
