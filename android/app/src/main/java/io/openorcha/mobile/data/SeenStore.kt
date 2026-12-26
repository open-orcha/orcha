package io.openorcha.mobile.data

import android.content.Context
import io.openorcha.mobile.domain.AwayRule
import io.openorcha.mobile.domain.CatchUpSeen

/** The state of each project at the last look of the person. It stays on this phone: no backup takes this file. */
class SeenStore(context: Context) {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Saves [digest] as seen now. Returns what changed when the person was away. */
    fun look(projectId: String, digest: String, now: Long = System.currentTimeMillis()): CatchUpSeen? {
        val seen = prefs.getString("$DIGEST$projectId", null)
        val away = AwayRule.catchUp(seen, prefs.getLong("$AT$projectId", 0), digest, now)
        prefs.edit().apply { if (seen != digest) putString("$DIGEST$projectId", digest) }.putLong("$AT$projectId", now).apply()
        return away
    }

    fun forgetAllExcept(projectIds: Set<String>) {
        val gone = prefs.all.keys.filter { it != OFFER && it.removePrefix(DIGEST).removePrefix(AT) !in projectIds }
        if (gone.isNotEmpty()) prefs.edit().apply { gone.forEach(::remove) }.apply()
    }

    fun offerHidden(): Boolean = prefs.getBoolean(OFFER, false)

    fun hideOffer() = prefs.edit().putBoolean(OFFER, true).apply()

    companion object {
        internal const val FILE = "orcha_seen"
        private const val DIGEST = "digest_"
        private const val AT = "at_"
        private const val OFFER = "offer_hidden"
    }
}
