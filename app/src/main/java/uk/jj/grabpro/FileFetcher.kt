package uk.jj.grabpro

import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Downloads any file (a zip, a PDF, an APK, a picture) straight from its address, in several parts at once
 * when the server allows it, like the big download managers do. Pausing keeps every part's progress, so a
 * resume carries on from where each part stopped, even after the app is closed.
 *
 * Videos and sound go through the download engine instead (see [Yt]); this is for everything else.
 */
object FileFetcher {
    /** Downloads being told to stop (paused, cancelled, or parked by a rule). */
    private val stopping = ConcurrentHashMap.newKeySet<String>()

    fun stop(id: String) { stopping += id }

    /** The task's work has ended, so a stop asked of it is spent. Called once nothing of it is running any more. */
    fun forget(id: String) { stopping -= id }

    class Stopped : Exception("stopped")

    /** The server refused the address (403). Thrown at once when retrying would not help (see [fetch]'s retryForbidden). */
    class Forbidden : IOException("The server refused the request (403).")

    /** What the server said about the file. */
    data class Probe(val size: Long, val ranges: Boolean, val name: String?, val mime: String?, val etag: String?)

    /** One part: bytes [start, end] inclusive, of which [done] are saved. */
    internal class Part(val start: Long, val end: Long, val done: AtomicLong = AtomicLong(0)) {
        val length get() = end - start + 1
        /** A part with no known end (the server never said how big the file is) only ends when the server closes it. */
        val finished get() = end >= start && done.get() >= length
    }

    /**
     * How a file of [size] bytes is split: no splitting below 4 MB or when the server can't send parts,
     * otherwise up to [want] parts of at least 1 MB each.
     */
    internal fun plan(size: Long, ranges: Boolean, want: Int): List<Pair<Long, Long>> {
        if (size <= 0 || !ranges || want <= 1 || size < 4L * 1024 * 1024) return listOf(0L to size - 1)
        val n = want.coerceAtMost((size / (1024 * 1024)).toInt()).coerceAtLeast(1)
        val step = size / n
        return (0 until n).map { i ->
            val s = i * step
            val e = if (i == n - 1) size - 1 else (i + 1) * step - 1
            s to e
        }
    }

