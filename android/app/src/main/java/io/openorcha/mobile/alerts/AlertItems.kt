package io.openorcha.mobile.alerts

/* What a needs-you alert is about, and which alerts are new. No Android code, so tests run it
   directly (iPhone: the same rules in NotificationManager.swift). */

import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.domain.needsPlanDecision
import io.openorcha.mobile.domain.needsVerify

/** The screen an alert opens. */
data class AlertTarget(val containerId: String, val kind: Kind, val id: String) {
    enum class Kind { Task, Request }
}

/** One item that waits for the person. [key] = "project|kind|id": it stays the same between checks. */
data class AlertItem(val key: String, val target: AlertTarget, val title: String, val body: String)

/** What one project said in a check: its needs-you items, or null when it did not answer. */
data class ProjectAnswer(val containerId: String, val items: List<AlertItem>?)

/** The items to alert about now, and the new seen list. */
data class AlertChanges(val fresh: List<AlertItem>, val seen: Set<String>)

/** Every key of one project starts with this. */
internal fun projectPrefix(containerId: String) = "$containerId|"

/** Plans to approve, tasks to verify and open requests for the paired person: the Home list's items. */
internal fun alertItems(snap: ContainerSnapshot, stored: StoredContainer): List<AlertItem> {
    val cid = stored.id
    val name = stored.displayName
    val me = stored.humanAgentId ?: resolveHuman(snap, stored)
    fun task(id: String) = AlertTarget(cid, AlertTarget.Kind.Task, id)
    return snap.tasks.filter { it.needsPlanDecision }.map {
        AlertItem("$cid|task|${it.id}|plan", task(it.id), "Plan approval — $name", it.title)
    } + snap.tasks.filter { it.needsVerify }.map {
        AlertItem("$cid|task|${it.id}|verify", task(it.id), "Verify task — $name", it.title)
    } + snap.requests.filter { it.status == "open" && (it.targetId == null || it.targetId == me) }.map {
        AlertItem(
            "$cid|request|${it.id}", AlertTarget(cid, AlertTarget.Kind.Request, it.id),
            "Request for you — $name", it.payload.take(140),
        )
    }
}

/**
 * A project that was paired together with another one has no person stored until it is opened.
 * Match the paired name, else the only human; never guess between several.
 */
private fun resolveHuman(snap: ContainerSnapshot, stored: StoredContainer): String? {
    val humans = snap.agents.filter { it.kind == "human" }
    return (humans.firstOrNull { it.alias == stored.humanAlias } ?: humans.singleOrNull())?.id
}

/**
 * Seen = everything that waits now. A finished item leaves the list, so it alerts again if it
 * comes back. A project that did not answer (its laptop sleeps) says nothing about its items, so
 * what was seen of it stays seen.
 */
internal fun compareAlerts(answers: List<ProjectAnswer>, seen: Set<String>): AlertChanges {
    val items = answers.flatMap { it.items.orEmpty() }
    val silent = answers.filter { it.items == null }.map { projectPrefix(it.containerId) }
    val kept = seen.filter { key -> silent.any(key::startsWith) }
    return AlertChanges(items.filter { it.key !in seen }, items.map { it.key }.toSet() + kept)
}
