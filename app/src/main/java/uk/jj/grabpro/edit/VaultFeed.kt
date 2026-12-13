package uk.jj.grabpro.edit

import android.content.Context
import android.util.Log
import uk.jj.grabpro.App
import uk.jj.grabpro.secure.Vault
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * Lets FFmpeg read a vault file without it ever being written out plain: a tiny web server on the phone's own
 * loopback address (unreachable from other devices) hands out the file a block at a time, decrypting as it
 * goes. Each address carries a random secret, so other apps on the phone can't guess it, and the server stops
 * the moment the edit ends. If Grab Pro locks, reading stops.
 */
class VaultFeed(private val ctx: Context, private val items: List<Vault.Item>) : AutoCloseable {
    private val token = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    @Volatile private var open = true

    init {
        thread(isDaemon = true, name = "vault-feed") {
            while (open) {
                val s = try { server.accept() } catch (_: Exception) { break }
                thread(isDaemon = true, name = "vault-feed-conn") { serve(s) }
            }
        }
    }

    /** The local address FFmpeg reads item [i] from. */
    fun url(i: Int): String = "http://127.0.0.1:${server.localPort}/$token/$i"

    private fun serve(s: Socket) = s.use { sock ->
        try {
            sock.soTimeout = 60_000
            val inp = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
            val out = sock.getOutputStream()
            while (open) {
                val request = inp.readLine() ?: return
                val headers = HashMap<String, String>()
                while (true) {
                    val h = inp.readLine() ?: return
                    if (h.isEmpty()) break
                    val c = h.indexOf(':')
                    if (c > 0) headers[h.substring(0, c).trim().lowercase()] = h.substring(c + 1).trim()
                }
                val parts = request.split(' ')
                val method = parts.getOrNull(0) ?: return
                val path = parts.getOrNull(1) ?: return
                val item = if (path.startsWith("/$token/")) path.substringAfterLast('/').toIntOrNull()?.let { items.getOrNull(it) } else null
                if (item == null || (method != "GET" && method != "HEAD")) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); return
                }
                val (from, to) = range(headers["range"], item.size) ?: run {
                    out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */${item.size}\r\nContent-Length: 0\r\n\r\n".toByteArray()); out.flush()
                    null
                } ?: continue
                val partial = headers.containsKey("range")
                val len = to - from + 1
                val head = buildString {
                    append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                    append("Content-Type: application/octet-stream\r\nAccept-Ranges: bytes\r\nContent-Length: $len\r\n")
                    if (partial) append("Content-Range: bytes $from-$to/${item.size}\r\n")
                    append("\r\n")
                }
                out.write(head.toByteArray(Charsets.ISO_8859_1))
                if (method == "GET") send(item, from, len, out)
                out.flush()
            }
        } catch (_: Exception) {
            // FFmpeg closes connections when it seeks; that is normal.
        }
    }

    private fun send(item: Vault.Item, from: Long, len: Long, out: OutputStream) {
        Vault.reader(ctx, item).use { r ->
            val buf = ByteArray(256 * 1024)
            var pos = from
            val end = from + len
            while (pos < end && open) {
                val n = r.read(pos, buf, 0, minOf(buf.size.toLong(), end - pos).toInt())
                if (n <= 0) break
                out.write(buf, 0, n)
                pos += n
            }
            buf.fill(0)
        }
    }

    override fun close() {
        open = false
        try { server.close() } catch (e: Exception) { Log.w(App.TAG, "feed close: ${e.message}") }
    }

    companion object {
        /** "bytes=100-" / "bytes=100-199" / none -> inclusive (from, to), or null if outside the file. */
        internal fun range(header: String?, size: Long): Pair<Long, Long>? {
            if (header == null || !header.startsWith("bytes=")) return if (size > 0) 0L to size - 1 else 0L to -1L
            val spec = header.removePrefix("bytes=").substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash < 0) return null
            val a = spec.substring(0, dash).trim()
            val b = spec.substring(dash + 1).trim()
            return if (a.isEmpty()) {
                val n = b.toLongOrNull() ?: return null
                (size - n).coerceAtLeast(0) to size - 1
            } else {
                val from = a.toLongOrNull() ?: return null
                if (from >= size) return null
                val to = (b.toLongOrNull() ?: (size - 1)).coerceAtMost(size - 1)
                if (to < from) null else from to to
            }
        }
    }
}
