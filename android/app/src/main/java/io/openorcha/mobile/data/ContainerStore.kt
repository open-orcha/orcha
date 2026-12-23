package io.openorcha.mobile.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class StoredContainer(
    val id: String,
    val displayName: String,
    val baseUrl: String,
    val humanAgentId: String? = null,
    val humanAlias: String? = null,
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
)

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

class ContainerStore(context: Context) {
    private val prefs = context.getSharedPreferences("orcha_containers", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<StoredContainer> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(StoredContainer.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    fun save(containers: List<StoredContainer>) {
        val ordered = containers.distinctBy { it.id }.sortedByDescending { it.lastOpenedAt }
        prefs.edit()
            .putString(KEY, json.encodeToString(ListSerializer(StoredContainer.serializer()), ordered))
            .apply()
    }

    fun upsert(container: StoredContainer): List<StoredContainer> {
        val next = listOf(container) + load().filterNot { it.id == container.id }
        save(next)
        return next
    }

    fun remove(id: String): List<StoredContainer> {
        val next = load().filterNot { it.id == id }
        save(next)
        return next
    }

    /**
     * Cloud multi-project: disconnecting a project removes its whole server connection —
     * every project sharing the same base URL (matching iOS `ContainerStore.removeConnection(of:)`).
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
        val next = load().map { if (it.id == id) it.copy(remoteBaseUrl = url) else it }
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
        private const val THEME_KEY = "theme_mode"
        private const val SKIN_KEY = "skin_mode"
        private const val ALERTS_KEY = "needs_you_alerts"
        private const val SEEN_ALERTS_KEY = "seen_alerts"

        /** Pure removal rule for [removeConnection]: drops every project sharing [id]'s base URL. */
        internal fun removeConnectionFrom(all: List<StoredContainer>, id: String): List<StoredContainer> {
            val base = all.firstOrNull { it.id == id }?.baseUrl ?: return all
            return all.filterNot { it.baseUrl == base }
        }
    }
}
