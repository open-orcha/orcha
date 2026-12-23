package io.openorcha.mobile.alerts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import io.openorcha.mobile.MainActivity
import io.openorcha.mobile.R
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.StoredContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/**
 * "Needs you" alerts, made on the phone: no server push. [AlertCheckWorker] asks every paired
 * project what waits for the person and posts one alert for each new item. A tap opens that
 * task or request (iPhone: `NotificationCoordinator`).
 */
internal class NeedsYouAlerts(
    private val context: Context,
    private val store: ContainerStore = ContainerStore(context),
    private val fetch: suspend (baseUrl: String, container: StoredContainer) -> ContainerSnapshot = ::fetchForAlerts,
) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    /** Android shows nothing from this app: no permission, or the app's or the channel's switch is off. */
    fun blocked(): Boolean {
        createChannel()
        return !manager.areNotificationsEnabled() ||
            manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE
    }

    /** Off also takes the posted alerts away: no later check would clear them. */
    fun setEnabled(on: Boolean) {
        store.saveAlertsEnabled(on)
        if (on) {
            AlertCheckWorker.schedule(context)
        } else {
            AlertCheckWorker.cancel(context)
            clear { true }
        }
    }

    /**
     * Checks every paired project one time. Nothing alerts while the app is open (Home shows the
     * items) or while Android blocks alerts; those items stay new for the next check.
     */
    suspend fun check() {
        if (!store.loadAlertsEnabled() || AppScreen.open || blocked()) return
        val seenBefore = store.loadSeenAlerts()
        val boxes = store.load()
        val answers = boxes.map { stored ->
            // The same person uses every project of one server; only an opened project stores the name.
            val alias = stored.humanAlias ?: boxes.firstOrNull { it.baseUrl == stored.baseUrl && it.humanAlias != null }?.humanAlias
            ProjectAnswer(stored.id, snapshotOf(stored)?.let { alertItems(it, stored.copy(humanAlias = alias)) })
        }
        synchronized(LOCK) {
            // The person opened the app, turned alerts off or removed a project while the answers came in.
            if (AppScreen.open || !store.loadAlertsEnabled()) return
            // The app was opened and closed again meanwhile: its data is newer than these answers.
            if (store.loadSeenAlerts() != seenBefore) return
            val paired = store.load().map { it.id }.toSet()
            val current = answers.filter { it.containerId in paired }
            val changes = compareAlerts(current, seenBefore)
            // Only a project that answered says which of its items are finished.
            val answered = current.filter { it.items != null }.map { projectPrefix(it.containerId) }
            clear { key -> key !in changes.seen && answered.any(key::startsWith) }
            changes.fresh.forEach(::post)
            if (changes.fresh.isNotEmpty()) postGroup()
            store.saveSeenAlerts(changes.seen)
        }
    }

    /**
     * What the open app shows counts as seen: its alerts go away and do not come again.
     *
     * [current] = the project answered during this visit, so its other items are finished and go too.
     * Older data says nothing about them: a check can have alerted for an item it does not have.
     */
    fun markSeen(snap: ContainerSnapshot, stored: StoredContainer, current: Boolean) = synchronized(LOCK) {
        val prefix = projectPrefix(stored.id)
        val shown = alertItems(snap, stored).map { it.key }.toSet()
        fun known(key: String) = if (current) key.startsWith(prefix) else key in shown
        store.saveSeenAlerts(store.loadSeenAlerts().filterNot(::known).toSet() + shown)
        clear(::known)
    }

    /** Projects that are no longer paired: their alerts have nothing to open. */
    fun forgetAllExcept(containers: List<StoredContainer>) = synchronized(LOCK) {
        val paired = containers.map { projectPrefix(it.id) }
        fun gone(key: String) = paired.none(key::startsWith)
        store.saveSeenAlerts(store.loadSeenAlerts().filterNot(::gone).toSet())
        clear(::gone)
    }

    private suspend fun snapshotOf(stored: StoredContainer): ContainerSnapshot? =
        listOfNotNull(stored.baseUrl, stored.remoteBaseUrl?.takeIf { it.isNotBlank() }).firstNotNullOfOrNull { url ->
            try {
                fetch(url, stored)
            } catch (e: Exception) {
                // A timeout is also a CancellationException; only a stopped check must end here.
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                null
            }
        }

    private fun clear(which: (String) -> Boolean) {
        val (gone, left) = manager.activeNotifications.mapNotNull { it.tag }.partition(which)
        gone.forEach { manager.cancel(it, ID) }
        if (left.isEmpty()) manager.cancel(GROUP_ID)
    }

    /**
     * The alerts are one group. Without this, Android makes its own group, and a tap on that one
     * removes every alert in it. A tap on this one opens the app and keeps the alerts.
     */
    private fun postGroup() {
        val open = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClass(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        manager.notify(
            GROUP_ID,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_alert)
                .setGroup(CHANNEL)
                .setGroupSummary(true)
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
                .build(),
        )
    }

    private fun post(item: AlertItem) {
        val open = PendingIntent.getActivity(
            context, 0, openIntent(context, item),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(
            item.key, ID,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_alert)
                .setContentTitle(item.title)
                .setContentText(item.body)
                .setStyle(Notification.BigTextStyle().bigText(item.body))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setGroup(CHANNEL)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    private fun createChannel() = manager.createNotificationChannel(
        NotificationChannel(CHANNEL, "Needs you", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "A plan, a task to verify or a request waits for you."
        },
    )

    companion object {
        private const val CHANNEL = "needs_you"
        private const val ID = 1
        private const val GROUP_ID = 2
        private const val ACTION_OPEN = "io.openorcha.mobile.OPEN_ALERT"
        private const val EXTRA_CONTAINER = "cid"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_ID = "id"

        /** The seen list is read and written by the check and by the open app. */
        private val LOCK = Any()

        internal fun openIntent(context: Context, item: AlertItem): Intent =
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN)
                // Intents that differ only in extras are one PendingIntent to Android.
                .setData(Uri.fromParts("embodent-alert", item.key, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_CONTAINER, item.target.containerId)
                .putExtra(EXTRA_KIND, item.target.kind.name)
                .putExtra(EXTRA_ID, item.target.id)

        /** The screen a tapped alert asks for; null for every other intent. */
        fun targetOf(intent: Intent?): AlertTarget? {
            if (intent?.action != ACTION_OPEN) return null
            val kind = AlertTarget.Kind.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_KIND) }
            return AlertTarget(
                intent.getStringExtra(EXTRA_CONTAINER) ?: return null,
                kind ?: return null,
                intent.getStringExtra(EXTRA_ID) ?: return null,
            )
        }
    }
}

/** Needs-attention rows come first from the server, so a check does not load a whole large project. */
private const val CHECK_ROWS = 200

private val api by lazy { OrchaApiClient() }

/**
 * The token goes with the call: after a cold start for a check, no view model has filled
 * `BearerTokens`.
 */
private suspend fun fetchForAlerts(baseUrl: String, container: StoredContainer): ContainerSnapshot =
    api.getSnapshot(baseUrl, container.id, CHECK_ROWS, CHECK_ROWS, container.accessToken?.takeIf { it.isNotBlank() })
