package uk.jj.grabpro.edit

import android.content.Context
import android.util.Log
import org.json.JSONObject
import uk.jj.grabpro.App
import uk.jj.grabpro.Yt
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** What FFprobe found in a file. Width and height are as shown on screen (a phone's rotation already applied). */
data class MediaInfo(
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val vcodec: String,
    val acodec: String,
) {
    val portrait get() = height > width
}

/** Runs the FFmpeg and FFprobe that ship with Grab Pro's download engine, on the phone. Nothing is sent anywhere. */
object Ff {

    private fun lib(ctx: Context, name: String) = File(ctx.applicationInfo.nativeLibraryDir, name)

    private fun env(ctx: Context): Map<String, String> {
        val pk = File(ctx.noBackupFilesDir, "youtubedl-android/packages")
        val libs = listOf("python", "ffmpeg", "aria2c").map { File(pk, "$it/usr/lib").absolutePath }
        return mapOf("LD_LIBRARY_PATH" to libs.joinToString(":"), "HOME" to ctx.cacheDir.absolutePath, "TMPDIR" to ctx.cacheDir.absolutePath)
    }

    private fun process(ctx: Context, exe: String, args: List<String>): Process {
        if (!Yt.toolsReady()) throw IllegalStateException("Grab Pro's tools are still being set up. Try again in a moment.")
        val pb = ProcessBuilder(listOf(lib(ctx, exe).absolutePath) + args)
        pb.environment().putAll(env(ctx))
        pb.directory(ctx.cacheDir)
        return pb.start()
    }

    /** Reads a file's length, picture size and tracks. [input] is a path or a local address. Null if unreadable. */
    fun probe(ctx: Context, input: String): MediaInfo? = try {
        val p = process(ctx, "libffprobe.so", listOf("-v", "error", "-print_format", "json", "-show_streams", "-show_format", input))
        val err = StringBuilder()
        val t = thread(isDaemon = true) { try { p.errorStream.bufferedReader().forEachLine { if (err.length < 4000) err.appendLine(it) } } catch (_: Exception) { } }
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(60, TimeUnit.SECONDS)) p.destroy()
        t.join(1000)
        parseProbe(out).also { if (it == null) Log.w(App.TAG, "probe failed: $err") }
    } catch (e: Exception) {
        Log.w(App.TAG, "probe: ${e.message}"); null
    }

    internal fun parseProbe(json: String): MediaInfo? {
        val o = try { JSONObject(json.substring(json.indexOf('{').coerceAtLeast(0))) } catch (_: Exception) { return null }
        val streams = o.optJSONArray("streams") ?: return null
        var w = 0; var h = 0; var vcodec = ""; var acodec = ""; var hasV = false; var hasA = false
        var dur = (o.optJSONObject("format")?.optString("duration")?.toDoubleOrNull() ?: 0.0)
        for (i in 0 until streams.length()) {
            val s = streams.getJSONObject(i)
            when (s.optString("codec_type")) {
                "video" -> {
                    // Cover pictures inside sound files are "attached pictures", not video.
                    if (s.optJSONObject("disposition")?.optInt("attached_pic") == 1 || hasV) continue
                    hasV = true
                    w = s.optInt("width"); h = s.optInt("height"); vcodec = s.optString("codec_name")
                    var rot = s.optJSONObject("tags")?.optString("rotate")?.toIntOrNull() ?: 0
                    s.optJSONArray("side_data_list")?.let { sd ->
                        for (j in 0 until sd.length()) sd.optJSONObject(j)?.let { if (it.has("rotation")) rot = it.optInt("rotation") }
                    }
                    if (Math.floorMod(rot, 180) == 90) { val t = w; w = h; h = t }
                    if (dur <= 0) dur = s.optString("duration").toDoubleOrNull() ?: 0.0
                }
                "audio" -> if (!hasA) {
                    hasA = true; acodec = s.optString("codec_name")
                    if (dur <= 0) dur = s.optString("duration").toDoubleOrNull() ?: 0.0
                }
            }
        }
        if (!hasV && !hasA) return null
        return MediaInfo((dur * 1000).toLong(), w, h, hasV, hasA, vcodec, acodec)
    }

    /** The outcome of one FFmpeg run. [log] is the end of what FFmpeg wrote, for "Copy details". */
    data class Result(val ok: Boolean, val cancelled: Boolean, val log: String)

    /**
     * Runs FFmpeg with [args]. [lengthMs] (the length of what is being written) turns its progress into a
     * fraction for [progress]. Setting [cancel] stops it.
     */
    fun run(ctx: Context, args: List<String>, lengthMs: Long, cancel: AtomicBoolean, progress: (Float) -> Unit): Result {
        val full = listOf("-hide_banner", "-nostdin", "-y", "-loglevel", "error", "-progress", "pipe:1", "-nostats") + args
        val p = try { process(ctx, "libffmpeg.so", full) } catch (e: Exception) { return Result(false, false, e.message ?: "FFmpeg could not start") }
        val tail = AtomicReference(ArrayDeque<String>())
        val errReader = thread(isDaemon = true, name = "ffmpeg-err") {
            try {
                p.errorStream.bufferedReader().forEachLine { line ->
                    val q = tail.get()
                    synchronized(q) { q.addLast(line); while (q.size > 60) q.removeFirst() }
                }
            } catch (_: Exception) { }
        }
        val watcher = thread(isDaemon = true, name = "ffmpeg-cancel") {
            try {
                while (p.isAlive) {
                    if (cancel.get()) { p.destroy(); Thread.sleep(1500); if (p.isAlive) p.destroyForcibly(); break }
                    Thread.sleep(200)
                }
            } catch (_: InterruptedException) { }
        }
        try {
            p.inputStream.bufferedReader().forEachLine { line ->
                outTimeMs(line)?.let { if (lengthMs > 0) progress((it.toFloat() / lengthMs).coerceIn(0f, 1f)) }
                if (line == "progress=end") progress(1f)
            }
        } catch (_: Exception) { }
        val code = try { p.waitFor() } catch (_: InterruptedException) { p.destroy(); -1 }
        watcher.interrupt()
        errReader.join(1000)
        val log = tail.get().let { q -> synchronized(q) { q.joinToString("\n") } }
        return Result(code == 0 && !cancel.get(), cancel.get(), log)
    }

    /** "out_time_us=12345678" (or out_time_ms, which FFmpeg also gives in microseconds) -> milliseconds. */
    internal fun outTimeMs(line: String): Long? {
        if (!line.startsWith("out_time_us=") && !line.startsWith("out_time_ms=")) return null
        val us = line.substringAfter('=').trim().toLongOrNull() ?: return null
        return if (us < 0) null else us / 1000
    }
}
