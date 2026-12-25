package io.openorcha.mobile.domain

import io.openorcha.mobile.data.WorkflowDetailDto

/* Edits on top of the newest workflow. A sheet stays open while other people also save, so it keeps only
   what this person changed; everything else follows the newest answer of the server and is never sent back. */

/** What the person changed in "Workflow settings". */
data class SettingsEdit(private val typed: Map<Field, String> = emptyMap()) {
    enum class Field { Title, Goal, Mode, TaskLimit, RoundLimit, Turns }

    fun value(w: WorkflowDetailDto, field: Field): String = typed[field] ?: saved(w, field)

    /** A field that is back at the saved value is no change any more. */
    fun with(w: WorkflowDetailDto, field: Field, text: String): SettingsEdit =
        SettingsEdit(if (text == saved(w, field)) typed - field else typed + (field to text))

    private fun saved(w: WorkflowDetailDto, field: Field): String = when (field) {
        Field.Title -> w.title
        Field.Goal -> w.goal
        Field.Mode -> w.executionMode
        Field.TaskLimit -> w.taskLimit.toString()
        Field.RoundLimit -> w.roundLimit.toString()
        Field.Turns -> w.turnAllowance.toString()
    }
}

/** The ticks and unticks of one person in "Edit prerequisites". One that another person added stays until this person unticks it. */
data class PrerequisiteEdit(private val added: List<String> = emptyList(), private val unticked: Set<String> = emptySet()) {
    fun on(saved: List<String>): List<String> = saved.filter { it !in unticked } + added.filter { it !in saved }

    fun toggle(saved: List<String>, id: String): PrerequisiteEdit =
        if (id in on(saved)) PrerequisiteEdit(added - id, if (id in saved) unticked + id else unticked)
        else PrerequisiteEdit(if (id in saved) added else added + id, unticked - id)
}

/** At most [limit] characters as the server counts them (code points), so an emoji counts once and is never cut in half. */
fun String.cutTo(limit: Int): String =
    if (codePointCount(0, length) <= limit) this else substring(0, offsetByCodePoints(0, limit))
