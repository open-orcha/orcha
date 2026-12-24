package io.openorcha.mobile.domain

import io.openorcha.mobile.data.ActingIdentityDto
import io.openorcha.mobile.data.MeDto
import io.openorcha.mobile.data.ProjectMemberDto
import io.openorcha.mobile.data.ProjectMembersResponse
import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The one permission rule, for each role (the same cases as iOS `AccessTests.swift`). */
class AccessTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val all = listOf(Grant.MANAGE_AUTONOMY, Grant.MANAGE_AGENTS, Grant.ASSIGN_REVIEWERS)
    private fun member(role: String, vararg grants: String) = Access(ActingIdentityDto("h1", "kai", role, grants.toList()), trusted = true)

    @Test fun withoutSignInNothingIsLocked() {
        for (access in listOf(Access(), Access.of(null), Access.of(json.decodeFromString<MeDto>("""{"identity":null,"trusted":false}""")))) {
            assertTrue(access.canWrite)
            assertNull(access.writeDenialReason)
            assertTrue(all.all(access::canManage))
            assertNull(access.manageDenialReason(Grant.MANAGE_AUTONOMY, "X"))
            assertFalse(access.readsOnly)
        }
    }

    @Test fun withoutSignInAViewerKeepsOnlyTheLimitsFromBefore() {
        val viewer = Access.of(null, pairedRole = "viewer")
        assertTrue(viewer.readsOnly)
        assertTrue(viewer.canWrite)
        assertNull(viewer.writeDenialReason)
        assertFalse(Access.of(null, pairedRole = "member").readsOnly)
        // With sign-in the server's answer counts, not the project data.
        assertFalse(member("member").copy(pairedRole = "viewer").readsOnly)
    }

    @Test fun aNonMemberIsLockedWithTheReason() {
        val access = Access.of(json.decodeFromString<MeDto>("""{"identity":null,"trusted":true}"""))
        assertFalse(access.canWrite)
        assertTrue(access.readsOnly)
        assertTrue(all.none(access::canManage))
        val reason = "Your GitHub account isn't a member of this project — ask an owner for an invite."
        assertEquals(reason, access.writeDenialReason)
        assertEquals(reason, access.manageDenialReason(Grant.MANAGE_AGENTS, "X"))
    }

    @Test fun aGrantNeverOpensAWriteForAViewer() {
        val access = member("viewer", Grant.MANAGE_AUTONOMY)
        assertTrue(access.holds(Grant.MANAGE_AUTONOMY))
        assertFalse(access.canManage(Grant.MANAGE_AUTONOMY))
        assertEquals("Your role in this project is viewer — it's read-only.", access.writeDenialReason)
        assertEquals(access.writeDenialReason, access.manageDenialReason(Grant.MANAGE_AUTONOMY, "X"))
    }

    @Test fun aPlainMemberWritesButManagesNothing() {
        val access = member("member")
        assertTrue(access.canWrite)
        assertNull(access.writeDenialReason)
        assertTrue(all.none(access::canManage))
        assertEquals(
            "Changing agent wakes needs the owner role or the 'manage autonomy' permission.",
            access.manageDenialReason(Grant.MANAGE_AUTONOMY, "Changing agent wakes"),
        )
    }

    @Test fun aGrantOpensOnlyItsOwnControl() {
        val access = Access.of(
            json.decodeFromString<MeDto>("""{"trusted":true,"identity":{"agent_id":"x","member_role":"member","grants":["manage_agents"]}}"""),
        )
        assertTrue(access.canManage(Grant.MANAGE_AGENTS))
        assertNull(access.manageDenialReason(Grant.MANAGE_AGENTS, "X"))
        assertFalse(access.canManage(Grant.MANAGE_AUTONOMY))
        assertFalse(access.canManage(Grant.ASSIGN_REVIEWERS))
    }

    @Test fun anOwnerHoldsEveryGrant() {
        val access = member("owner")
        assertTrue(access.isOwner)
        assertTrue(all.all(access::canManage))
    }

    @Test fun projectSettingsFollowTheSignedInPersonAndElseTheRoster() {
        val roster = ProjectMembersResponse(listOf(ProjectMemberDto("max", "member", listOf(Grant.MANAGE_AGENTS)), ProjectMemberDto("mia", "member")))
        val off = Access()
        assertTrue(ProjectAuthority.can(off, roster, "max", Grant.MANAGE_AGENTS))
        assertFalse(ProjectAuthority.can(off, roster, "max", Grant.MANAGE_AUTONOMY))
        assertFalse(ProjectAuthority.can(off, roster, "mia", Grant.MANAGE_AGENTS))
        assertTrue(ProjectAuthority.can(off, null, "mia", Grant.MANAGE_AGENTS))
        // With sign-in: the roster of a person who is not a member never loads. That is not "open".
        assertFalse(ProjectAuthority.can(Access(trusted = true), null, "mia", Grant.MANAGE_AGENTS))
        assertTrue(ProjectAuthority.can(member("member", Grant.MANAGE_AGENTS), roster, "mia", Grant.MANAGE_AGENTS))
        assertFalse(ProjectAuthority.can(member("owner"), roster, null, Grant.MANAGE_AGENTS))
    }

    @Test fun aLockedSettingGivesOnlyATrueReason() {
        fun reason(access: Access) = ProjectAuthority.denial(access, Grant.MANAGE_AUTONOMY, "This", withoutSignIn = "Ask an owner.")
        assertEquals("Ask an owner.", reason(Access()))
        assertEquals("This needs the owner role or the 'manage autonomy' permission.", reason(member("member")))
        // An owner's role is never the reason (no paired person yet).
        assertNull(reason(member("owner")))
    }
}
