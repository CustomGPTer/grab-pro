package uk.jj.grabpro

import android.content.Context
import android.net.Uri
import java.io.File

private val TWO_PART_SUFFIX = setOf("co", "com", "org", "net", "gov", "ac", "edu")

/** "www.bbc.co.uk" -> "bbc.co.uk". A rough registrable-domain guess, good enough for grouping one site's hosts. */
fun baseDomain(host: String?): String {
    val h = host?.lowercase()?.trim('.') ?: return ""
    // A number address (a router, a home server) has no parent domain: it is the whole site.
    if (':' in h || h.all { it.isDigit() || it == '.' }) return h
    val parts = h.split('.')
    if (parts.size <= 2) return h
    val twoPart = parts.last().length == 2 && parts[parts.size - 2] in TWO_PART_SUFFIX
    return parts.takeLast(if (twoPart) 3 else 2).joinToString(".")
}

fun hostOf(url: String?): String? =
    if (url.isNullOrBlank()) null else try { Uri.parse(url).host?.lowercase() } catch (_: Exception) { null }

fun sameSite(a: String?, b: String?): Boolean {
    val x = baseDomain(a)
    return x.isNotEmpty() && x == baseDomain(b)
}

/** "https://example.com/a/b" -> "https://example.com" */
fun originOf(url: String?): String? {
    if (url.isNullOrBlank()) return null
    return try {
        val u = Uri.parse(url)
        val scheme = u.scheme ?: return null
        val host = u.host ?: return null
        if (u.port > 0) "$scheme://$host:${u.port}" else "$scheme://$host"
    } catch (_: Exception) { null }
}

fun fmtEta(s: Long): String = when {
    s <= 0 -> ""
    s < 60 -> "${s}s left"
    s < 3600 -> "${s / 60}m ${s % 60}s left"
    else -> "${s / 3600}h ${(s % 3600) / 60}m left"
}

fun humanSize(b: Long): String {
    val mb = b / 1_048_576.0
    return when {
        mb >= 1024 -> "%.2f GB".format(mb / 1024)
        mb >= 1 -> "%.0f MB".format(mb)
        else -> "%.0f KB".format(b / 1024.0)
    }
}

/** A page title made safe to use as a file name, or null if nothing usable is left. */
fun safeName(raw: String?): String? {
    val s = raw
        ?.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ")
        ?.replace(Regex("""\s+"""), " ")
        ?.trim()
        ?.let { clipName(it) }
    return if (s.isNullOrBlank()) null else s
}

/**
 * Cuts [s] to at most [chars] characters and [bytes] bytes, never through the middle of a character. A file name may be
 * 255 bytes on the phone, and letters outside English take 2 to 4 bytes each; what's left is room for the extension
 * and the endings the engines add while they work.
 */
fun clipName(s: String, chars: Int = 120, bytes: Int = 180): String {
    var i = 0
    var used = 0
    while (i < s.length) {
        val c = s.codePointAt(i)
        val step = Character.charCount(c)
        val size = when { c < 0x80 -> 1; c < 0x800 -> 2; c < 0x10000 -> 3; else -> 4 }
        if (i + step > chars || used + size > bytes) break
        i += step; used += size
    }
    return s.substring(0, i)
}

private val LINK = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)

/** The first web address in [text], without the full stop, quote or bracket that followed it in the sentence. */
fun linkIn(text: String?): String? {
    var u = LINK.find(text ?: return null)?.value ?: return null
    while (true) {
        val last = u.last()
        val closes = when (last) { ')' -> '('; ']' -> '['; '}' -> '{'; else -> null }
        val loose = if (closes != null) u.count { it == last } > u.count { it == closes } else last in ".,;:!?'\u2019\u201D\u2026*"
        if (!loose) break
        u = u.dropLast(1)
    }
    val scheme = u.substringBefore("://").lowercase()
    val rest = u.substringAfter("://")
    return if (rest.isEmpty()) null else "$scheme://$rest"
}

/** Where in-progress downloads live. One sub-folder per task so partial files can be resumed. */
fun tmpRoot(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "tmp")

/** Label put on anything Grab itself copies, so its own text is never offered back as "a link you copied". */
const val OWN_CLIP = "grab"

fun copyText(ctx: Context, text: String) {
    try {
        ctx.getSystemService(android.content.ClipboardManager::class.java)
            ?.setPrimaryClip(android.content.ClipData.newPlainText(OWN_CLIP, text))
    } catch (_: Exception) { /* clipboard refused; nothing useful to do */ }
}
