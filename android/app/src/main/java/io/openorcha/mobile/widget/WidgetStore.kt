package io.openorcha.mobile.widget

import android.content.Context
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.domain.needsPlanDecision
import io.openorcha.mobile.domain.needsVerify
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

@Serializable
data class WidgetAgent(val alias: String, val status: String)

/** What the last read of one project said, for the Home Screen widgets (iPhone: `WidgetWorkspace`). */
@Serializable
data class WidgetRecord(
    val verify: Int = 0,
    val plans: Int = 0,
    val requests: Int = 0,
    /** AI agents only. */
    val agents: List<WidgetAgent> = emptyList(),
    /** Made on the phone while the app is open. Null on most phones: the block is absent. */
    val headline: String? = null,
    /** When the phone made [headline]. An old one says nothing about today. */
    val headlineAt: Long = 0,
    /** The time of the last read that worked. */
    val readAt: Long = 0,
    val signedOut: Boolean = false,
) {
    val needsYou: Int get() = verify + plans + requests
}

/** One saved record for each project. A read that fails changes no number. */
internal class WidgetStore(context: Context) {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(): Map<String, WidgetRecord> = prefs.getString(KEY, null)
        ?.let { raw -> runCatching { json.decodeFromString(serializer, raw) }.getOrNull() }
        .orEmpty()

    /** Returns true when the widgets have something new to show. */
    fun update(change: (Map<String, WidgetRecord>) -> Map<String, WidgetRecord>): Boolean = synchronized(LOCK) {
        val before = load()
        val after = change(before)
        if (after == before) return false
        prefs.edit().putString(KEY, json.encodeToString(serializer, after)).apply()
        true
    }

    companion object {
        internal const val FILE = "orcha_widgets"
        private const val KEY = "projects"
        private val LOCK = Any()
        private val json = Json { ignoreUnknownKeys = true }
        private val serializer = MapSerializer(String.serializer(), WidgetRecord.serializer())
    }
}

internal object WidgetRules {
    /** The open project loads every few seconds: the time alone is saved one time each minute. */
    const val TIME_STEP_MS = 60_000L

    /** A new headline is made after this time, and an older one than [HEADLINE_LIFE_MS] is not shown. */
    const val HEADLINE_STEP_MS = 30 * 60_000L
    const val HEADLINE_LIFE_MS = 24 * 60 * 60_000L

    /** What counts: tasks to verify, plans to approve and open requests for [stored]'s person or for nobody. */
    fun record(snap: ContainerSnapshot, stored: StoredContainer, previous: WidgetRecord?, now: Long): WidgetRecord {
        val verify = snap.tasks.count { it.needsVerify }
        val plans = snap.tasks.count { it.needsPlanDecision }
        val requests = snap.requests.count { it.status == "open" && (it.targetId == null || it.targetId == stored.humanAgentId) }
        // A headline that was made for other numbers can say the opposite of these.
        val same = previous?.takeIf { it.verify == verify && it.plans == plans && it.requests == requests }
        val next = WidgetRecord(
            verify = verify,
            plans = plans,
            requests = requests,
            agents = snap.agents.filter { it.kind == "ai" }.map { WidgetAgent(it.alias, it.status ?: "idle") },
            headline = same?.headline,
            headlineAt = same?.headlineAt ?: 0,
            readAt = now,
        )
        val sameNumbers = previous != null && next.copy(readAt = previous.readAt) == previous
        return if (sameNumbers && now - previous!!.readAt in 0 until TIME_STEP_MS) previous else next
    }

    /** The project opened last that has saved numbers, and what waits in the other ones of the 8 opened last. */
    fun shown(projects: List<StoredContainer>, records: Map<String, WidgetRecord>, now: Long = System.currentTimeMillis()): WidgetState {
        val main = projects.firstOrNull { it.id in records } ?: return WidgetState()
        val others = projects.take(8).filter { it.id != main.id }.sumOf { records[it.id]?.needsYou ?: 0 }
        return WidgetState(main.id, main.displayName, records.getValue(main.id).let { if (now - it.headlineAt < HEADLINE_LIFE_MS) it else it.copy(headline = null) }, others)
    }
}

/** What both widgets draw. [record] null = no project has saved numbers. */
internal data class WidgetState(
    val projectId: String? = null,
    val name: String = "Embodent",
    val record: WidgetRecord? = null,
    val others: Int = 0,
)
