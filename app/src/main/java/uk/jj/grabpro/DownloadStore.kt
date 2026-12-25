package uk.jj.grabpro

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

enum class Status { QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELLED }

/** What a task fetches: a video or sound file through the download engine, any other file, or a picture. */
enum class Kind { MEDIA, FILE, IMAGE }

data class Task(
    val id: String,
    val url: String,
    val title: String,
    val res: Int = 0,                    // 0 = best available
    val audioFormat: String? = null,     // set = audio only
    val cookies: Boolean = false,
    val referer: String? = null,
    val userAgent: String? = null,
    val fixedName: String? = null,
    val pageUrl: String? = null,
    val playlistItem: Int = 0,           // above 0 = download item N of the page at [url]
    val privateFile: Boolean = false,    // keep the finished file inside Grab, hidden from Gallery and other apps
    val privateSession: Boolean = false, // came from the private-mode browser (which cookies a login retry may use)
    val section: String? = null,         // "start-end" in seconds: download only that part
    val startAt: Long = 0,               // epoch millis; do not start before this (0 = straight away)
    val created: Long = System.currentTimeMillis(),
    val status: Status = Status.QUEUED,
    val progress: Float = -1f,           // below 0 = not known yet
    val eta: Long = -1,
    val phase: String = "",
    val error: String? = null,
    val log: String? = null,
    val outputUri: String? = null,
    val outputName: String? = null,
    val kind: Kind = Kind.MEDIA,
    val mime: String? = null,            // FILE / IMAGE: the type the server stated
    val totalBytes: Long = 0,            // size when known
    val doneBytes: Long = 0,
    val speed: Long = 0,                 // bytes a second right now (not saved)
    val site: String? = null,            // the site it came from, for file names and folders
    val plain: Boolean = false,          // faster downloads failed once: this task uses the plain downloader
    val folder: String? = null,          // where the finished file was put, in words ("Movies/Grab Pro")
) {
    /** Waiting to run or running. */
    val active: Boolean get() = status == Status.QUEUED || status == Status.RUNNING

    /** Not finished one way or another: still shown in the working part of the list. */
    val open: Boolean get() = active || status == Status.PAUSED

    /** Finished, with a file of its own in the phone's folders or the private folder (the vault looks after its own). */
    val savedFile: Boolean get() = status == Status.DONE && outputUri != null && !outputUri.startsWith("vault:")

    fun source() = Source(url, cookies, referer, userAgent, fixedName, privateSession)

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("url", url); put("title", title); put("res", res)
        putOpt("audioFormat", audioFormat); put("cookies", cookies)
        putOpt("referer", referer); putOpt("userAgent", userAgent); putOpt("fixedName", fixedName)
        putOpt("pageUrl", pageUrl); put("playlistItem", playlistItem)
        put("privateFile", privateFile); put("privateSession", privateSession)
        putOpt("section", section); put("startAt", startAt)
        put("created", created); put("status", status.name); put("progress", progress.toDouble())
        putOpt("error", error); putOpt("log", log); putOpt("outputUri", outputUri); putOpt("outputName", outputName)
        put("kind", kind.name); putOpt("mime", mime); put("totalBytes", totalBytes); put("doneBytes", doneBytes)
        putOpt("site", site); put("plain", plain); putOpt("folder", folder)
    }

    companion object {
        private fun JSONObject.strOrNull(k: String): String? = if (isNull(k)) null else optString(k)

        fun fromJson(o: JSONObject) = Task(
            id = o.getString("id"),
            url = o.getString("url"),
            title = o.optString("title", "Video"),
            res = o.optInt("res", 0),
            audioFormat = o.strOrNull("audioFormat"),
            cookies = o.optBoolean("cookies", false),
            referer = o.strOrNull("referer"),
            userAgent = o.strOrNull("userAgent"),
            fixedName = o.strOrNull("fixedName"),
            pageUrl = o.strOrNull("pageUrl"),
            playlistItem = o.optInt("playlistItem", 0),
            privateFile = o.optBoolean("privateFile", false),
            privateSession = o.optBoolean("privateSession", false),
            section = o.strOrNull("section"),
            startAt = o.optLong("startAt", 0),
            created = o.optLong("created", 0),
            status = try { Status.valueOf(o.optString("status")) } catch (_: Exception) { Status.FAILED },
            progress = o.optDouble("progress", -1.0).toFloat(),
            error = o.strOrNull("error"),
            log = o.strOrNull("log"),
            outputUri = o.strOrNull("outputUri"),
            outputName = o.strOrNull("outputName"),
            kind = try { Kind.valueOf(o.optString("kind", "MEDIA")) } catch (_: Exception) { Kind.MEDIA },
            mime = o.strOrNull("mime"),
            totalBytes = o.optLong("totalBytes", 0),
            doneBytes = o.optLong("doneBytes", 0),
            site = o.strOrNull("site"),
            plain = o.optBoolean("plain", false),
            folder = o.strOrNull("folder"),
        )
    }
}

/**
 * The download queue and history. Held in memory for the UI and written to the app's private storage
 * on every change of substance, so a closed or killed app picks up where it stopped. Nothing leaves the device.
 */
object DownloadStore {
    private const val KEEP_FINISHED = 200

    private val _tasks = MutableStateFlow<List<Task>>(emptyList())
    val tasks = _tasks.asStateFlow()

    /** Address handed in through the share sheet. */
    val incomingUrl = MutableStateFlow<String?>(null)

    /** Files handed in through the share sheet, waiting to be imported. */
    val incomingFiles = MutableStateFlow<List<android.net.Uri>>(emptyList())

