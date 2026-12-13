package uk.jj.grabpro

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.View
import android.widget.RemoteViews

/** Ways into Grab Pro from outside it: the Quick Settings tile, two home-screen widgets and launcher shortcuts. */
object QuickWays {
    const val ACTION_PASTE = "uk.jj.grabpro.PASTE"
    const val ACTION_PRIVATE = "uk.jj.grabpro.PRIVATE_TAB"

    fun pasteIntent(ctx: Context): Intent =
        Intent(ctx, MainActivity::class.java).setAction(ACTION_PASTE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    private fun pending(ctx: Context, code: Int, i: Intent): PendingIntent =
        PendingIntent.getActivity(ctx, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun tabIntent(ctx: Context, tab: String) = Intent(ctx, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_TAB, tab)

    /** What the progress widget says, from the download list. */
    internal fun status(tasks: List<Task>, blocked: String?): Triple<String, String, Int> {
        val running = tasks.filter { it.status == Status.RUNNING }
        val queued = tasks.count { it.status == Status.QUEUED }
        val known = running.filter { it.progress >= 0 }
        val pct = if (known.isEmpty()) -1 else (known.map { it.progress }.average()).toInt()
        val speed = running.sumOf { it.speed }
        return when {
            running.size == 1 -> Triple(running[0].title, listOfNotNull(if (pct >= 0) "$pct%" else "Starting", if (speed > 0) "${humanSize(speed)}/s" else null, if (queued > 0) "$queued waiting" else null).joinToString(" · "), pct)
            running.size > 1 -> Triple("${running.size} downloading", listOfNotNull(if (pct >= 0) "$pct% overall" else null, if (speed > 0) "${humanSize(speed)}/s" else null, if (queued > 0) "$queued waiting" else null).joinToString(" · "), pct)
            queued > 0 -> Triple("$queued waiting", blocked ?: "Starting soon", -2)
            else -> {
                val done = tasks.count { it.status == Status.DONE }
                Triple("Nothing downloading", if (done > 0) "$done finished · tap to see them" else "Tap to open Grab Pro", -2)
            }
        }
    }

    private var last = 0L

    /** Redraws the widgets. Cheap when none are on the home screen. */
    fun refresh(ctx: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - last < 1500) return
        last = now
        try {
            val m = AppWidgetManager.getInstance(ctx)
            val progressIds = m.getAppWidgetIds(ComponentName(ctx, ProgressWidget::class.java))
            if (progressIds.isNotEmpty()) progressIds.forEach { m.updateAppWidget(it, progressViews(ctx)) }
        } catch (_: Exception) { }
    }

    fun progressViews(ctx: Context): RemoteViews {
        val (title, line, pct) = status(DownloadStore.tasks.value, Net.blockedReason())
        return RemoteViews(ctx.packageName, R.layout.widget_progress).apply {
            setTextViewText(R.id.w_title, title)
            setTextViewText(R.id.w_line, line)
            if (pct == -2) setViewVisibility(R.id.w_bar, View.GONE)
            else {
                setViewVisibility(R.id.w_bar, View.VISIBLE)
                setProgressBar(R.id.w_bar, 100, pct.coerceAtLeast(0), pct < 0)
            }
            setOnClickPendingIntent(R.id.w_root, pending(ctx, 61, tabIntent(ctx, "downloads")))
            setOnClickPendingIntent(R.id.w_paste, pending(ctx, 62, pasteIntent(ctx)))
        }
    }

    fun pasteViews(ctx: Context): RemoteViews = RemoteViews(ctx.packageName, R.layout.widget_paste).apply {
        setOnClickPendingIntent(R.id.w_grab, pending(ctx, 63, pasteIntent(ctx)))
        setOnClickPendingIntent(R.id.w_downloads, pending(ctx, 64, tabIntent(ctx, "downloads")))
    }
}

/** Home-screen widget: one tap downloads the link you copied. */
class PasteWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { manager.updateAppWidget(it, QuickWays.pasteViews(context)) }
    }
}

/** Home-screen widget: what is downloading, how far it has got, and a Grab button. */
class ProgressWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { manager.updateAppWidget(it, QuickWays.progressViews(context)) }
    }
}

/** Quick Settings tile: download the link you copied, from anywhere. */
class GrabTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            label = "Grab link"
            if (Build.VERSION.SDK_INT >= 29) subtitle = "Download copied link"
            icon = Icon.createWithResource(this@GrabTile, R.drawable.ic_download)
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val i = QuickWays.pasteIntent(this)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 65, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(i)
        }
    }
}
