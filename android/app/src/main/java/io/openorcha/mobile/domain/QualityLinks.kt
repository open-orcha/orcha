package io.openorcha.mobile.domain

/* Pure link routing for Quality (unit-tested). The phone reads the web portal's own Quality
   addresses (PRD 7.2), so a link copied from the web or a thread opens the same item:
     /qa[?platform=ios|android|web]
     /qa?view=sessions&session=<sid>[&part=<tab>][&sub=run[&finding=<n>]]
     /qa?view=scenarios&scenario=<scid>
     /qa?view=requests&request=<rid>
   and the OS link orcha://qa/<cid>?<same query>.
   Rules agreed for both apps: a view without an item id selects the section only; only
   `platform=` changes a chip; `view=triage` is retired and reads as sessions (web `qaViewOf`);
   an unknown view opens Runs; `finding=<n>` is the 1-based position in the run's findings. */

import java.net.URI
import java.net.URLDecoder

/** The four sections of the Quality screen, in pill order. */
enum class QaSection { Runs, Findings, Drafts, Requests }

/** Where a Quality link lands. */
sealed class QaLinkTarget {
    /** The Quality screen with [section] selected. [platform] sets the Platform chip when not null. */
    data class Section(val section: QaSection, val platform: String? = null) : QaLinkTarget()

    /** Run detail. [part] scrolls to that part (an unknown part opens the top). [checkRun]: `sub=run`, the scenario list. */
    data class Run(val sessionId: String, val part: String? = null, val checkRun: Boolean = false) : QaLinkTarget()

    /** Finding number [number] (1-based) of the run's findings, opened from the run. */
    data class RunFinding(val sessionId: String, val number: Int) : QaLinkTarget()

    /** Draft review; a decided scenario opens read-only. */
    data class Scenario(val scenarioId: String) : QaLinkTarget()

    /** QA request detail. */
    data class Request(val requestId: String) : QaLinkTarget()

    /** The link names an item with an id no item can have: "This item is no longer available". */
    data object Unavailable : QaLinkTarget()
}

/** An OS link: the project it names and where it lands in that project. */
data class QaOsLink(val containerId: String, val target: QaLinkTarget)

object QaLinks {
    private val PLATFORMS = setOf("ios", "android", "web")
    private val ID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    /** True for a portal path of the Quality page (`/qa`, `/qa?…`). */
    fun isQualityPath(path: String): Boolean = path.substringBefore('?').substringBefore('#').trimEnd('/') == "/qa"

    /** The landing for a portal path; null when the path is not a Quality address. */
    fun parse(path: String): QaLinkTarget? = if (isQualityPath(path)) route(query(path.substringAfter('?', ""))) else null

    /** What a link opens, in words, for the link chip in message text (the same words as iOS). */
    fun label(target: QaLinkTarget?): String = when (target) {
        is QaLinkTarget.Run -> "Open QA run"
        is QaLinkTarget.RunFinding -> "Open finding"
        is QaLinkTarget.Scenario -> "Open scenario"
        is QaLinkTarget.Request -> "Open QA request"
        is QaLinkTarget.Section, QaLinkTarget.Unavailable, null -> "Open Quality"
    }

    /** The landing for `orcha://qa/<cid>?<query>`; null for any other link. */
    fun parseOsLink(link: String): QaOsLink? {
        val uri = runCatching { URI(link.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("orcha", ignoreCase = true) || !uri.host.equals("qa", ignoreCase = true)) return null
        val cid = uri.path.orEmpty().trim('/')
        if (cid.isEmpty() || cid.contains('/')) return null
        if (!ID.matches(cid)) return QaOsLink(cid, QaLinkTarget.Unavailable)
        return QaOsLink(cid, route(query(uri.rawQuery.orEmpty())))
    }

    private fun route(q: Map<String, String>): QaLinkTarget {
        val platform = q["platform"]?.lowercase()?.takeIf { it in PLATFORMS }
        return when (q["view"]) {
            null, "sessions", "triage" -> { // no view is the web default: Runs
                val sid = q["session"] ?: return QaLinkTarget.Section(QaSection.Runs, platform)
                if (!ID.matches(sid)) return QaLinkTarget.Unavailable
                val checkRun = q["sub"] == "run"
                val number = q["finding"]?.toIntOrNull()?.takeIf { it >= 1 }
                if (checkRun && number != null) QaLinkTarget.RunFinding(sid, number)
                else QaLinkTarget.Run(sid, part = q["part"]?.takeIf { it.isNotBlank() }, checkRun = checkRun)
            }
            "scenarios" -> item(q["scenario"], QaSection.Drafts, platform) { QaLinkTarget.Scenario(it) }
            "requests" -> item(q["request"], QaSection.Requests, platform) { QaLinkTarget.Request(it) }
            else -> QaLinkTarget.Section(QaSection.Runs, platform)
        }
    }

    private fun item(id: String?, section: QaSection, platform: String?, make: (String) -> QaLinkTarget): QaLinkTarget = when {
        id == null -> QaLinkTarget.Section(section, platform)
        ID.matches(id) -> make(id)
        else -> QaLinkTarget.Unavailable
    }

    private fun query(raw: String): Map<String, String> {
        val text = raw.substringBefore('#')
        if (text.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        text.split('&').forEach { kv ->
            val i = kv.indexOf('=')
            if (i <= 0) return@forEach
            val value = runCatching { URLDecoder.decode(kv.substring(i + 1), "UTF-8") }.getOrDefault(kv.substring(i + 1)).trim()
            if (value.isNotEmpty() && kv.substring(0, i) !in out) out[kv.substring(0, i)] = value
        }
        return out
    }
}
