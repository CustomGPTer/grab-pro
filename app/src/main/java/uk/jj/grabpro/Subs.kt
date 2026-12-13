package uk.jj.grabpro

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * A followed channel or playlist. New videos that appear in it are downloaded automatically.
 * [seen] holds the keys of every video already known, so only genuinely new ones are fetched.
 */
data class Sub(
    val id: String,
    val url: String,
    val title: String,
    val res: Int = 0,
    val audio: String? = null,
    val private: Boolean = false,
    val added: Long = System.currentTimeMillis(),
    val lastCheck: Long = 0,
    val lastNew: Long = 0,
    val got: Int = 0,
    val seen: List<String> = emptyList(),
    val error: String? = null,
    val paused: Boolean = false,
    /** False until the first check has noted what is already there (when the list was read from another page). */
    val primed: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("url", url); put("title", title); put("res", res); putOpt("audio", audio)
        put("private", private); put("added", added); put("lastCheck", lastCheck); put("lastNew", lastNew)
        put("got", got); put("seen", JSONArray(seen)); putOpt("error", error); put("paused", paused); put("primed", primed)
    }

    /** What is saved, in words: "Best quality", "720p", "MP3 sound". */
    val quality: String get() = when {
        audio != null -> "${audio.uppercase()} sound"
        res > 0 -> "${res}p"
        else -> "Best quality"
    }

    companion object {
        fun fromJson(o: JSONObject): Sub {
            val seen = o.optJSONArray("seen")
            return Sub(
                id = o.getString("id"), url = o.getString("url"), title = o.optString("title", "Subscription"),
                res = o.optInt("res", 0), audio = if (o.isNull("audio")) null else o.optString("audio").ifBlank { null },
                private = o.optBoolean("private"), added = o.optLong("added"), lastCheck = o.optLong("lastCheck"),
                lastNew = o.optLong("lastNew"), got = o.optInt("got"),
                seen = if (seen == null) emptyList() else (0 until seen.length()).map { seen.optString(it) },
                error = if (o.isNull("error")) null else o.optString("error").ifBlank { null },
                paused = o.optBoolean("paused"),
                primed = o.optBoolean("primed", true),
            )
        }
    }
}

/**
 * Subscriptions. Nothing runs until one is added. Then Android checks them on a schedule, by default only on
 * Wi-Fi while charging; new videos join the normal download queue and follow its rules.
 */
object Subs {
    const val JOB_ID = 4021
    /** How often to check, in hours: index of [Prefs.subsEvery]. */
    val EVERY_HOURS = listOf(3, 6, 12, 24)
    /** Videos looked at per check: the newest this many. */
    const val LOOK = 30
    /** At most this many new videos are downloaded from one subscription in one check. */
    const val PER_CHECK = 10
    private const val MAX_SEEN = 500

