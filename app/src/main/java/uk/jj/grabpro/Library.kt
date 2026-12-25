package uk.jj.grabpro

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Where finished downloads live.
 *  - Standard folders, through MediaStore, visible to Gallery, music players and file managers:
 *    Movies/Grab Pro (video), Music/Grab Pro (sound), Pictures/Grab Pro (pictures), Download/Grab Pro (other files).
 *    With "Sort into folders by site" each gets a sub-folder per site.
 *  - A folder the user picked in Settings (any folder the phone's file picker offers), if set.
 *  - Private: a folder inside Grab Pro's own storage that no other app (and so not Gallery) can see.
 */
object Library {
    const val FOLDER = "Grab Pro"
    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav")
    private val VIDEO_EXT = setOf("mp4", "m4v", "mkv", "webm", "mov", "avi", "3gp", "ts", "flv")
    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "avif", "svg")

    fun privateDir(ctx: Context): File = File(ctx.filesDir, "private").apply { mkdirs() }

    fun isAudio(name: String): Boolean = ext(name) in AUDIO_EXT
    fun isVideo(name: String): Boolean = ext(name) in VIDEO_EXT
    fun isImage(name: String): Boolean = ext(name) in IMAGE_EXT
    private fun ext(name: String) = name.substringAfterLast('.', "").lowercase()

    /** What sort of thing a finished file is, which decides its folder. */
    enum class Shelf(val dir: String) { VIDEO("Movies"), AUDIO("Music"), IMAGE("Pictures"), FILE("Download") }

    fun shelfFor(name: String, kind: Kind): Shelf = when {
        isAudio(name) -> Shelf.AUDIO
        isVideo(name) -> Shelf.VIDEO
        isImage(name) -> Shelf.IMAGE
        kind == Kind.MEDIA -> Shelf.VIDEO
        else -> Shelf.FILE
    }

    /**
     * The file name (without extension) from the chosen pattern. [site] is the base domain ("bbc.co.uk").
     * Only used for videos and sound; files and pictures keep the name the site gave them.
     */
    fun templateName(title: String, site: String?, template: Int, now: Date = Date()): String {
        val t = safeName(title) ?: "Download"
        val s = site?.takeIf { it.isNotBlank() }
        val name = when (template) {
            Prefs.NAME_TITLE_SITE -> if (s != null) "$t - $s" else t
            Prefs.NAME_DATE_TITLE -> SimpleDateFormat("yyyy-MM-dd", Locale.UK).format(now) + " " + t
            Prefs.NAME_SITE_TITLE -> if (s != null) "$s - $t" else t
            else -> t
        }
        return safeName(name) ?: t
    }

    /**
     * The type a file is saved as. Android files things by type and refuses one that doesn't suit the folder
     * ("binary/octet-stream" in Pictures), or adds an ending of its own when type and name disagree. So the name's own
     * type comes first; what the server said is only used for a name with no ending, and only where it fits.
     */
    internal fun mimeFor(name: String, shelf: Shelf, stated: String?, byExt: (String) -> String? = { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }): String {
        val major = when (shelf) { Shelf.AUDIO -> "audio"; Shelf.VIDEO -> "video"; Shelf.IMAGE -> "image"; Shelf.FILE -> null }
        fun fits(m: String?) = m != null && (major == null || m.startsWith("$major/"))
        val e = ext(name)
        val own = if (e.isEmpty()) null else byExt(e)
        if (fits(own)) return own!!
        val said = stated?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.contains('/') && !it.endsWith("/octet-stream") }
        if (e.isEmpty() && fits(said)) return said!!
        // A type Android doesn't know leaves the name alone, and still suits the folder.
        if (major != null && e.isNotEmpty()) return "$major/$e"
        return when (shelf) { Shelf.AUDIO -> "audio/mpeg"; Shelf.VIDEO -> "video/mp4"; Shelf.IMAGE -> "image/jpeg"; Shelf.FILE -> "application/octet-stream" }
    }

    /** Moves a finished file into the private folder, never overwriting an existing one. */
    fun keepPrivate(ctx: Context, file: File, name: String = file.name): Pair<Uri, String> {
        val dir = privateDir(ctx)
        var dest = File(dir, name)
        var n = 1
        while (dest.exists()) dest = File(dir, "${name.substringBeforeLast('.')} ($n).${name.substringAfterLast('.', "bin")}").also { n++ }
        if (!file.renameTo(dest)) {             // different storage volume: copy, then remove the original
            try {
                file.inputStream().use { input -> dest.outputStream().use { input.copyTo(it, 1 shl 16) } }
            } catch (e: Exception) { dest.delete(); throw e }       // never leave half a file in the folder
            file.delete()
        }
        return Uri.fromFile(dest) to dest.name
    }

    /** Where a file was put: its address, its final name and the folder in words. */
    data class Saved(val uri: Uri, val name: String, val folder: String)

    /**
     * Puts a finished file where the settings say. Tries the user's own folder first if one is set; if
     * Android has taken that permission back, falls back to the standard folders rather than failing.
     */
    fun save(ctx: Context, file: File, name: String, kind: Kind, site: String?, mime: String? = null): Saved {
        val shelf = shelfFor(name, kind)
        val sub = if (Prefs.sortBySite.value) site?.let { safeName(it) } else null
        val custom = Prefs.customFolder.value
        if (custom.isNotBlank()) {
            try {
                return saveToTree(ctx, Uri.parse(custom), file, name, sub, mime)
            } catch (e: Exception) {
                android.util.Log.w(App.TAG, "own folder not writable, using the standard one: ${e.message}")
            }
        }
        return publish(ctx, file, name, shelf, sub, mime)
    }

    /** Copies a finished file into shared storage and returns its content address and name. */
    fun publish(ctx: Context, file: File, name: String, shelf: Shelf, sub: String? = null, mimeIn: String? = null): Saved {
        val resolver = ctx.contentResolver
        val collection = when (shelf) {
            Shelf.AUDIO -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            Shelf.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            Shelf.IMAGE -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            Shelf.FILE -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val mime = mimeFor(name, shelf, mimeIn)
        val path = "${shelf.dir}/$FOLDER" + (sub?.let { "/$it" } ?: "")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("Could not create the file in $path.")
        try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 16) } }
                ?: throw IOException("Could not write to shared storage.")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) { }
            throw e
        }
        file.delete()
        val finalName = try {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: Exception) { null } ?: name
        return Saved(uri, finalName, path)
    }

    /** Writes into a folder the user picked with the file picker (a "document tree"). */
    private fun saveToTree(ctx: Context, tree: Uri, file: File, name: String, sub: String?, mimeIn: String?): Saved {
        var dir = DocumentFile.fromTreeUri(ctx, tree) ?: throw IOException("folder gone")
        if (!dir.canWrite()) throw IOException("no permission")
        if (sub != null) dir = dir.findFile(sub)?.takeIf { it.isDirectory } ?: dir.createDirectory(sub) ?: throw IOException("could not make $sub")
        val mime = mimeFor(name, Shelf.FILE, mimeIn)
        // The file picker adds its own " (1)" when a name is taken.
        val doc = dir.createFile(mime, name) ?: throw IOException("could not create $name")
        try {
            ctx.contentResolver.openOutputStream(doc.uri)?.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 16) } }
                ?: throw IOException("could not write $name")
        } catch (e: Exception) {
            doc.delete()
            throw e
        }
        file.delete()
        val label = (dir.name ?: "your folder")
        return Saved(doc.uri, doc.name ?: name, label)
    }

    /** Takes a file out of the private folder and puts it in the standard folders. */
    fun moveToGallery(ctx: Context, file: File) {
        val from = Uri.fromFile(file).toString()
        val s = publish(ctx, file, file.name, shelfFor(file.name, Kind.FILE))
        moved(from, s.uri.toString(), s.name, s.folder)
    }

    /**
     * Deletes saved files, given by address, and forgets where the player was in them and the collections they were in.
     * Returns the ones that couldn't be deleted. The vault's files aren't touched here. Call off the main thread.
     */
    fun delete(ctx: Context, refs: Collection<String>): Set<String> {
        val left = refs.filterNot { ref ->
            val uri = Uri.parse(ref)
            try {
                when {
                    uri.scheme == "file" -> File(uri.path ?: "").let { it.delete() || !it.exists() }
                    uri.scheme != "content" -> false
                    // In a folder of the user's own choosing, which has its own way of deleting.
                    DocumentsContract.isDocumentUri(ctx, uri) -> DocumentsContract.deleteDocument(ctx.contentResolver, uri)
                    else -> ctx.contentResolver.delete(uri, null, null) > 0 || !stillThere(ctx, ref)
                }
            } catch (_: Exception) { false }
        }.toSet()
        val gone = refs.toSet() - left
        gone.forEach { Prefs.setPlayPosition(it, 0) }
        Shelves.forget(gone)
        return left
    }

    /** A file's address or name changed: its download, its collections and where the player left off all follow it. */
    fun moved(from: String, to: String, name: String, folder: String? = null) {
        DownloadStore.relocate(from, to, name, folder)
        if (from == to) return
        Shelves.moved(from, to)
        val at = Prefs.playPosition(from)
        if (at > 0) { Prefs.setPlayPosition(to, at, Prefs.playDuration(from)); Prefs.setPlayPosition(from, 0) }
    }

    /** Copies a file shared into Grab Pro from another app into Grab Pro's folders. */
    fun importShared(ctx: Context, uri: Uri): Saved {
        val resolver = ctx.contentResolver
        val name = try {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: Exception) { null } ?: "Shared ${System.currentTimeMillis()}"
        val mime = resolver.getType(uri)
        val tmp = File(tmpRoot(ctx), "import-${System.nanoTime()}").apply { parentFile?.mkdirs() }
        resolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
            ?: throw IOException("Couldn't read the shared file.")
        val safe = safeFileName(name)
        return publish(ctx, tmp, safe, shelfFor(safe, Kind.FILE), null, mime)
    }
}

/** A file name made safe for every file system, keeping its extension. */
fun safeFileName(raw: String): String {
    val ext = raw.substringAfterLast('.', "").takeIf { it.length in 1..8 && it.all(Char::isLetterOrDigit) }
    val base = safeName(if (ext != null) raw.substringBeforeLast('.') else raw) ?: "Download"
    return if (ext != null) "$base.${ext.lowercase()}" else base
}
