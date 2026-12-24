package uk.jj.grabpro

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import uk.jj.grabpro.secure.Keyring
import uk.jj.grabpro.secure.SealBox
import uk.jj.grabpro.secure.Vault
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * What the vault buttons do. The vault needs the app lock: its PIN or password is the vault's key.
 *  - Seal: encrypts a file into the vault, checks the sealed copy matches, then deletes the plain one.
 *  - Copy out: a normal copy goes into Grab Pro's folders (Movies, Music, Pictures or Download); the vault keeps its own.
 *  - Move out: the same, and it leaves the vault.
 */
object VaultActions {
    /** Room kept free beyond the second copy that sealing needs while it works. */
    private const val HEADROOM = 64L * 1024 * 1024

    fun canSeal(): Boolean = Prefs.lockOn.value && Keyring.unlocked

    private fun roomFor(ctx: Context, bytes: Long): Boolean {
        val free = try { ctx.filesDir.usableSpace.takeIf { it > 0 } ?: Long.MAX_VALUE } catch (_: Exception) { Long.MAX_VALUE }
        return free >= bytes + HEADROOM
    }

    /** Seals a file Grab Pro holds itself (a private one or a finished download). Returns null on success, else why not. */
    fun sealFile(ctx: Context, file: File, source: String = ""): String? {
        if (!canSeal()) return "Turn on the app lock in Settings first. The vault uses its PIN or password as the key."
        if (!file.isFile) return "That file isn't there any more."
        if (!roomFor(ctx, file.length())) return "Not enough free space: sealing needs room for a second copy (${humanSize(file.length())}) while it works."
        return try {
            val item = Vault.add(ctx, file, source)
            DownloadStore.relocate(Uri.fromFile(file).toString(), "vault:${item.id}", item.name, "Vault")
            if (!file.delete() && file.exists()) "Sealed into the vault, but the plain copy couldn't be deleted." else null
        } catch (e: Exception) { "Couldn't seal it: ${e.message ?: "please try again"}. The original is untouched." }
    }

    /**
     * Seals a file in the phone's shared folders (one Grab Pro saved there). It is copied into Grab Pro's private
     * storage under its own name, sealed, and only then is the shared copy deleted.
     */
    fun sealShared(ctx: Context, uri: Uri, name: String, source: String = ""): String? {
        if (!canSeal()) return "Turn on the app lock in Settings first. The vault uses its PIN or password as the key."
        val dir = File(ctx.filesDir, "sealing").apply { mkdirs() }
        val tmp = File(dir, safeFileName(name))
        val item = try {
            ctx.contentResolver.openInputStream(uri)?.use { i -> tmp.outputStream().use { o -> i.copyTo(o, 1 shl 20) } } ?: return "That file couldn't be read."
            if (!roomFor(ctx, tmp.length())) return "Not enough free space: sealing needs room for a second copy (${humanSize(tmp.length())}) while it works."
            Vault.add(ctx, tmp, source)
        } catch (e: Exception) {
            return "Couldn't seal it: ${e.message ?: "please try again"}. The original is untouched."
        } finally { tmp.delete() }
        DownloadStore.relocate(uri.toString(), "vault:${item.id}", item.name, "Vault")
        return try {
            if (ctx.contentResolver.delete(uri, null, null) > 0) null else "Sealed into the vault, but the copy in your folders couldn't be deleted. Delete it in your Files app."
        } catch (_: Exception) { "Sealed into the vault, but the copy in your folders couldn't be deleted. Delete it in your Files app." }
    }

    /**
     * Auto-seal (Settings, optional): a finished download goes straight into the vault instead of a folder.
     * Works while Grab Pro is locked too: the file is then sealed to the vault's public key and appears in the
     * vault at the next unlock. Returns the vault id, or null if it couldn't be sealed (the caller saves normally).
     */
    fun autoSeal(ctx: Context, file: File, name: String, source: String): String? {
        if (!Prefs.lockOn.value || !Prefs.autoSeal.value || !Keyring.configured) return null
        if (!roomFor(ctx, file.length())) return null
        val named = File(file.parentFile, safeFileName(name)).let { if (it == file || file.renameTo(it)) it else file }
        val id = try {
            if (Keyring.unlocked) Vault.add(ctx, named, source).id
            else if (SealBox.ready(ctx)) Vault.addBoxed(ctx, named, source)
            else null
        } catch (e: Exception) {
            android.util.Log.w(App.TAG, "auto-seal: ${e.message}")
            null
        }
        // Not sealed: put the file back under the name the caller knows it by, so it can be saved the ordinary way.
        if (id != null) named.delete() else if (named != file) named.renameTo(file)
        return id
    }

    /**
     * Clears plain copies left behind when a seal or a copy was cut short (Grab Pro was closed half way). [before] is
     * when Grab Pro started, so work under way is never touched.
     */
    fun cleanUp(ctx: Context, before: Long) {
        try {
            File(ctx.filesDir, "sealing").listFiles()?.filter { it.lastModified() < before }?.forEach { it.delete() }
            Vault.cleanUp(ctx, before)
        } catch (e: Exception) { android.util.Log.w(App.TAG, "clean up: ${e.message}") }
    }

    /** A normal copy in Grab Pro's folders; the vault keeps its own. Returns where it went, or null. */
    fun copyOut(ctx: Context, item: Vault.Item, progress: (Long) -> Unit = {}): Library.Saved? = try {
        val dir = File(tmpRoot(ctx), "unseal").apply { mkdirs() }
        val f = Vault.export(ctx, item, dir, progress)
        // The plain copy never outlives this, whether or not it could be saved.
        try { Library.publish(ctx, f, item.name, Library.shelfFor(item.name, Kind.FILE)) } finally { f.delete() }
    } catch (e: Exception) { android.util.Log.w(App.TAG, "copy out: ${e.message}"); null }

    /** Into Grab Pro's folders and out of the vault. */
    fun moveOut(ctx: Context, item: Vault.Item, progress: (Long) -> Unit = {}): Library.Saved? {
        val s = copyOut(ctx, item, progress) ?: return null
        Vault.remove(ctx, item)
        DownloadStore.relocate("vault:${item.id}", s.uri.toString(), s.name, s.folder)
        return s
    }
}

/**
 * Pictures from the vault, decoded in memory only (never written anywhere) and dropped the moment Grab Pro locks.
 */
object Pictures {
    private val cache = object : LruCache<String, ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    fun cached(key: String): ImageBitmap? = cache.get(key)

    /** Decodes a vault picture. [maxSide] keeps thumbnails small. Call off the main thread. */
    fun load(ctx: Context, item: Vault.Item, maxSide: Int): ImageBitmap? {
        val key = "${item.id}@$maxSide"
        cache.get(key)?.let { return it }
        if (item.size > 80L * 1024 * 1024) return null
        val bytes = try {
            Vault.reader(ctx, item).use { r ->
                val out = ByteArrayOutputStream(item.size.toInt().coerceAtLeast(1))
                val buf = ByteArray(1 shl 16); var pos = 0L
                while (pos < item.size) { val n = r.read(pos, buf, 0, buf.size); if (n <= 0) break; out.write(buf, 0, n); pos += n }
                out.toByteArray()
            }
        } catch (e: Exception) { throw IOException(e.message ?: "couldn't read it") }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxSide && bounds.outHeight / (sample * 2) >= maxSide) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()?.also { cache.put(key, it) }
        } finally { bytes.fill(0) }
    }

    fun wipe() { cache.evictAll() }
}