    /** The file name the server suggests in a Content-Disposition header, if any. */
    internal fun nameFromDisposition(h: String?): String? {
        if (h.isNullOrBlank()) return null
        Regex("""filename\*\s*=\s*[^']*'[^']*'([^;]+)""", RegexOption.IGNORE_CASE).find(h)?.let {
            return decode(it.groupValues[1].trim())
        }
        Regex("""filename\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE).find(h)?.let { return it.groupValues[1] }
        Regex("""filename\s*=\s*([^;]+)""", RegexOption.IGNORE_CASE).find(h)?.let { return it.groupValues[1].trim() }
        return null
    }

    /** Undoes an address's %20-style coding. A plus sign is a plus sign, and a stray % is left as it is. */
    private fun decode(s: String): String = try { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") } catch (_: IllegalArgumentException) { s }

    /** A sensible file name: the server's, else the address's last part, with an extension that matches the type. */
    internal fun chooseName(url: String, disposition: String?, mime: String?): String {
        val fromUrl = try {
            decode(URL(url).path.substringAfterLast('/'))
        } catch (_: Exception) { "" }
        var name = nameFromDisposition(disposition) ?: fromUrl.ifBlank { "download" }
        val cleanMime = mime?.substringBefore(';')?.trim()?.lowercase()
        val hasExt = name.substringAfterLast('.', "").let { it.length in 1..5 && it.all(Char::isLetterOrDigit) }
        if (!hasExt && cleanMime != null) {
            MimeTypeMap.getSingleton()?.getExtensionFromMimeType(cleanMime)?.let { name = "$name.$it" }
                ?: EXT_BY_MIME[cleanMime]?.let { name = "$name.$it" }
        }
        return safeFileName(name)
    }

    private val EXT_BY_MIME = mapOf(
        "application/pdf" to "pdf", "application/zip" to "zip", "image/jpeg" to "jpg", "image/png" to "png",
        "image/webp" to "webp", "image/gif" to "gif", "application/vnd.android.package-archive" to "apk", "text/plain" to "txt",
    )

    private val MOVED = setOf(301, 302, 303, 307, 308)

    /**
     * Asks for [url] and follows it wherever it has moved to. Android's own following stops when an address moves
     * from http to https, and carries the login on to any site it is sent to; here the login only goes to its own site.
     */
    private fun open(url: String, h: Headers, range: String?): HttpURLConnection {
        val start = URL(url)
        var at = start
        repeat(20) {
            val c = at.openConnection() as HttpURLConnection
            c.connectTimeout = 20_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = false
            h.userAgent?.let { c.setRequestProperty("User-Agent", it) }
            h.referer?.let { c.setRequestProperty("Referer", it) }
            if (sameSite(start.host, at.host) && !(start.protocol == "https" && at.protocol != "https")) h.cookie?.let { c.setRequestProperty("Cookie", it) }
            c.setRequestProperty("Accept-Encoding", "identity")
            if (range != null) c.setRequestProperty("Range", range)
            val next = try { if (c.responseCode in MOVED) c.getHeaderField("Location") else null } catch (e: IOException) { c.disconnect(); throw e }
            if (next == null) return c
            c.disconnect()
            at = URL(at, next)
            if (at.protocol != "http" && at.protocol != "https") throw IOException("The site sent an address Grab Pro can't open.")
        }
        throw IOException("The site keeps moving this address round in a circle.")
    }

    data class Headers(val userAgent: String?, val referer: String?, val cookie: String?)

    /** Asks for the first byte: that reveals the size, whether parts are allowed, the name and the type. */
    fun probe(url: String, h: Headers): Probe {
        val c = open(url, h, "bytes=0-0")
        try {
            val code = c.responseCode
            if (code == 403) throw Forbidden()
            if (code !in 200..299) throw IOException("The server answered $code.")
            val partial = code == 206
            val total = if (partial) c.getHeaderField("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull() ?: -1L
            else c.contentLengthLong
            val mime = c.contentType
            return Probe(total, partial && total > 0, chooseName(c.url.toString(), c.getHeaderField("Content-Disposition"), mime), mime, c.getHeaderField("ETag"))
        } finally {
            c.disconnect()
        }
    }

    /**
     * Fetches [url] into [dir]. Returns the finished file. [progress] gets (bytes saved, total or -1, bytes a second).
     * Throws [Stopped] if the task was told to stop; its progress is kept in [dir] for the next run.
     */
    fun fetch(
        id: String,
        url: String,
        dir: File,
        h: Headers,
        connections: Int,
        limitBytesPerSec: Long,
        /** Most bytes asked for in one request (0 = no cap). YouTube needs this; other servers don't. */
        chunk: Long = 0,
        /**
         * false: a 403 ends the fetch at once with [Forbidden] (the parts saved so far are kept), for callers that
         * can fetch a fresh address instead, as YouTube's sometimes stop working. true: retried like any other error.
         */
        retryForbidden: Boolean = true,
        progress: (Long, Long, Long) -> Unit,
    ): Pair<File, Probe> {
        dir.mkdirs()
        // A name no download can have, so a file that is itself called state.json is safe.
        val stateFile = File(dir, ".grabpro-state")
        val data = File(dir, "data.part")
        // A download that 1.0.5 left part-way kept its place in "state.json": carry on from it.
        if (!stateFile.exists() && data.isFile) File(dir, "state.json").takeIf { it.isFile }?.renameTo(stateFile)
        val p = probe(url, h)

        // Already fetched whole by an earlier run that was stopped after this point: use it as it is.
        if (p.size > 0 && stateFile.isFile) try {
            val o = JSONObject(stateFile.readText())
            val whole = o.optString("whole").takeIf { it.isNotEmpty() }?.let { File(dir, it) }
            if (whole != null && o.optLong("size") == p.size && o.optString("etag", "") == (p.etag ?: "") && whole.length() == p.size) return whole to p
        } catch (_: Exception) { }

        // Carry on from a saved plan only if it is for the same file (same size and, when known, same tag).
        var parts: List<Part> = emptyList()
        if (stateFile.isFile && data.isFile) try {
            val o = JSONObject(stateFile.readText())
            if (o.optLong("size") == p.size && o.optString("etag", "") == (p.etag ?: "") && p.ranges) {
                val a = o.getJSONArray("parts")
                parts = (0 until a.length()).map { i ->
                    val x = a.getJSONObject(i)
                    Part(x.getLong("s"), x.getLong("e"), AtomicLong(x.getLong("d")))
                }
            }
        } catch (_: Exception) { parts = emptyList() }
        if (parts.isEmpty()) {
            data.delete()
            parts = plan(p.size, p.ranges, connections).map { (s, e) -> Part(s, e) }
        }

        fun saveState() {
            val a = JSONArray()
            parts.forEach { a.put(JSONObject().put("s", it.start).put("e", it.end).put("d", it.done.get())) }
            stateFile.writeText(JSONObject().put("size", p.size).put("etag", p.etag ?: "").put("parts", a).toString())
        }

        val known = p.size > 0
        RandomAccessFile(data, "rw").use { if (known && it.length() != p.size) it.setLength(p.size) }
        val failure = AtomicReference<Throwable?>(null)
        val cancelled = AtomicBoolean(false)
        val limiter = Limiter(limitBytesPerSec)
        val pool = Executors.newFixedThreadPool(parts.count { !it.finished }.coerceAtLeast(1))
        try {
            for (part in parts) if (!part.finished) pool.execute {
                try {
                    fetchPart(url, h, data, part, known && p.ranges, limiter, chunk, retryForbidden) { id in stopping || failure.get() != null }
                } catch (_: Stopped) {
                    cancelled.set(true)
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
            pool.shutdown()
            var lastBytes = parts.sumOf { it.done.get() }
            var lastAt = System.currentTimeMillis()
            var lastSave = lastAt
            var speed = 0L
            while (!pool.awaitTermination(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                val now = System.currentTimeMillis()
                val bytes = parts.sumOf { it.done.get() }
                if (now - lastAt >= 900) {
                    val inst = (bytes - lastBytes) * 1000 / (now - lastAt)
                    speed = if (speed == 0L) inst else (speed * 6 + inst * 4) / 10
                    lastBytes = bytes; lastAt = now
                }
                progress(bytes, if (known) p.size else -1, speed)
                if (now - lastSave >= 1500) { saveState(); lastSave = now }
            }
        } finally {
            pool.shutdownNow()
            saveState()
        }
        failure.get()?.let { throw it as? IOException ?: IOException(it.message ?: it.toString(), it) }
        if (cancelled.get() || id in stopping) throw Stopped()
        if (known && parts.any { !it.finished }) throw IOException("The download stopped short. Try again to carry on.")

        val out = File(dir, p.name ?: "download")
        if (!data.renameTo(out)) throw IOException("Couldn't finish the file.")
        stateFile.writeText(JSONObject().put("size", p.size).put("etag", p.etag ?: "").put("whole", out.name).toString())
        return out to p
    }

    private fun fetchPart(url: String, h: Headers, data: File, part: Part, ranged: Boolean, limiter: Limiter, chunk: Long, retryForbidden: Boolean, stop: () -> Boolean) {
        var attempt = 0
        while (!ranged || !part.finished) {
            if (stop()) throw Stopped()
            val from = part.start + part.done.get()
            val to = if (chunk > 0) minOf(part.end, from + chunk - 1) else part.end
            var c: HttpURLConnection? = null
            try {
                c = open(url, h, if (ranged) "bytes=$from-$to" else null)
                val code = c.responseCode
                if (code == 403 && !retryForbidden) throw Forbidden()
                if (ranged && code != 206) throw IOException("The server stopped sending parts ($code).")
                if (!ranged && code !in 200..299) throw IOException("The server answered $code.")
                if (!ranged) part.done.set(0)
                RandomAccessFile(data, "rw").use { raf ->
                    if (!ranged) raf.setLength(0)       // starting over: nothing of an earlier try may be left on the end
                    raf.seek(part.start + part.done.get())
                    c.inputStream.use { input ->
                        val buf = ByteArray(64 * 1024)
                        var got = false
                        while (true) {
                            if (stop()) throw Stopped()
                            val n = input.read(buf)
                            // "Here it is", and then nothing: wait and try again a few times, not for ever.
                            if (n < 0) { if (ranged && !got) throw IOException("The server sent nothing."); break }
                            got = true
                            limiter.take(n)
                            raf.write(buf, 0, n)
                            part.done.addAndGet(n.toLong())
                            attempt = 0
                        }
                    }
                }
                if (!ranged) return              // a single unsized stream ends when the server closes it
            } catch (e: Stopped) {
                throw e
            } catch (e: Forbidden) {
                if (!retryForbidden) throw e
                if (++attempt > 6) throw e
                val wait = (1000L shl (attempt - 1)).coerceAtMost(30_000)
                val until = System.currentTimeMillis() + wait
                while (System.currentTimeMillis() < until) { if (stop()) throw Stopped(); Thread.sleep(200) }
            } catch (e: IOException) {
                if (++attempt > 6) throw e
                // Back off a little more each time: 1, 2, 4, 8, 16, 30 seconds.
                val wait = (1000L shl (attempt - 1)).coerceAtMost(30_000)
                val until = System.currentTimeMillis() + wait
                while (System.currentTimeMillis() < until) { if (stop()) throw Stopped(); Thread.sleep(200) }
            } finally {
                c?.disconnect()
            }
        }
    }

    /** Shared speed limit across all parts (0 = no limit). */
    private class Limiter(private val perSec: Long) {
        private var windowStart = System.currentTimeMillis()
        private var used = 0L
        @Synchronized fun take(n: Int) {
            if (perSec <= 0) return
            used += n
            val now = System.currentTimeMillis()
            val elapsed = now - windowStart
            if (elapsed >= 1000) { windowStart = now; used = n.toLong(); return }
            if (used >= perSec) {
                Thread.sleep(1000 - elapsed)
                windowStart = System.currentTimeMillis(); used = 0
            }
        }
    }
}
