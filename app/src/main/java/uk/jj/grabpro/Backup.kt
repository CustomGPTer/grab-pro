package uk.jj.grabpro

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import uk.jj.grabpro.secure.Argon2
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The encrypted backup file: settings, shortcuts, history, subscriptions and collections, locked with a password
 * the user chooses (Argon2id, then AES-256-GCM). It can be restored on this phone or a new one. The vault, the
 * app lock and downloaded files are not in it: the vault is tied to this phone on purpose.
 */
object Backup {
    private val MAGIC = "GRPBAK01".toByteArray(Charsets.US_ASCII)
    private const val HEADER = 8 + 16 + 12 + 12          // magic, salt, Argon2 memory/passes/lanes, nonce
    const val MIN_PASSWORD = 8
    /** Strong enough to make guessing slow: 64 MB, 3 passes. Lighter settings are only used by the tests. */
    @Volatile var params = Argon2.Params(65536, 3, 1)

    class WrongPassword : Exception("That password doesn't open this backup.")
    class NotABackup : Exception("That file isn't a Grab Pro backup.")

    /** Everything that goes in, as JSON. */
    fun gather(): JSONObject = JSONObject()
        .put("format", 1)
        .put("made", System.currentTimeMillis())
        .put("settings", Prefs.export())
        .put("places", Places.exportJson())
        .put("subscriptions", JSONArray().apply { Subs.list.value.forEach { put(it.toJson()) } })
        .put("collections", JSONArray().apply { Shelves.collections.value.forEach { put(it.toJson()) } })

    fun seal(json: JSONObject, password: String, rnd: SecureRandom = SecureRandom()): ByteArray {
        val salt = ByteArray(16).also(rnd::nextBytes)
        val nonce = ByteArray(12).also(rnd::nextBytes)
        val p = params
        val header = ByteBuffer.allocate(HEADER).put(MAGIC).put(salt).putInt(p.memoryKb).putInt(p.iterations).putInt(p.parallelism).put(nonce).array()
        val key = Argon2.hash(password.toByteArray(Charsets.UTF_8), salt, p, 32)
        try {
            val plain = ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(json.toString().toByteArray(Charsets.UTF_8)) } }.toByteArray()
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            c.updateAAD(header)
            return header + c.doFinal(plain)
        } finally { key.fill(0) }
    }

    fun open(bytes: ByteArray, password: String): JSONObject {
        if (bytes.size < HEADER + 16 || !bytes.copyOfRange(0, 8).contentEquals(MAGIC)) throw NotABackup()
        val b = ByteBuffer.wrap(bytes)
        b.position(8)
        val salt = ByteArray(16).also { b.get(it) }
        val mem = b.int; val passes = b.int; val lanes = b.int
        val nonce = ByteArray(12).also { b.get(it) }
        // A damaged or hostile file must not be able to ask for huge amounts of memory or time.
        if (mem !in 8..262_144 || passes !in 1..10 || lanes !in 1..8) throw NotABackup()
        val key = Argon2.hash(password.toByteArray(Charsets.UTF_8), salt, Argon2.Params(mem, passes, lanes), 32)
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            c.updateAAD(bytes, 0, HEADER)
            val plain = try { c.doFinal(bytes, HEADER, bytes.size - HEADER) } catch (_: AEADBadTagException) { throw WrongPassword() }
            val text = GZIPInputStream(ByteArrayInputStream(plain)).use { it.readBytes() }.toString(Charsets.UTF_8)
            return JSONObject(text)
        } finally { key.fill(0) }
    }

    /** Puts a backup back. Subscriptions are added to any already here; everything else is replaced. */
    fun restore(ctx: Context, o: JSONObject): String {
        o.optJSONObject("settings")?.let { Prefs.import(it) }
        o.optJSONObject("places")?.let { Places.importJson(it) }
        val subs = o.optJSONArray("subscriptions")?.let { a -> (0 until a.length()).mapNotNull { try { Sub.fromJson(a.getJSONObject(it)) } catch (_: Exception) { null } } }.orEmpty()
        val added = subs.filterNot { s -> Subs.has(s.url) }
        if (added.isNotEmpty()) synchronized(Subs) { Subs.list.value = Subs.list.value + added }
        Subs.list.value.firstOrNull()?.let { Subs.update(it.id) { this } }     // saves
        o.optJSONArray("collections")?.let { a -> Shelves.replaceAll((0 until a.length()).mapNotNull { try { LibCollection.fromJson(a.getJSONObject(it)) } catch (_: Exception) { null } }) }
        Subs.schedule(ctx)
        App.applyTheme(ctx)
        return buildString {
            append("Restored your settings, shortcuts and history")
            if (added.isNotEmpty()) append(", ${added.size} subscription${if (added.size == 1) "" else "s"}")
            val n = o.optJSONArray("collections")?.length() ?: 0
            if (n > 0) append(" and $n collection${if (n == 1) "" else "s"}")
            append(".")
        }
    }

    fun fileName(now: Long = System.currentTimeMillis()): String =
        "Grab Pro backup " + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.UK).format(java.util.Date(now)) + ".grabpro"
}
