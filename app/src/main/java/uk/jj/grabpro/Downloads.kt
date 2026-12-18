package uk.jj.grabpro

import android.app.Notification
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.util.Log
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The download engine room: works through the saved queue, as many at a time as the setting allows, and keeps
 * Android from stopping the app while it does.
 *
 * Videos and sound go through yt-dlp (with aria2c for faster downloads); other files and pictures go through
 * [FileFetcher]. Each task works in its own temp folder, kept on pause or failure so it can carry on.
 *
 * Keeping the work alive: on Android 14 and later a "user-initiated data transfer" job ([DownloadJob]) is used,
 * which Android does not cut off after a few hours the way it now does with ordinary background services.
 * On older phones, or if Android refuses the job, a foreground service ([DownloadService]) does the same.
 */
object Downloads {
    const val NOTIF_ID = 1
    const val NOTIF_SUBS = 5
    const val NOTIF_EDIT = 4
    private const val JOB_ID = 4100

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var running = 0
    private var wake: PowerManager.WakeLock? = null
    private val lastNotify = AtomicLong(0)
    private val lastTick = ConcurrentHashMap<String, Long>()
    private lateinit var app: Context

    /** The thing currently keeping the app alive for downloads, told when the queue runs dry. */
    interface Host {
        fun progress(n: Notification)
        fun finished()
    }

    @Volatile var host: Host? = null

    fun init(ctx: Context) { app = ctx.applicationContext }

    /** Make sure the queue is being worked through. Call after adding or re-queuing tasks. */
    fun kick(ctx: Context) {
        val c = ctx.applicationContext
        if (host != null) { main.post { pump() }; return }
        if (!DownloadStore.tasks.value.any { it.status == Status.QUEUED }) { Scheduler.arm(c); return }
        if (Build.VERSION.SDK_INT >= 34 && scheduleJob(c)) return
        try {
            c.startForegroundService(Intent(c, DownloadService::class.java))
        } catch (e: Exception) {
            Log.w(App.TAG, "could not start download service: ${e.message}")
            // Last resort while the app is open: run without a keeper.
            main.post { pump() }
        }
    }

