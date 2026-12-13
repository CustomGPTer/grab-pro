package uk.jj.grabpro

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File

/**
 * A number that goes up whenever files may have changed outside Grab Pro: when Grab Pro comes back to the front,
 * and whenever Android's media store changes (a video deleted in Gallery, a file removed by a file manager).
 * Screens that list files reload when it changes.
 */
@Composable
fun rememberMediaTick(): Int {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    DisposableEffect(Unit) {
        val handler = Handler(Looper.getMainLooper())
        val bump = Runnable { tick++ }
        val watcher = object : ContentObserver(handler) {
            // Many changes arrive together (a whole folder deleted): wait for them to settle.
            override fun onChange(selfChange: Boolean) { handler.removeCallbacks(bump); handler.postDelayed(bump, 400) }
        }
        val r = ctx.contentResolver
        try { r.registerContentObserver(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), true, watcher) } catch (_: Exception) { }
        onDispose { handler.removeCallbacks(bump); try { r.unregisterContentObserver(watcher) } catch (_: Exception) { } }
    }
    return tick
}

/** Is a saved file still on the phone? Content addresses, file addresses and "vault:<id>" are all understood. */
fun stillThere(ctx: Context, ref: String): Boolean = try {
    when {
        ref.startsWith("vault:") -> uk.jj.grabpro.secure.Vault.exists(ctx, ref.removePrefix("vault:"))
        ref.startsWith("file:") -> Uri.parse(ref).path?.let { File(it).exists() } ?: false
        ref.startsWith("/") -> File(ref).exists()
        ref.startsWith("content:") -> {
            val proj = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA)
            ctx.contentResolver.query(Uri.parse(ref), proj, null, null, null)?.use { c ->
                c.moveToFirst() && pathStillThere(c.getString(1))
            } ?: false
        }
        else -> true
    }
} catch (_: SecurityException) {
    false
} catch (_: Exception) {
    true        // can't tell: assume it's there rather than hide someone's file
}

/**
 * Android 11 and later let Grab Pro check its own saved files directly; a file deleted behind the media store's back
 * can leave an entry for a moment. On Android 10 the direct check isn't allowed, so the media store is trusted.
 */
internal fun pathStillThere(path: String?): Boolean {
    if (path.isNullOrBlank() || Build.VERSION.SDK_INT < 30) return true
    val f = File(path)
    if (f.exists()) return true
    // Only say "gone" when the folder it was in can be seen, so an unreadable folder never hides files.
    return f.parentFile?.exists() != true
}
