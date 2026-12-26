package uk.jj.grabpro.edit

import android.app.Notification
import android.app.Service
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import uk.jj.grabpro.App
import uk.jj.grabpro.Downloads
import uk.jj.grabpro.Kind
import uk.jj.grabpro.Library
import uk.jj.grabpro.MainActivity
import uk.jj.grabpro.Prefs
import uk.jj.grabpro.R
import uk.jj.grabpro.humanSize
import uk.jj.grabpro.secure.Keyring
import uk.jj.grabpro.secure.SealBox
import uk.jj.grabpro.secure.Vault
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Where a file being edited lives, and so where the result goes: beside it. */
enum class Place { GALLERY, PRIVATE, VAULT }

/** A file to edit. [ref] is a content address (Gallery), a file path (private) or a vault id. */
data class EditInput(val ref: String, val name: String, val place: Place) {
    fun key() = "${place.name}:$ref"
}

enum class EditStatus { WAITING, RUNNING, DONE, FAILED, CANCELLED }

data class EditJob(
    val id: String = UUID.randomUUID().toString(),
    val inputs: List<EditInput>,
    val op: Op,
    val status: EditStatus = EditStatus.WAITING,
    val progress: Float = 0f,
    val outName: String = "",
    val message: String = "",
    val log: String = "",
    val resultRef: String? = null,
)

/**
 * The editor's work queue. Edits run one at a time in a foreground service, so they carry on if you leave the
 * editor or Grab Pro. Results are saved beside the original: Gallery files to Grab Pro's folders, private files
 * to the private folder, vault files back into the vault.
 */
object EditWork {
    val jobs = MutableStateFlow<List<EditJob>>(emptyList())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cancels = java.util.concurrent.ConcurrentHashMap<String, AtomicBoolean>()
    @Volatile private var running = false
    private lateinit var app: Context

    fun init(ctx: Context) { app = ctx.applicationContext }

    fun get(id: String) = jobs.value.firstOrNull { it.id == id }
    private fun update(id: String, f: EditJob.() -> EditJob) = synchronized(this) { jobs.value = jobs.value.map { if (it.id == id) it.f() else it } }

    val busy: Boolean get() = jobs.value.any { it.status == EditStatus.WAITING || it.status == EditStatus.RUNNING }

    fun submit(ctx: Context, inputs: List<EditInput>, op: Op): String {
        val job = EditJob(inputs = inputs, op = op)
        synchronized(this) { jobs.value = jobs.value.filterNot { it.status == EditStatus.DONE || it.status == EditStatus.CANCELLED }.takeLast(20) + job }
        cancels[job.id] = AtomicBoolean(false)
        try {
            ctx.startForegroundService(Intent(ctx, EditService::class.java))
        } catch (e: Exception) {
            Log.w(App.TAG, "edit service: ${e.message}")
            pump()
        }
        return job.id
    }

    fun cancel(id: String) {
        cancels[id]?.set(true)
        update(id) { if (status == EditStatus.WAITING) copy(status = EditStatus.CANCELLED, message = "Cancelled") else this }
    }

    fun dismiss(id: String) = synchronized(this) { jobs.value = jobs.value.filterNot { it.id == id && it.status != EditStatus.RUNNING } }

    /** Starts the next waiting edit if none is running. */
    @Synchronized fun pump(onIdle: () -> Unit = {}) {
        if (running) return
        val next = jobs.value.firstOrNull { it.status == EditStatus.WAITING } ?: run { onIdle(); return }
        running = true
        update(next.id) { copy(status = EditStatus.RUNNING, progress = 0f, message = "Getting ready") }
        scope.launch {
            try { perform(next) } catch (e: Throwable) {
                Log.w(App.TAG, "edit failed", e)
                val full = e.message.orEmpty().let { "ENOSPC" in it || "No space" in it }
                update(next.id) { copy(status = EditStatus.FAILED, message = if (full) "The phone ran out of space." else e.message ?: "The edit didn't work.", log = e.stackTraceToString().take(3000)) }
            } finally {
                notifyDone(next.id)
                synchronized(this@EditWork) { running = false }
                cancels.remove(next.id)
                pump(EditService.stopper)
            }
        }
    }

    private fun workDir(ctx: Context) = File(ctx.noBackupFilesDir, "edit").apply { mkdirs() }

    /** Clears anything left by an edit that was interrupted (the app was closed mid-edit). */
    fun cleanUp(ctx: Context) { if (!busy) File(ctx.noBackupFilesDir, "edit").deleteRecursively() }

