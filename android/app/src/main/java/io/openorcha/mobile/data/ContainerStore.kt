package io.openorcha.mobile.data

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class StoredContainer(
    val id: String,
    val displayName: String,
    val baseUrl: String,
    val humanAgentId: String? = null,
    val humanAlias: String? = null,
    /** 0 = never opened. The list and the project the app starts in follow this. */
    val lastOpenedAt: Long = System.currentTimeMillis(),
    /**
     * LAN↔remote failover (iOS `AppModel.swift` parity, e.g. a Tailscale address):
     * a second base URL `refreshSelected()` tries when `baseUrl` doesn't answer,
     * swapping the two on success — symmetric, so it swaps back to LAN once it's
     * reachable again. Absent for connections paired without one (old stored JSON
     * decodes fine — `ignoreUnknownKeys` + this default).
     */
    val remoteBaseUrl: String? = null,
    /**
     * Device-token auth (cloud unification): the per-device bearer token minted by
     * the GitHub sign-in flow (or pasted manually) for a deployment behind the
     * auth perimeter. Absent for an unprotected local server, and for connections
     * paired before this field existed -- old stored JSON decodes fine
     * (`ignoreUnknownKeys` + this default), same pattern as `remoteBaseUrl`.
     */
    val accessToken: String? = null,
    /** How [humanAgentId] was found. Null: by an older app, which could guess the first human of the project. */
    val personSource: PersonSource? = null,
    /**
     * Set when the project was paired with a one-time code. Its addresses then have the form of
     * [PairedAddress], and it never uses another one. Its key is not here: see [ContainerStore.pairedProject].
     */
    val pairing: PairedWith? = null,
) {
    /** [baseUrl] as the person knows it. */
    val shownAddress: String get() = PairedAddress.shown(baseUrl)

    /** Both addresses of the server. After a failover, [remoteBaseUrl] is the first one. */
    val addresses: Set<String> get() = setOfNotNull(baseUrl, remoteBaseUrl?.takeIf { it.isNotBlank() })
}

/** The computer of a paired project: SHA-256 of its certificate (base64url), and this phone's id there. Not secret. */
@Serializable
data class PairedWith(val fingerprint: String, val deviceId: String)

/** How the phone found the person it acts as in a project (`PairedPerson`). */
@Serializable
enum class PersonSource {
    /** A scanned code of this project named them, or they said so. Only they can change it. */
    Confirmed,

    /** By the name from another project. It changes with that name when a new code corrects that project. */
    NameMatch,

    /** The project had no other human, which does not say who holds the phone. */
    OnlyHuman,
}

/**
 * The saved projects. The access token of a cloud project and the key of a paired project are
 * encrypted ([SecretBox]) under their own entry. Backup and device transfer leave this file out
 * (res/xml/backup_rules.xml, data_extraction_rules.xml).
 */
class ContainerStore internal constructor(context: Context, private val box: SecretBox) {
    constructor(context: Context) : this(context, SecretBox.phone)

    internal val resolver: ContentResolver = context.contentResolver
    private val app: Context = context.applicationContext ?: context

    internal fun network(): PhoneNetwork = PhoneNetwork.now(app)

