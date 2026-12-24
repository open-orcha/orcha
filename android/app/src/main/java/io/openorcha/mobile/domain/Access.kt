package io.openorcha.mobile.domain

import io.openorcha.mobile.data.ActingIdentityDto
import io.openorcha.mobile.data.MeDto

/** The permission grants of the server (`identity_routes.GRANTS`). An owner holds all of them. */
object Grant {
    const val MANAGE_AUTONOMY = "manage_autonomy"
    const val MANAGE_AGENTS = "manage_agents"
    const val ASSIGN_REVIEWERS = "assign_reviewers"
}

/**
 * What the acting person may do in the open project: the one rule for every control (iOS
 * `Domain/Access.swift`, same words). It only makes the screen honest; the server still refuses.
 *
 *  - No sign-in on the server ([trusted] false): nothing is locked by this rule.
 *  - Signed in, but not a member ([identity] null): every write is locked, with the reason.
 *  - A member: a viewer only reads; a grant (or the owner role) opens the management controls.
 */
data class Access(
    val identity: ActingIdentityDto? = null,
    val trusted: Boolean = false,
    /** The paired person's role in the project data. Used only when the server has no sign-in. */
    val pairedRole: String? = null,
) {
    val isViewer: Boolean get() = identity?.memberRole == "viewer"
    val isOwner: Boolean get() = identity?.memberRole == "owner"

    /** Plain member writes: verify, plan decisions, new tasks, comments and chat. */
    val canWrite: Boolean get() = !trusted || (identity != null && !isViewer)

    /**
     * True when a viewer is acting, also on a server without sign-in. Only the controls that had
     * this limit before use it; iOS shows them there (listed platform difference).
     */
    val readsOnly: Boolean get() = !canWrite || (!trusted && pairedRole?.lowercase() == "viewer")

    /** The acting person's role; a non-member counts as a viewer. Null when the server does not say. */
    val actingRole: String? get() = if (trusted) identity?.memberRole ?: "viewer" else pairedRole

    /** Why writes are locked; null when they are allowed. */
    val writeDenialReason: String?
        get() = when {
            canWrite -> null
            identity == null -> "Your GitHub account isn't a member of this project — ask an owner for an invite."
            else -> "Your role in this project is viewer — it's read-only."
        }

    fun holds(grant: String): Boolean = !trusted || isOwner || grant in identity?.grants.orEmpty()

    /** The owner-or-grant rule of the server; a grant never opens a write for a viewer. */
    fun canManage(grant: String): Boolean = canWrite && holds(grant)

    /** Why a management control is locked; null when it is allowed. [action] starts the sentence. */
    fun manageDenialReason(grant: String, action: String): String? = when {
        canManage(grant) -> null
        else -> writeDenialReason ?: needs(grant, action)
    }

    companion object {
        fun of(me: MeDto?, pairedRole: String? = null) = Access(me?.identity, me?.trusted == true, pairedRole)

        fun needs(grant: String, action: String) = "$action needs the owner role or the '${label(grant)}' permission."

        fun label(grant: String) = grant.replace('_', ' ')
    }
}