    val list = MutableStateFlow<List<Sub>>(emptyList())
    val checking = MutableStateFlow(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var file: File? = null
    private var app: Context? = null

    fun init(ctx: Context) {
        app = ctx.applicationContext
        val f = File(ctx.filesDir, "subscriptions.json")
        file = f
        list.value = try {
            if (!f.exists()) emptyList()
            else JSONArray(uk.jj.grabpro.secure.SecureFiles.readText(ctx, f)).let { a -> (0 until a.length()).map { Sub.fromJson(a.getJSONObject(it)) } }
        } catch (e: Exception) {
            Log.w(App.TAG, "subscriptions load failed", e); emptyList()
        }
    }

    @Synchronized private fun save() {
        val f = file ?: return
        val c = app ?: return
        try {
            uk.jj.grabpro.secure.SecureFiles.writeText(c, f, JSONArray().apply { list.value.forEach { put(it.toJson()) } }.toString())
        } catch (e: Exception) { Log.w(App.TAG, "subscriptions save failed", e) }
    }

    private fun change(f: (List<Sub>) -> List<Sub>) {
        synchronized(this) { list.value = f(list.value) }
        save()
    }

    fun update(id: String, f: Sub.() -> Sub) = change { l -> l.map { if (it.id == id) it.f() else it } }

    /**
     * A channel's home page lists its tabs rather than its videos, so a channel address is pointed at its
     * uploads. Other addresses are used as they are.
     */
    internal fun feedUrl(url: String): String {
        val u = try { java.net.URI(url) } catch (_: Exception) { return url }
        val host = u.host?.lowercase() ?: return url
        if (!host.endsWith("youtube.com") || u.rawQuery != null) return url
        val segs = (u.rawPath ?: return url).split('/').filter { it.isNotEmpty() }
        val channel = when {
            segs.size == 1 && segs[0].startsWith("@") -> true
            segs.size == 2 && (segs[0] == "channel" || segs[0] == "c" || segs[0] == "user") -> true
            else -> false
        }
        return if (channel) "https://www.youtube.com/${segs.joinToString("/")}/videos" else url
    }

    /** What identifies a video in a list, whether or not it has an address of its own. */
    internal fun key(e: Entry): String = e.url.ifBlank { "item:${e.title}|${e.duration}" }

    /** Videos in [entries] not seen before, newest first, at most [PER_CHECK]. */
    internal fun fresh(seen: Collection<String>, entries: List<Entry>): List<Entry> {
        val known = seen.toHashSet()
        return entries.filter { key(it) !in known }.distinctBy { key(it) }.take(PER_CHECK)
    }

    /** Everything known after a check: the current list first, then older keys, capped. */
    internal fun merged(seen: List<String>, entries: List<Entry>): List<String> =
        (entries.map { key(it) } + seen).distinct().take(MAX_SEEN)

    fun has(url: String): Boolean = list.value.any { it.url == url || feedUrl(it.url) == feedUrl(url) }

    /**
     * Follows [info]. Everything in it now counts as seen: only new videos download. [fromFeed] says [info] was
     * read from [feedUrl] of [url]; when it wasn't (a channel's home page lists its tabs, not its videos), the
     * first check only notes what is there and downloads nothing.
     */
    fun add(ctx: Context, url: String, info: Lookup.Playlist, choice: Choice, private: Boolean, fromFeed: Boolean = feedUrl(url) == url): Sub {
        val sub = Sub(
            id = UUID.randomUUID().toString(), url = url, title = info.title.ifBlank { hostOf(url) ?: "Subscription" },
            res = choice.res, audio = choice.audioFormat, private = private,
            seen = info.entries.map { key(it) }.distinct().take(MAX_SEEN), lastCheck = System.currentTimeMillis(),
            primed = fromFeed,
        )
        change { it + sub }
        schedule(ctx)
        return sub
    }

    fun remove(ctx: Context, id: String) {
        change { l -> l.filterNot { it.id == id } }
        schedule(ctx)
    }

    fun setPaused(ctx: Context, id: String, paused: Boolean) {
        update(id) { copy(paused = paused) }
        schedule(ctx)
    }

    /** Sets Android's repeating check to match the subscriptions and settings, or cancels it when there are none. */
    fun schedule(ctx: Context) {
        try {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            if (list.value.none { !it.paused }) { js.cancel(JOB_ID); return }
            val hours = EVERY_HOURS.getOrElse(Prefs.subsEvery.value) { 6 }.toLong()
            val info = JobInfo.Builder(JOB_ID, ComponentName(ctx, SubsJob::class.java))
                .setPeriodic(hours * 3_600_000L, 3_600_000L.coerceAtMost(hours * 3_600_000L / 2))
                .setRequiredNetworkType(if (Prefs.subsWifi.value) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                .setRequiresCharging(Prefs.subsCharging.value)
                .setPersisted(true)
                .build()
            val now = js.getPendingJob(JOB_ID)
            // Only re-made when something changed, so the timer is not reset each time Grab Pro opens.
            if (now == null || now.intervalMillis != info.intervalMillis || now.networkType != info.networkType || now.isRequireCharging != info.isRequireCharging)
                js.schedule(info)
        } catch (e: Exception) {
            Log.w(App.TAG, "could not schedule subscription checks: ${e.message}")
        }
    }

    /**
     * Checks every subscription that is not paused, or only [only]. [foreground] = the user asked, with
     * Grab Pro open, so downloads start straight away; otherwise they start a moment later from an alarm,
     * which Android lets start downloads while Grab Pro is closed.
     * Returns how many new videos were queued.
     */
    suspend fun checkAll(ctx: Context, foreground: Boolean, only: String? = null): Int = mutex.withLock {
        checking.value = true
        var total = 0
        try {
            for (sub in list.value.filter { !it.paused && (only == null || it.id == only) }) {
                total += checkOne(ctx, sub, foreground)
            }
        } finally {
            checking.value = false
        }
        if (total > 0) {
            if (foreground) Downloads.kick(ctx) else Scheduler.arm(ctx)
        }
        total
    }

    fun checkNow(ctx: Context, only: String? = null, done: (Int) -> Unit = {}): Job = scope.launch {
        val n = checkAll(ctx.applicationContext, foreground = true, only = only)
        kotlinx.coroutines.withContext(Dispatchers.Main) { done(n) }
    }

    private suspend fun checkOne(ctx: Context, sub: Sub, foreground: Boolean): Int {
        val feed = feedUrl(sub.url)
        val cookies = Prefs.useLogin.value && try { Cookies.has(false, feed) } catch (_: Throwable) { false }
        val found = try {
            Yt.lookup(ctx, Source(feed, cookies = cookies), LOOK)
        } catch (e: Exception) {
            update(sub.id) { copy(lastCheck = System.currentTimeMillis(), error = e.message ?: "Could not be checked") }
            return 0
        }
        val entries = when (found) {
            is Lookup.Playlist -> found.entries
            is Lookup.Video -> listOf(Entry(found.url ?: feed, found.title, 0, found.item))
        }
        val now = System.currentTimeMillis()
        if (!sub.primed) {
            update(sub.id) { copy(seen = merged(seen, entries), lastCheck = now, error = null, primed = true) }
            return 0
        }
        val fresh = fresh(sub.seen, entries)
        val site = baseDomain(hostOf(sub.url)).ifBlank { null }
        if (fresh.isNotEmpty()) {
            DownloadStore.add(fresh.reversed().map { e ->
                Task(
                    id = UUID.randomUUID().toString(),
                    url = if (e.item > 0) feed else e.url,
                    title = e.title,
                    playlistItem = e.item,
                    res = sub.res,
                    audioFormat = sub.audio,
                    cookies = cookies,
                    pageUrl = sub.url,
                    privateFile = sub.private,
                    startAt = if (foreground) 0 else now + 3_000,
                    site = site,
                )
            })
        }
        update(sub.id) {
            copy(
                seen = merged(seen, entries), lastCheck = now, error = null,
                lastNew = if (fresh.isNotEmpty()) now else lastNew, got = got + fresh.size,
                title = (found as? Lookup.Playlist)?.title?.ifBlank { null } ?: title,
            )
        }
        if (fresh.isNotEmpty() && !foreground) Downloads.post(
            Downloads.NOTIF_SUBS,
            Downloads.simpleNotification(ctx, "${fresh.size} new from ${sub.title}", fresh.joinToString(", ") { it.title }.take(200)),
        )
        return fresh.size
    }
}

/** Android's repeating subscription check. Only looks at the lists; any downloads go through the normal queue. */
class SubsJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(p: JobParameters): Boolean {
        work = CoroutineScope(Dispatchers.IO).launch {
            try {
                Subs.checkAll(applicationContext, foreground = false)
            } catch (e: Exception) {
                Log.w(App.TAG, "subscription check failed", e)
            } finally {
                jobFinished(p, false)
            }
        }
        return true
    }

    override fun onStopJob(p: JobParameters): Boolean {
        work?.cancel()
        return true
    }
}