    /** A link the user copied in another app, waiting to be offered. */
    val copiedUrl = MutableStateFlow<String?>(null)

    /** The tile or a widget was tapped with no link copied: show the paste box. */
    val pasteAsk = MutableStateFlow(false)

    private var file: File? = null
    private var tmp: File? = null
    private val disk = Executors.newSingleThreadExecutor()

    fun init(ctx: Context) {
        this.ctx = ctx.applicationContext
        file = File(ctx.filesDir, "queue.json")
        tmp = tmpRoot(ctx)
        // Anything that was mid-download when the app stopped goes back in the queue; its partial file is kept.
        _tasks.value = load().map {
            if (it.status == Status.RUNNING) it.copy(status = Status.QUEUED, speed = 0) else it
        }
        disk.execute { cleanTemp() }
    }

    private var ctx: Context? = null

    private fun load(): List<Task> = try {
        val f = file
        val c = ctx
        if (f == null || c == null || !f.exists()) emptyList()
        else JSONArray(uk.jj.grabpro.secure.SecureFiles.readText(c, f)).let { a -> (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let(Task::fromJson) } }
    } catch (e: Exception) {
        Log.w(App.TAG, "queue load failed", e)
        emptyList()
    }

    private fun save() {
        val snapshot = _tasks.value
        val f = file ?: return
        val c = ctx ?: return
        disk.execute {
            try {
                // Encrypted with the data key, written whole or not at all.
                uk.jj.grabpro.secure.SecureFiles.writeText(c, f, JSONArray().apply { snapshot.forEach { put(it.toJson()) } }.toString())
            } catch (e: Exception) {
                Log.w(App.TAG, "queue save failed", e)
            }
        }
    }

    /** Removes temp folders that no longer belong to a waiting, running, paused or resumable (failed) task. */
    private fun cleanTemp() {
        val keep = _tasks.value.filter { it.open || it.status == Status.FAILED }.map { it.id }.toSet()
        tmp?.listFiles()?.forEach { if (it.name !in keep) it.deleteRecursively() }
    }

    private fun dropTemp(ids: List<String>) {
        val root = tmp ?: return
        disk.execute { ids.forEach { File(root, it).deleteRecursively() } }
    }

    fun get(id: String): Task? = _tasks.value.firstOrNull { it.id == id }

    fun add(new: List<Task>) {
        _tasks.update { old ->
            val all = old + new
            val finished = all.filter { !it.open }
            if (finished.size <= KEEP_FINISHED) all
            else {
                val drop = finished.sortedBy { it.created }.take(finished.size - KEEP_FINISHED).map { it.id }.toSet()
                dropTemp(drop.toList())
                all.filterNot { it.id in drop }
            }
        }
        save()
    }

    /** @param persist write to disk too. Progress ticks pass false; status changes pass true. */
    fun update(id: String, persist: Boolean = false, f: Task.() -> Task) {
        _tasks.update { l -> l.map { if (it.id == id) it.f() else it } }
        if (persist) save()
    }

    /**
     * Atomically takes the next waiting task whose start time has come and marks it running. [busy] are tasks whose
     * last run is still winding down (just paused, say): they wait until it has let go of their files.
     */
    @Synchronized
    fun claimNext(busy: Set<String> = emptySet()): Task? {
        val now = System.currentTimeMillis()
        val next = _tasks.value.firstOrNull { it.status == Status.QUEUED && it.startAt <= now && it.id !in busy } ?: return null
        update(next.id, persist = true) { copy(status = Status.RUNNING, eta = -1, phase = "Starting", error = null, log = null) }
        return get(next.id)
    }

    /** A finished file was renamed, moved or sealed into the vault: the download it came from follows it there. */
    fun relocate(from: String, to: String, name: String? = null, folder: String? = null) {
        if (_tasks.value.none { it.outputUri == from }) return
        _tasks.update { l ->
            l.map {
                if (it.outputUri != from) it
                else it.copy(outputUri = to, outputName = name ?: it.outputName, folder = folder ?: it.folder, privateFile = to.startsWith("file:"))
            }
        }
        save()
    }

    /** The earliest future start time among waiting tasks, or null if nothing is scheduled. */
    fun nextScheduled(): Long? {
        val now = System.currentTimeMillis()
        return _tasks.value.filter { it.status == Status.QUEUED && it.startAt > now }.minOfOrNull { it.startAt }
    }

    /** Back into the queue to run now: used for Retry, Resume and "Start now". */
    fun requeue(id: String) =
        update(id, persist = true) { copy(status = Status.QUEUED, startAt = 0, eta = -1, phase = "", error = null, log = null, speed = 0) }

    /**
     * A finished download of the same thing, if there is one: same address (or page item) and same format.
     * Used to warn before saving a second copy.
     */
    fun previous(url: String, item: Int, res: Int, audio: String?): Task? = _tasks.value.firstOrNull {
        it.status == Status.DONE && it.url == url && it.playlistItem == item && it.res == res && it.audioFormat == audio
    }

    fun remove(id: String) = remove(setOf(id))

    /** Takes several off the list at once, with anything they had so far. */
    fun remove(ids: Set<String>) {
        _tasks.update { l -> l.filterNot { it.id in ids } }
        dropTemp(ids.toList())
        save()
    }

    fun clearFinished() {
        val gone = _tasks.value.filter { !it.open }.map { it.id }
        _tasks.update { l -> l.filter { it.open } }
        dropTemp(gone)
        save()
    }
}