    private val prefs = context.getSharedPreferences("orcha_containers", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    /** The list as it is in the file: without keys, except a token that an older app saved in it. */
    private fun saved(): List<StoredContainer> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(StoredContainer.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    fun load(): List<StoredContainer> {
        val saved = saved()
        val projects = saved.map { if (it.pairing != null) it.copy(accessToken = null) else it.copy(accessToken = secret(it.id) ?: it.accessToken) }
        if (saved.any { it.accessToken != null }) save(projects) // moves the token of an older app into its encrypted entry
        return projects
    }

    /** Returns the projects in the saved order: the last opened one first. */
    fun save(containers: List<StoredContainer>): List<StoredContainer> {
        val before = saved().associateBy { it.id }
        val ordered = containers.distinctBy { it.id }.sortedByDescending { it.lastOpenedAt }.map { keepPairing(it, before[it.id]) }
        val edit = prefs.edit()
        val written = ordered.map { c -> c.copy(accessToken = if (c.pairing == null) edit.putToken(c, before[c.id]) else null) }
        edit.putProjects(written).apply()
        return ordered
    }

    /** Encrypts the token of [c]. Returns what stays in the list: only an old token that this phone can't encrypt. */
    private fun SharedPreferences.Editor.putToken(c: StoredContainer, before: StoredContainer?): String? {
        val token = c.accessToken?.takeIf { it.isNotBlank() }
        val now = secret(c.id)
        if (token == now) return null // also: an entry that can't be read now stays for a later try
        if (token == null) return null.also { remove(SECRET + c.id) }
        val closed = close(c.id, token) ?: return token.takeIf { it == before?.accessToken }
        putString(SECRET + c.id, closed)
        return null
    }

    private fun SharedPreferences.Editor.putProjects(projects: List<StoredContainer>) = apply {
        putString(KEY, json.encodeToString(ListSerializer(StoredContainer.serializer()), projects))
        val ids = projects.map { it.id }.toSet()
        for (prefix in listOf(SECRET, PROBLEM)) {
            prefs.all.keys.filter { it.startsWith(prefix) && it.removePrefix(prefix) !in ids }.forEach(::remove)
        }
    }

    private fun secret(id: String): String? {
        val closed = prefs.getString(SECRET + id, null) ?: return null
        return opened[closed] ?: box.open(id, closed)?.also { opened[closed] = it }
    }

    private fun close(id: String, secret: String): String? = box.close(id, secret)?.also { opened[it] = secret }

    /**
     * Saves a project that was just paired with a code: its address, certificate and key in one step,
     * or nothing at all (null). The only way to change them.
     */
    internal fun savePairing(container: StoredContainer, key: String): List<StoredContainer>? {
        val paired = container.copy(accessToken = null)
        if (paired.pairing == null || !paired.addresses.all { isAddressOf(paired.id, it) }) return null
        val closed = close(paired.id, key) ?: return null
        val others = load().filterNot { it.id == paired.id }
        val done = prefs.edit().putString(SECRET + paired.id, closed).remove(PROBLEM + paired.id)
            .putProjects((listOf(paired) + saved().filterNot { it.id == paired.id }).sortedByDescending { it.lastOpenedAt }).commit()
        return if (done) (listOf(paired) + others).sortedByDescending { it.lastOpenedAt } else null
    }

    /** The address, certificate and key for the calls of a project that was paired with a code; null for any other. */
    internal fun pairedProject(id: String): PairedProject? {
        val project = saved().firstOrNull { it.id == id } ?: return null
        val pairing = project.pairing ?: return null
        return PairedProject(id, project.addresses.map(PairedAddress::shown).toSet(), pairing.fingerprint, secret(id))
    }

    internal fun problems(): Map<String, PairProblem> = prefs.all.keys.filter { it.startsWith(PROBLEM) }.mapNotNull { name ->
        PairProblem.entries.firstOrNull { it.name == prefs.getString(name, null) }?.let { name.removePrefix(PROBLEM) to it }
    }.toMap()

    internal fun saveProblem(id: String, problem: PairProblem?) {
        prefs.edit().putString(PROBLEM + id, problem?.name).apply()
    }

    fun upsert(container: StoredContainer): List<StoredContainer> =
        save(listOf(container) + load().filterNot { it.id == container.id })

    fun remove(id: String): List<StoredContainer> {
        val next = load().filterNot { it.id == id }
        save(next)
        return next
    }

    /**
     * Cloud multi-project: disconnecting a project removes its whole server connection —
     * every project of that server (matching iOS `ContainerStore.removeConnection(of:)`).
     */
    fun removeConnection(id: String): List<StoredContainer> {
        val next = removeConnectionFrom(load(), id)
        save(next)
        return next
    }

    /** Rename is LOCAL ONLY (flow 04): edits the phone's display name, never the server. */
    fun rename(id: String, displayName: String): List<StoredContainer> {
        val next = load().map { if (it.id == id) it.copy(displayName = displayName) else it }
        save(next)
        return next
    }

    /**
     * Settings "Add remote…" (iOS §6 parity): set/clear the failover address for one
     * container. `url = null` clears it — the card goes back to LAN-only.
     */
    fun setRemoteUrl(id: String, url: String?): List<StoredContainer> {
        val next = load().map { c ->
            if (c.id != id) c
            else c.copy(remoteBaseUrl = url?.let { if (c.pairing != null) PairedAddress.of(id, PairedAddress.parse(PairedAddress.shown(it))) else it })
        }
        save(next)
        return next
    }

    /**
     * Device-token auth: persist (or clear, `token = null`/blank) the per-device
     * bearer token for one container -- set after a successful GitHub sign-in
     * round-trip, or by the Settings "Sign in again" manual-entry fallback.
     */
    fun setAccessToken(id: String, token: String?): List<StoredContainer> {
        val normalized = token?.trim()?.takeIf { it.isNotEmpty() }
        val next = load().map { if (it.id == id) it.copy(accessToken = normalized) else it }
        save(next)
        return next
    }

    /** Theme setting (foundations §7): Auto (default) / Light / Dark, applied instantly. */
    fun loadThemeMode(): String = prefs.getString(THEME_KEY, "auto") ?: "auto"

    fun saveThemeMode(mode: String) {
        prefs.edit().putString(THEME_KEY, mode).apply()
    }

    /**
     * Design/skin setting, portal + iOS parity (Settings → Appearance §3): classic
     * (default) / swiss / minimal, applied instantly. Stores the same literal scalar
     * the web's localStorage "orcha:skin" and iOS's `SkinMode` raw value use.
     */
    fun loadSkinMode(): String = prefs.getString(SKIN_KEY, "classic") ?: "classic"

    fun saveSkinMode(skin: String) {
        prefs.edit().putString(SKIN_KEY, skin).apply()
    }

    /** "Needs-you alerts" (Settings, Notifications): off until the person turns it on. */
    fun loadAlertsEnabled(): Boolean = prefs.getBoolean(ALERTS_KEY, false)

    fun saveAlertsEnabled(on: Boolean) {
        prefs.edit().putBoolean(ALERTS_KEY, on).apply()
    }

    /** Keys of the needs-you items that were already alerted about or shown in the open app. */
    fun loadSeenAlerts(): Set<String> = prefs.getStringSet(SEEN_ALERTS_KEY, null).orEmpty().toSet()

    fun saveSeenAlerts(keys: Set<String>) {
        prefs.edit().putStringSet(SEEN_ALERTS_KEY, keys).apply()
    }

    companion object {
        private const val KEY = "containers"
        private const val SECRET = "secret."
        private const val PROBLEM = "pair_problem."

        /** Decrypted entries of this process: the Keystore needs some milliseconds for each. */
        private val opened = ConcurrentHashMap<String, String>()

        private fun isAddressOf(id: String, url: String) = PairedAddress.projectOf(url) == id

        /**
         * A project that was paired with a code keeps its computer, whatever a caller has in hand: an
         * older copy, an older code or an answer. An address in another form (`http://`) never gets in.
         */
        private fun keepPairing(c: StoredContainer, before: StoredContainer?): StoredContainer {
            val pairing = before?.pairing ?: return if (c.pairing != null) c.copy(accessToken = null) else c
            return c.copy(
                pairing = pairing,
                accessToken = null,
                baseUrl = c.baseUrl.takeIf { isAddressOf(c.id, it) } ?: before.baseUrl,
                remoteBaseUrl = c.remoteBaseUrl?.takeIf { isAddressOf(c.id, it) },
            )
        }
        private const val THEME_KEY = "theme_mode"
        private const val SKIN_KEY = "skin_mode"
        private const val ALERTS_KEY = "needs_you_alerts"
        private const val SEEN_ALERTS_KEY = "seen_alerts"

        /**
         * Pure removal rule for [removeConnection]: drops every project of [id]'s server. After a
         * failover one project can use the remote address and another the local one. A project that
         * stays would bring the whole server back at the next read of its project list.
         */
        internal fun removeConnectionFrom(all: List<StoredContainer>, id: String): List<StoredContainer> {
            var gone = all.filter { it.id == id }
            while (true) {
                val addresses = gone.flatMap { it.addresses }.toSet()
                val next = all.filter { it.id == id || it.addresses.any(addresses::contains) }
                if (next.size == gone.size) return all - next.toSet()
                gone = next
            }
        }
    }
}
