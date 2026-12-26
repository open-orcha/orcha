package io.openorcha.mobile.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.widget.RemoteViews
import io.openorcha.mobile.MainActivity
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.StoredContainer
import java.util.Calendar

/**
 * Home Screen widgets (parity rows 7, 8 and 10; iPhone `WidgetPublisher`). The app saves what it reads
 * and draws the widgets again; the widgets themselves never ask a server.
 */
internal class Widgets(private val context: Context, private val projects: ContainerStore = ContainerStore(context)) {
    private val store = WidgetStore(context)

    /** A project load that worked. */
    fun publish(snap: ContainerSnapshot, stored: StoredContainer, now: Long = System.currentTimeMillis()) {
        if (store.update { it + (stored.id to WidgetRules.record(snap, stored, it[stored.id], now)) }) redraw()
    }

    /** The phone made a summary of the project: its headline shows until the next one, for one day at most. */
    fun headline(projectId: String, headline: String, now: Long = System.currentTimeMillis()) {
        if (store.update { all -> all[projectId]?.let { all + (projectId to it.copy(headline = headline, headlineAt = now)) } ?: all }) redraw()
    }

    /** A widget with a headline is on the Home Screen, and the headline of this project is not a new one. */
    fun wantsHeadline(projectId: String, now: Long = System.currentTimeMillis()): Boolean {
        val at = store.load()[projectId]?.takeIf { !it.headline.isNullOrBlank() }?.headlineAt ?: 0
        if (now - at < WidgetRules.HEADLINE_STEP_MS) return false
        val manager = AppWidgetManager.getInstance(context) ?: return false
        return manager.getAppWidgetIds(ComponentName(context, GlanceWidget::class.java)).isNotEmpty()
    }

    /** The server asks to sign in: the old numbers stay, in grey. */
    fun signedOut(projectId: String) {
        if (store.update { all -> all[projectId]?.let { all + (projectId to it.copy(signedOut = true)) } ?: all }) redraw()
    }

    /** The list of projects changed (opened, renamed, removed): the numbers of a removed one go too. */
    fun projectsChanged() {
        val paired = projects.load().map { it.id }.toSet()
        store.update { all -> all.filterKeys { it in paired } }
        redraw()
    }

    fun redraw() {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val drawn = Kind.entries.sumOf { kind ->
            manager.getAppWidgetIds(ComponentName(context, kind.provider)).onEach { draw(manager, kind, it) }.size
        }
        if (drawn > 0) redrawAfterMidnight()
    }

    fun draw(manager: AppWidgetManager, kind: Kind, id: Int) {
        val state = WidgetRules.shown(projects.load(), store.load())
        manager.updateAppWidget(id, views(kind, state, manager.getAppWidgetOptions(id)))
    }

    internal fun views(kind: Kind, state: WidgetState, options: Bundle): RemoteViews {
        val builder = WidgetViews(context)
        val open = PendingIntent.getActivity(
            context, 0, openIntent(context, state.projectId), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        fun at(size: SizeF): RemoteViews = when (kind) {
            Kind.Needs -> builder.needs(state, size.width, size.height)
            Kind.Glance -> builder.glance(state, size.width, size.height)
        }.apply { setOnClickPendingIntent(android.R.id.background, open) }

        @Suppress("DEPRECATION")
        val exact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES).orEmpty().filter { it.width > 0 && it.height > 0 }
        } else emptyList()
        if (exact.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return RemoteViews(exact.distinct().take(16).associateWith(::at))
        // Before Android 12: the narrow and tall size is portrait, the wide and low one is landscape.
        fun side(key: String, other: Int) = options.getInt(key).takeIf { it > 0 } ?: other
        val portrait = SizeF(
            side(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, kind.width).toFloat(),
            side(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, kind.height).toFloat(),
        )
        val landscape = SizeF(
            side(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, kind.width).toFloat(),
            side(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, kind.height).toFloat(),
        )
        return if (portrait == landscape) at(portrait) else RemoteViews(at(landscape), at(portrait))
    }

    /** "Updated 14:05" gets its date when the day changes. This alarm never wakes the phone. */
    private fun redrawAfterMidnight() {
        val midnight = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 5); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val again = PendingIntent.getBroadcast(
            context, 0, Intent(context, GlanceWidget::class.java).setAction(ACTION_REDRAW),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        context.getSystemService(AlarmManager::class.java)?.set(AlarmManager.RTC, midnight, again)
    }

    /** [width] and [height] in dp are used only when the launcher does not say its size. */
    enum class Kind(val provider: Class<out AppWidgetProvider>, val width: Int, val height: Int) {
        Needs(NeedsYouWidget::class.java, 184, 184),
        Glance(GlanceWidget::class.java, 380, 184),
    }

    companion object {
        internal const val ACTION_REDRAW = "io.openorcha.mobile.REDRAW_WIDGETS"
        private const val SCHEME = "orcha"
        private const val HOST_NEEDS = "needs"
        private const val HOST_OPEN = "open"

        /** `orcha://needs/<project id>`, or `orcha://open` with no project. */
        internal fun openIntent(context: Context, projectId: String?): Intent =
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(
                    Uri.Builder().scheme(SCHEME).authority(if (projectId == null) HOST_OPEN else HOST_NEEDS)
                        .apply { projectId?.let(::appendPath) }.build(),
                )
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** The project of an `orcha://needs/<project id>` link; null for every other intent. */
        fun projectOf(intent: Intent?): String? = intent?.data
            ?.takeIf { intent.action == Intent.ACTION_VIEW && it.scheme == SCHEME && it.host == HOST_NEEDS }
            ?.pathSegments?.firstOrNull()?.takeIf { it.isNotBlank() }
    }
}

/** "Needs you": the count and the breakdown (iPhone `NeedsYouWidget`). */
internal class NeedsYouWidget : OrchaWidget(Widgets.Kind.Needs)

/** "Workspace glance": what waits and, when it is tall, the agents (iPhone `WorkspaceGlanceWidget`). */
internal class GlanceWidget : OrchaWidget(Widgets.Kind.Glance)

internal abstract class OrchaWidget(private val kind: Widgets.Kind) : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets(context).redraw()

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle?) =
        Widgets(context).draw(manager, kind, id)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Widgets.ACTION_REDRAW) Widgets(context).redraw() else super.onReceive(context, intent)
    }
}