    @androidx.annotation.RequiresApi(34)
    private fun scheduleJob(c: Context): Boolean = try {
        val js = c.getSystemService(JobScheduler::class.java)
        // Re-made each time, so a changed Wi-Fi-only setting takes effect at once.
        js.cancel(JOB_ID)
        run {
            val queued = DownloadStore.tasks.value.filter { it.status == Status.QUEUED }
            val info = JobInfo.Builder(JOB_ID, ComponentName(c, DownloadJob::class.java))
                .setUserInitiated(true)
                // With Wi-Fi only on, Android itself starts the job when Wi-Fi comes back, even with the app closed.
                .setRequiredNetworkType(if (Prefs.wifiOnly.value) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                .setEstimatedNetworkBytes(queued.sumOf { it.totalBytes.coerceAtLeast(50L * 1024 * 1024) }, 0)
                .build()
            js.schedule(info) == JobScheduler.RESULT_SUCCESS
        }
    } catch (e: Exception) {
        Log.i(App.TAG, "transfer job not allowed now, using the service: ${e.message}")
        false
    }

    /** Starts waiting downloads up to the allowed number; lets the host go when nothing is left. Main thread only. */
    fun pump() {
        synchronized(lock) {
            val max = Prefs.parallel.value.coerceIn(1, 3)
            while (running < max && Net.downloadsAllowed) {
                val task = DownloadStore.claimNext() ?: break
                running++
                scope.launch {
                    try {
                        run(task)
                    } catch (e: Exception) {
                        Log.e(App.TAG, "download crashed", e)
                        DownloadStore.update(task.id, persist = true) { copy(status = Status.FAILED, error = e.message ?: e.toString(), speed = 0) }
                    } finally {
                        lastTick.remove(task.id)
                        synchronized(lock) { running-- }
                        main.post { pump() }
                    }
                }
            }
            Scheduler.arm(app)          // anything set to start later, or waiting for its time window, gets its alarm
            if (running == 0) {
                releaseWake()
                val had = host
                host?.finished()
                // Waiting only for Wi-Fi: leave a transfer job pending that Android starts when Wi-Fi is back.
                if (had != null && Build.VERSION.SDK_INT >= 34 && Prefs.wifiOnly.value && !Net.wifi.value &&
                    DownloadStore.tasks.value.any { it.status == Status.QUEUED }) scheduleJob(app)
            } else {
                acquireWake()
                host?.progress(progressNotification())
            }
        }
    }

    /** Puts running downloads back in the queue with their partial files kept (a rule stopped them). */
    fun park() {
        DownloadStore.tasks.value.filter { it.status == Status.RUNNING }.forEach {
            DownloadStore.update(it.id, persist = true) { copy(status = Status.QUEUED, eta = -1, phase = "", speed = 0) }
            stopWork(it.id)
        }
    }

    private fun stopWork(id: String) {
        try { YoutubeDL.getInstance().destroyProcessById(id) } catch (_: Exception) { }
        FileFetcher.stop(id)
    }

    // ---- one download ----

    private fun run(task: Task) {
        val tmp = File(tmpRoot(app), task.id).apply { mkdirs() }
        if (!roomFor(task, tmp)) return
        when (task.kind) {
            Kind.MEDIA -> runMedia(task, tmp)
            Kind.FILE, Kind.IMAGE -> runFile(task, tmp)
        }
    }

    /** Refuses to start when the phone is nearly full, rather than failing half way. */
    private fun roomFor(task: Task, dir: File): Boolean {
        val free = try { StatFs(dir.absolutePath).availableBytes } catch (_: Exception) { Long.MAX_VALUE }
        // A video is fetched as picture and sound, then joined into a new file: room for both copies is needed
        // (less whatever an earlier, paused run already saved).
        val copies = if (task.kind == Kind.MEDIA) 2 else 1
        val need = maxOf(200L * 1024 * 1024, task.totalBytes * copies + task.totalBytes / 10 - task.doneBytes.coerceAtLeast(0))
        if (free >= need) return true
        DownloadStore.update(task.id, persist = true) {
            copy(status = Status.FAILED, phase = "", speed = 0, error = "Not enough space: ${humanSize(free)} free, this needs about ${humanSize(need)}. Free some up, then tap Retry.")
        }
        return false
    }

    /**
     * One YouTube video goes to the YouTube engine (NewPipe) first. Returns true when it finished or was stopped;
     * false (with [npFailure] set) to hand the task to yt-dlp. Sponsor cutting is yt-dlp's, so those go straight there.
     */
    private fun runYouTube(task: Task, tmp: File, npFailure: Array<EngineException?>): Boolean {
        if (!Np.handles(task.url) || task.playlistItem > 0 || Yt.sponsorCut(task.url) != null) return false
        try {
            val file = Np.download(app, task, tmp, stopped = { stateOf(task.id) != Status.RUNNING }) { phase, done, total, speed ->
                val now = System.currentTimeMillis()
                if (phase == "Downloading" && now - (lastTick[task.id] ?: 0L) < 400) return@download
                lastTick[task.id] = now
                DownloadStore.update(task.id) {
                    if (status != Status.RUNNING) this
                    else if (phase == "Downloading") copy(
                        phase = phase, doneBytes = done, totalBytes = if (total > 0) total else totalBytes, speed = speed,
                        progress = if (total > 0) done * 100f / total else -1f,
                        eta = if (total > 0 && speed > 0) (total - done) / speed else -1,
                    )
                    else copy(phase = phase, speed = 0, eta = -1, progress = if (total > 0) done * 100f / total else -1f)
                }
                notifyThrottled()
            }
            if (gone(task.id)) { tmp.deleteRecursively(); return true }
            DownloadStore.update(task.id) { copy(phase = "Saving", progress = 100f, speed = 0) }
            val base = if (task.fixedName != null) file.nameWithoutExtension
            else Library.templateName(task.title, task.site, Prefs.nameTemplate.value)
            finish(task, file, "$base.${file.extension}", task.audioFormat != null)
            tmp.deleteRecursively()
            return true
        } catch (_: FileFetcher.Stopped) {
            if (gone(task.id)) tmp.deleteRecursively()
            return true
        } catch (e: Exception) {
            if (gone(task.id)) { tmp.deleteRecursively(); return true }
            if (stateOf(task.id) != Status.RUNNING) return true
            Log.w(App.TAG, "YouTube engine failed, trying yt-dlp: ${e.message}")
            npFailure[0] = Np.failure(e)
            // Its part-files are no use to yt-dlp: free the space before the backup starts.
            tmp.listFiles()?.filter { it.isDirectory && it.name.startsWith("np-") }?.forEach { it.deleteRecursively() }
            tmp.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
            DownloadStore.update(task.id) { copy(phase = "Trying the backup engine", progress = -1f, speed = 0) }
            return false
        }
    }

    private fun runMedia(task: Task, tmp: File) {
        val npFailure = arrayOfNulls<EngineException>(1)
        if (runYouTube(task, tmp, npFailure)) return
        var withCookies = task.cookies
        var plain = task.plain
        while (true) {
            val cookieFile = if (withCookies) Cookies.write(app, task.id, listOf(task.pageUrl, task.url, task.referer), task.privateSession) else null
            try {
                if (stateOf(task.id) != Status.RUNNING) { if (gone(task.id)) tmp.deleteRecursively(); return }
                val (aria, cert) = Yt.aria(app)
                val request = Yt.downloadRequest(task.copy(plain = plain), tmp, cookieFile, aria, cert)
                Yt.engine {
                    YoutubeDL.getInstance().execute(request, task.id, false) { progress, eta, line -> tick(task.id, progress, eta, line) }
                }
                if (gone(task.id)) { tmp.deleteRecursively(); return }

                val file = tmp.listFiles()
                    ?.filter { it.isFile && it.extension.lowercase() !in LEFTOVERS }
                    ?.maxByOrNull { it.length() }
                    ?: throw IOException("The engine finished but produced no file.")

                DownloadStore.update(task.id) { copy(phase = "Saving", progress = 100f, speed = 0) }
                // The chosen name pattern, unless the user typed a name of their own.
                val base = if (task.fixedName != null) file.nameWithoutExtension
                else Library.templateName(task.title, task.site, Prefs.nameTemplate.value)
                val name = "$base.${file.extension}"
                finish(task, file, name, task.audioFormat != null)
                tmp.deleteRecursively()
                return
            } catch (_: YoutubeDL.CanceledException) {
                // Stopped on purpose. Cancelled or removed: delete the partial file. Paused or parked: keep it to resume.
                if (gone(task.id)) tmp.deleteRecursively()
                return
            } catch (e: Exception) {
                if (gone(task.id)) { tmp.deleteRecursively(); return }
                if (stateOf(task.id) != Status.RUNNING) return
                // Faster downloads didn't work with this site: carry on with the plain downloader.
                if (!plain && Yt.connections() > 1) {
                    plain = true
                    DownloadStore.update(task.id, persist = true) { copy(plain = true, phase = "Retrying the standard way", progress = -1f) }
                    continue
                }
                // One more go with the browser's login for this site, if it has one.
                if (!withCookies && Cookies.has(task.privateSession, task.pageUrl, task.url)) {
                    withCookies = true
                    DownloadStore.update(task.id) { copy(phase = "Retrying with your login", progress = -1f) }
                    continue
                }
                var failure = when (e) {
                    is EngineException -> e
                    is YoutubeDLException -> Yt.failure(app, e.message)
                    else -> EngineException(e.message ?: e.toString(), e.stackTraceToString().take(4000))
                }
                // Both engines' reasons go in the copied error; YouTube's bot check (a VPN, nearly always) is named first.
                npFailure[0]?.let { np ->
                    val log = "YouTube engine: ${np.message}\n${np.log}\n\nBackup engine: ${failure.message}\n${failure.log}"
                    failure = if (np.botCheck || failure.botCheck) EngineException(Yt.botMessage(), log, true) else EngineException(failure.message ?: "Failed", log)
                }
                fail(task, failure.message ?: "Failed", failure.log, withCookies)
                return
            } finally {
                cookieFile?.delete()
            }
        }
    }

    private fun runFile(task: Task, tmp: File) {
        val cookie = if (Prefs.useLogin.value || task.cookies) try {
            (if (task.privateSession) Cookies.privateJar ?: CookieManager.getInstance() else CookieManager.getInstance()).getCookie(task.url)
        } catch (_: Exception) { null } else null
        try {
            DownloadStore.update(task.id) { copy(phase = "Connecting") }
            val (file, probe) = FileFetcher.fetch(
                task.id, task.url, tmp, FileFetcher.Headers(task.userAgent, task.referer ?: task.pageUrl, cookie),
                Yt.connections(), Yt.limitBytes(),
            ) { done, total, speed ->
                DownloadStore.update(task.id) {
                    if (status != Status.RUNNING) this
                    else copy(
                        phase = "Downloading", doneBytes = done, totalBytes = if (total > 0) total else totalBytes, speed = speed,
                        progress = if (total > 0) done * 100f / total else -1f,
                        eta = if (total > 0 && speed > 0) (total - done) / speed else -1,
                    )
                }
                notifyThrottled()
            }
            if (gone(task.id)) { tmp.deleteRecursively(); return }
            DownloadStore.update(task.id) { copy(phase = "Saving", progress = 100f, speed = 0, mime = probe.mime ?: mime) }
            val name = task.fixedName?.let { n -> if (n.contains('.')) n else "$n.${file.extension}" }?.let(::safeFileName) ?: file.name
            finish(task.copy(mime = probe.mime ?: task.mime), file, name, false)
            tmp.deleteRecursively()
        } catch (_: FileFetcher.Stopped) {
            if (gone(task.id)) tmp.deleteRecursively()
        } catch (e: Exception) {
            if (gone(task.id)) { tmp.deleteRecursively(); return }
            if (stateOf(task.id) != Status.RUNNING) return
            val msg = when {
                e.message?.contains("ENOSPC") == true || e.message?.contains("No space") == true -> "Your phone is out of storage space. Free some up, then tap Retry."
                e is java.net.UnknownHostException -> "Could not reach the site. Check your connection."
                else -> e.message ?: "The download failed."
            }
            fail(task, msg, "Grab Pro ${BuildConfig.VERSION_NAME}\n${task.url}\n${e.stackTraceToString().take(3000)}", task.cookies)
        }
    }

    private fun finish(task: Task, file: File, name: String, audio: Boolean) {
        val kind = if (task.kind == Kind.MEDIA && audio) Kind.MEDIA else task.kind
        // Seal downloads into the vault (optional): straight in, never touching a shared folder. Works while locked.
        VaultActions.autoSeal(app, file, name, task.site ?: "")?.let { id ->
            DownloadStore.update(task.id, persist = true) {
                copy(status = Status.DONE, progress = 100f, phase = "", speed = 0, outputUri = "vault:$id", outputName = name, folder = "Vault")
            }
            post(task.id.hashCode(), resultNotification("Downloaded into the vault", if (Prefs.lockOn.value) "Sealed. Unlock Grab Pro to open it." else name, openAppIntent()))
            return
        }
        val (uri, savedName, folder) = if (task.privateFile) {
            val (u, n) = Library.keepPrivate(app, file, name)
            Triple(u, n, "Private")
        } else {
            val s = Library.save(app, file, name, kind, task.site, task.mime)
            Triple(s.uri, s.name, s.folder)
        }
        DownloadStore.update(task.id, persist = true) {
            copy(status = Status.DONE, progress = 100f, phase = "", speed = 0, outputUri = uri.toString(), outputName = savedName, folder = folder)
        }
        post(task.id.hashCode(), resultNotification("Downloaded", savedName, openIntent(uri, savedName, task)))
    }

    private fun fail(task: Task, message: String, log: String, cookies: Boolean) {
        DownloadStore.update(task.id, persist = true) {
            copy(status = Status.FAILED, phase = "", speed = 0, error = message, log = log, cookies = cookies)
        }
        post(task.id.hashCode(), resultNotification("Download failed", task.title, openAppIntent()))
    }

    private fun stateOf(id: String): Status? = DownloadStore.get(id)?.status

    /** Cancelled or removed from the list: nothing of it should be kept. */
    private fun gone(id: String): Boolean = stateOf(id).let { it == null || it == Status.CANCELLED }

    /** Engine output line -> queue state. Throttled: the engine can print many lines a second. */
    private fun tick(id: String, progress: Float, eta: Long, line: String) {
        val phase = when {
            line.startsWith("[Merger]") || line.startsWith("[VideoRemuxer]") || line.startsWith("[Fixup") ||
                line.startsWith("[EmbedSubtitle]") || line.startsWith("[Metadata]") || line.startsWith("[EmbedThumbnail]") -> "Finishing"
            line.startsWith("[ExtractAudio]") -> "Converting audio"
            line.startsWith("[download]") || line.startsWith("[#") -> "Downloading"
            else -> null
        }
        val now = System.currentTimeMillis()
        val last = lastTick[id] ?: 0L
        if ((phase == null || phase == "Downloading") && now - last < 400) return
        lastTick[id] = now
        // The library only reports a percentage once the engine prints a time estimate; read it directly as well.
        val aria = Yt.ariaProgress(line)
        val percent = aria?.first ?: PERCENT.find(line)?.groupValues?.get(1)?.toFloatOrNull() ?: progress
        val speed = aria?.second ?: SPEED.find(line)?.groupValues?.get(1)?.let { Yt.bytes(it) }
        val etaNow = aria?.third?.takeIf { it >= 0 } ?: eta
        DownloadStore.update(id) {
            if (status != Status.RUNNING) this
            else copy(
                progress = if (phase == "Finishing" || phase == "Converting audio") 100f else if (percent >= 0f) percent else this.progress,
                eta = etaNow,
                phase = phase ?: this.phase,
                speed = if (phase == "Finishing" || phase == "Converting audio") 0 else speed ?: this.speed,
            )
        }
        notifyThrottled()
    }

    private fun notifyThrottled() {
        val now = System.currentTimeMillis()
        if (now - lastNotify.get() >= 1000) {
            lastNotify.set(now)
            host?.progress(progressNotification()) ?: post(NOTIF_ID, progressNotification())
        }
    }

    // ---- keeping the phone awake ----

    private fun acquireWake() {
        if (wake?.isHeld == true) return
        try {
            val pm = app.getSystemService(PowerManager::class.java)
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "grabpro:download").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        } catch (e: Exception) {
            Log.w(App.TAG, "wake lock: ${e.message}")
        }
    }