    /** A Gallery file as a path FFmpeg can open, or null when Android doesn't allow direct reading. */
    private fun directPath(ctx: Context, uri: Uri): String? = try {
        ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.takeIf { File(it).canRead() } else null
        }
    } catch (_: Exception) { null }

    private fun perform(job: EditJob) {
        val ctx = app
        val cancel = cancels[job.id] ?: AtomicBoolean(false)
        val dir = File(workDir(ctx), job.id).apply { mkdirs() }
        var feed: VaultFeed? = null
        try {
            // Where FFmpeg reads each input from.
            val vaultItems = if (job.inputs.any { it.place == Place.VAULT }) {
                if (!Keyring.unlocked) throw IllegalStateException("Unlock Grab Pro to edit vault files.")
                val all = Vault.list(ctx)
                job.inputs.filter { it.place == Place.VAULT }.map { inp -> all.firstOrNull { it.id == inp.ref } ?: throw IllegalStateException("${inp.name} is no longer in the vault.") }
            } else emptyList()
            if (vaultItems.isNotEmpty()) feed = VaultFeed(ctx, vaultItems)
            var vi = 0
            val sources = job.inputs.mapIndexed { i, inp ->
                when (inp.place) {
                    Place.PRIVATE -> inp.ref
                    Place.VAULT -> feed!!.url(vi++)
                    Place.GALLERY -> {
                        val uri = Uri.parse(inp.ref)
                        directPath(ctx, uri) ?: run {
                            update(job.id) { copy(message = "Reading ${inp.name}") }
                            val copy = File(dir, "in$i.${inp.name.substringAfterLast('.', "bin")}")
                            ctx.contentResolver.openInputStream(uri)?.use { s -> copy.outputStream().use { s.copyTo(it, 1 shl 16) } }
                                ?: throw IllegalStateException("${inp.name} couldn't be opened.")
                            copy.absolutePath
                        }
                    }
                }
            }
            val infos = sources.mapIndexed { i, s -> Ff.probe(ctx, s) ?: throw IllegalStateException("${job.inputs[i].name} isn't a video or sound file Grab Pro can read.") }
            val first = job.inputs.first()
            val outName = Recipes.outName(job.op, infos.first(), first.name, infos.any { it.hasVideo })
            val out = File(dir, "out." + outName.substringAfterLast('.'))
            // Room for the result, and for the second copy that saving to Gallery or sealing into the vault makes of it.
            val need = Recipes.roomFor(job.op, job.inputs.sumOf { sizeOf(ctx, it, vaultItems) }, infos, if (first.place == Place.PRIVATE) 1 else 2)
            if (StatFs(dir.absolutePath).availableBytes < need)
                throw IllegalStateException("Not enough free space. Free up about ${humanSize(need)} and try again.")
            if (cancel.get()) { update(job.id) { copy(status = EditStatus.CANCELLED, message = "Cancelled") }; return }

            update(job.id) { copy(outName = outName, message = verb(op)) }
            val length = Recipes.outLength(job.op, infos)
            val result = Ff.run(ctx, Recipes.args(job.op, sources, infos, out.absolutePath), length, cancel) { p ->
                update(job.id) { copy(progress = p) }
                EditService.progress()
            }
            if (result.cancelled) { update(job.id) { copy(status = EditStatus.CANCELLED, message = "Cancelled") }; return }
            if (!result.ok || !out.isFile || out.length() == 0L)
                throw EditFailed(friendly(result.log), result.log)

            update(job.id) { copy(message = "Saving", progress = 1f) }
            val ref = save(ctx, out, outName, first.place)
            update(job.id) { copy(status = EditStatus.DONE, message = "Saved as $outName", resultRef = ref) }
        } catch (e: EditFailed) {
            update(job.id) { copy(status = EditStatus.FAILED, message = e.message ?: "The edit didn't work.", log = e.log) }
        } finally {
            feed?.close()
            dir.deleteRecursively()
        }
    }

    class EditFailed(message: String, val log: String) : Exception(message)

    private fun sizeOf(ctx: Context, inp: EditInput, vault: List<Vault.Item>): Long = when (inp.place) {
        Place.PRIVATE -> File(inp.ref).length()
        Place.VAULT -> vault.firstOrNull { it.id == inp.ref }?.size ?: 0
        Place.GALLERY -> try {
            ctx.contentResolver.query(Uri.parse(inp.ref), arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L
        } catch (_: Exception) { 0L }
    }

    fun verb(op: Op) = when (op) {
        is Op.Trim -> "Trimming"
        is Op.Convert -> "Converting"
        is Op.Compress -> "Compressing"
        is Op.Gif -> "Making a GIF"
        Op.Merge -> "Joining"
    }

    /** A readable reason from FFmpeg's output. */
    internal fun friendly(log: String): String = when {
        log.contains("No space left", true) -> "The phone ran out of space."
        log.contains("Invalid data found", true) -> "That file is damaged or in a form FFmpeg can't read."
        log.contains("does not contain any stream", true) || log.contains("matches no streams", true) -> "There was nothing to keep in that part of the file."
        log.contains("Connection refused", true) || log.contains("I/O error", true) -> "Reading stopped. If Grab Pro locked, unlock it and try again."
        else -> "The edit didn't work. Copy the details to see why."
    }

    /** Puts the finished file beside the original. Returns a reference to it for "Open". */
    private fun save(ctx: Context, out: File, name: String, place: Place): String {
        val gif = name.endsWith(".gif", true)
        return when (place) {
            Place.GALLERY -> {
                val shelf = Library.shelfFor(name, if (gif) Kind.IMAGE else Kind.MEDIA)
                Library.publish(ctx, out, name, shelf).uri.toString()
            }
            Place.PRIVATE -> {
                val dest = Vault.freeName(Library.privateDir(ctx), name)
                if (!out.renameTo(dest)) { out.copyTo(dest); out.delete() }
                dest.absolutePath
            }
            Place.VAULT -> {
                val named = File(out.parentFile, uk.jj.grabpro.safeFileName(name)).also { out.renameTo(it) }
                val id = when {
                    Keyring.unlocked -> Vault.add(ctx, named, "Edited in Grab Pro").id
                    SealBox.ready(ctx) -> Vault.addBoxed(ctx, named, "Edited in Grab Pro")
                    else -> throw IllegalStateException("Grab Pro locked before the result could be sealed.")
                }
                named.delete()
                "vault:$id"
            }
        }
    }

    private fun notifyDone(id: String) {
        val j = get(id) ?: return
        val text = when (j.status) {
            EditStatus.DONE -> j.message
            EditStatus.FAILED -> j.message
            else -> return
        }
        Downloads.post(Downloads.NOTIF_EDIT + id.hashCode().and(0xffff), Downloads.simpleNotification(
            app, if (j.status == EditStatus.DONE) "Edit finished" else "Edit didn't work", text, tab = "files", icon = R.drawable.ic_edit,
        ))
    }

    fun progressNotification(ctx: Context): Notification {
        val j = jobs.value.firstOrNull { it.status == EditStatus.RUNNING }
        val waiting = jobs.value.count { it.status == EditStatus.WAITING }
        val pct = ((j?.progress ?: 0f) * 100).toInt()
        return NotificationCompat.Builder(ctx, App.CHANNEL)
            .setSmallIcon(R.drawable.ic_edit)
            .setContentTitle(j?.let { "${verb(it.op)} ${it.inputs.first().name}" } ?: "Editing")
            .setContentText(buildString { append("$pct%"); if (waiting > 0) append(" · $waiting waiting") })
            .setProgress(100, pct, j == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setColor(0xFFFF3B55.toInt())
            .setContentIntent(android.app.PendingIntent.getActivity(
                ctx, 41, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_TAB, "files"),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
            ))
            .build()
    }

    /** A Gallery address as a content address, from its MediaStore id. */
    fun galleryUri(collection: Uri, id: Long): Uri = ContentUris.withAppendedId(collection, id)
}

/** Keeps edits running while Grab Pro is in the background. */
class EditService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = when {
            Build.VERSION.SDK_INT >= 35 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else -> 0
        }
        try {
            ServiceCompat.startForeground(this, Downloads.NOTIF_EDIT, EditWork.progressNotification(this), type)
        } catch (e: Exception) {
            Log.w(App.TAG, "edit foreground: ${e.message}")
        }
        instance = this
        EditWork.pump(stopper)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android's daily limit for background work was reached: stop what's running; it can be started again.
        EditWork.jobs.value.filter { it.status == EditStatus.RUNNING || it.status == EditStatus.WAITING }.forEach { EditWork.cancel(it.id) }
        stopSelf()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var instance: EditService? = null
        private var last = 0L

        val stopper: () -> Unit = {
            instance?.let { s ->
                ServiceCompat.stopForeground(s, ServiceCompat.STOP_FOREGROUND_REMOVE)
                s.stopSelf()
            }
        }

        fun progress() {
            val s = instance ?: return
            val now = System.currentTimeMillis()
            if (now - last < 700) return
            last = now
            Downloads.post(Downloads.NOTIF_EDIT, EditWork.progressNotification(s))
        }
    }
}
