package io.openorcha.mobile.domain

import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.PersonSource
import io.openorcha.mobile.data.StoredContainer

/**
 * Who the phone acts as in a project: the one rule for every screen that needs it.
 *
 * One pairing stores every project of a server, but the scanned code names the person of one
 * project only. In the others the same person is found by name, else the project's only human
 * (iPhone: `AppModel.refresh()`). With several people and no match there is no person: an action
 * then says that the identity is missing. Never guess, because answers go out under that name.
 */
object PairedPerson {
    /** The people who can act in this project now, in the server's order. */
    private fun people(snapshot: ContainerSnapshot): List<AgentDto> =
        snapshot.agents.filter { it.kind == "human" && it.terminatedAt == null }

    /** [stored] with its person filled in; no match changes nothing, and a saved person always stays. */
    fun withPerson(stored: StoredContainer, snapshot: ContainerSnapshot, paired: List<StoredContainer>): StoredContainer {
        if (stored.humanAgentId != null) return stored
        val people = people(snapshot)
        val names = stored.humanAlias?.let(::setOf) ?: namesOnSameServer(stored, paired)
        // Two people that both fit (one name can be an older app's guess) decide nothing.
        people.singleOrNull { it.alias in names }?.let { return acting(stored, it, PersonSource.NameMatch) }
        val only = people.singleOrNull() ?: return stored
        return acting(stored, only, PersonSource.OnlyHuman)
    }

    /** [stored] acting as [person], who was found by [source]. */
    fun acting(stored: StoredContainer, person: AgentDto, source: PersonSource): StoredContainer =
        stored.copy(humanAgentId = person.id, humanAlias = person.alias, personSource = source)

    /**
     * The projects of [others] (same server) that took a wrong name from this project, with the right
     * one: [before] = this project as it was, [now] = after its own code or an answer named another
     * person. They find their person again at the next open.
     *
     * No correction when this project took its own name from another one, or when a third project
     * confirms the old name: then the phone has two names on this server, and both are right.
     */
    fun corrected(others: List<StoredContainer>, before: StoredContainer?, now: StoredContainer): List<StoredContainer> {
        val wrong = before?.takeIf { it.humanAgentId != null }?.humanAlias ?: return emptyList()
        val namedItself = before.personSource == PersonSource.Confirmed || before.personSource == null
        if (!namedItself || now.personSource != PersonSource.Confirmed || wrong == now.humanAlias) return emptyList()
        if (others.any { it.personSource == PersonSource.Confirmed && it.humanAlias == wrong }) return emptyList()
        return others
            .filter { it.humanAlias == wrong && (it.humanAgentId == null || it.personSource == PersonSource.NameMatch) }
            .map { it.copy(humanAgentId = null, humanAlias = now.humanAlias, personSource = null) }
    }

    /** The other projects of [stored]'s server. */
    fun onSameServer(stored: StoredContainer, paired: List<StoredContainer>): List<StoredContainer> {
        val here = addresses(stored)
        return paired.filter { it.id != stored.id && addresses(it).any(here::contains) }
    }

    /** The names this phone uses in the server's other projects: the confirmed ones, else what is saved. */
    private fun namesOnSameServer(stored: StoredContainer, paired: List<StoredContainer>): Set<String> =
        names(stored, paired) { it == PersonSource.Confirmed }.ifEmpty {
            // "The only human there" is not a name of the person who holds the phone.
            names(stored, paired) { it != PersonSource.OnlyHuman }
        }

    private fun names(stored: StoredContainer, paired: List<StoredContainer>, counts: (PersonSource?) -> Boolean): Set<String> =
        onSameServer(stored, paired).filter { counts(it.personSource) }.mapNotNull { it.humanAlias }.toSet()

    // A project that moved to its second address still belongs to the same server.
    private fun addresses(stored: StoredContainer): Set<String> =
        setOfNotNull(stored.baseUrl, stored.remoteBaseUrl?.takeIf { it.isNotBlank() })

    /**
     * A saved person that can be wrong: older apps saved the FIRST human of a project with several
     * people, and a name match follows a name that another project's code gave. When the phone uses
     * another name on the same server, and a person here has it, the app asks instead of choosing.
     *
     * Empty = nothing to ask. Else the other people in this project whose name the phone uses.
     */
    fun toConfirm(stored: StoredContainer, snapshot: ContainerSnapshot, paired: List<StoredContainer>): List<AgentDto> {
        if (stored.humanAgentId == null || stored.personSource == PersonSource.Confirmed) return emptyList()
        // Not a name match = an older app may have guessed, and its guess was always the first human.
        val first = snapshot.agents.firstOrNull { it.kind == "human" }?.id
        if (stored.personSource != PersonSource.NameMatch && first != stored.humanAgentId) return emptyList()
        // Every name counts here, not only the confirmed ones: a new code must not end the question.
        val names = names(stored, paired) { it != PersonSource.OnlyHuman }
        return people(snapshot).filter { it.id != stored.humanAgentId && it.alias in names }
    }
}