    private fun releaseWake() {
        try { if (wake?.isHeld == true) wake?.release() } catch (_: Exception) { }
        wake = null
    }

    // ---- notifications ----

    fun post(id: Int, n: Notification) {
        try { NotificationManagerCompat.from(app).notify(id, n) } catch (_: SecurityException) { /* permission declined */ }
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        app, 0, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_TAB, "downloads"),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Tapping a "Downloaded" notification plays a video or sound file in Grab Pro's own player; other files open the Files tab. */
    private fun openIntent(uri: Uri, name: String, task: Task): PendingIntent =
        if (task.kind == Kind.MEDIA || Library.isVideo(name) || Library.isAudio(name)) PendingIntent.getActivity(
            app, uri.hashCode(), uk.jj.grabpro.play.PlayerActivity.intent(app, uri, name), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        ) else openAppIntent()

    fun progressNotification(): Notification {
        val all = DownloadStore.tasks.value
        val active = all.filter { it.status == Status.RUNNING }
        val queued = all.count { it.status == Status.QUEUED }
        val known = active.filter { it.progress >= 0 }
        val pct = if (known.isEmpty()) -1 else known.map { it.progress }.average().toInt()
        val speed = active.sumOf { it.speed }
        val title = when (active.size) {
            0 -> Net.blockedReason() ?: "Preparing downloads"
            1 -> active[0].title
            else -> "${active.size} downloads running"
        }
        val text = buildString {
            if (active.size == 1) {
                append(active[0].phase.ifBlank { "Starting" })
                if (pct in 0..99) append(" · $pct%")
            } else if (pct >= 0) append("$pct% overall")
            if (speed > 0) append(" · ${humanSize(speed)}/s")
            fmtEta(active.singleOrNull()?.eta ?: -1).takeIf { it.isNotEmpty() && pct in 0..99 }?.let { append(" · $it") }
            if (queued > 0) append(if (isEmpty()) "$queued waiting" else " · $queued waiting")
        }
        return NotificationCompat.Builder(app, App.CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setColor(0xFFFF3B55.toInt())
            .setProgress(100, pct.coerceAtLeast(0), pct < 0)
            .build()
    }

    private fun resultNotification(title: String, text: String, intent: PendingIntent): Notification =
        NotificationCompat.Builder(app, App.CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(intent)
            .setColor(0xFFFF3B55.toInt())
            .setAutoCancel(true)
            .build()

    /** A tap-to-open notice with no progress: subscriptions, finished edits. */
    fun simpleNotification(ctx: Context, title: String, text: String, tab: String = "downloads", icon: Int = R.drawable.ic_download): Notification =
        NotificationCompat.Builder(ctx, App.CHANNEL_DONE)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(PendingIntent.getActivity(
                ctx, tab.hashCode(), Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_TAB, tab),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ))
            .setColor(0xFFFF3B55.toInt())
            .setAutoCancel(true)
            .build()

    // ---- controls used by the screens ----

    /** Stops one download for good. A running one has its work ended; its partial file is removed. */
    fun cancel(ctx: Context, id: String) {
        val wasRunning = DownloadStore.get(id)?.status == Status.RUNNING
        DownloadStore.update(id, persist = true) { copy(status = Status.CANCELLED, phase = "", progress = -1f, speed = 0) }
        if (wasRunning) stopWork(id) else File(tmpRoot(ctx), id).deleteRecursively()
        Scheduler.arm(ctx)
    }

    /** Pauses one download, keeping what it has so far. */
    fun pause(ctx: Context, id: String) {
        val t = DownloadStore.get(id) ?: return
        if (!t.active) return
        DownloadStore.update(id, persist = true) { copy(status = Status.PAUSED, eta = -1, phase = "", speed = 0) }
        if (t.status == Status.RUNNING) stopWork(id)
        Scheduler.arm(ctx)
    }

    /** Carries on a paused download, retries a failed one, or starts a scheduled one now. */
    fun resume(ctx: Context, id: String) {
        DownloadStore.requeue(id)
        kick(ctx)
    }

    fun pauseAll(ctx: Context) = DownloadStore.tasks.value.filter { it.active }.forEach { pause(ctx, it.id) }

    fun resumeAll(ctx: Context) {
        DownloadStore.tasks.value.filter { it.status == Status.PAUSED }.forEach { DownloadStore.requeue(it.id) }
        kick(ctx)
    }

    private val LEFTOVERS = setOf("part", "ytdl", "json", "txt", "tmp", "vtt", "srt", "jpg", "jpeg", "png", "webp", "aria2")
    private val PERCENT = Regex("""\[download\]\s+(\d+(?:\.\d+)?)%""")
    private val SPEED = Regex("""\bat\s+~?\s*([\d.]+\s*[KMG]?i?B)/s""")
}
