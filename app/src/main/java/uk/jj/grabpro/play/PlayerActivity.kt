package uk.jj.grabpro.play

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.launch
import uk.jj.grabpro.AppLock
import uk.jj.grabpro.Brand
import uk.jj.grabpro.MainActivity
import uk.jj.grabpro.Manrope
import uk.jj.grabpro.Prefs
import uk.jj.grabpro.R
import uk.jj.grabpro.secure.Vault
import java.io.File
import kotlin.math.abs

/**
 * Grab Pro's player, for downloads (including private ones no other app can open) and for files sealed in the vault.
 *
 *  - Media3 plays the common types, with FFmpeg's decoders for sound formats phones lack. Anything it can't open or
 *    decode goes to the built-in all-formats engine (libVLC). No other app is ever used for private or vault files.
 *  - Vault files are decrypted a block at a time as they play; nothing plain is written anywhere.
 *  - Gestures: double-tap left/right to jump 10 seconds, swipe sideways to seek, swipe up/down on the left for
 *    brightness and on the right for volume.
 *  - A-B repeat, picture-in-picture, speed, subtitles (with size and background from Settings), carries on where it stopped.
 *  - With the app lock on, it's kept out of screenshots and the recent-apps preview, and closes as soon as Grab Pro locks.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    private val ui = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var vlc: AllFormatsPlayer? = null
    private var switched = false
    private var opened = false
    private var path = ""
    private var title = ""
    private var vaultItem: Vault.Item? = null
    private var private = false
    private lateinit var view: PlayerView
    private lateinit var label: TextView
    private var topBar: ComposeView? = null
    @Volatile private var sniff: Thread? = null

    // A-B repeat
    private var pointA = -1L
    private var pointB = -1L
    private var abState by mutableStateOf(0)        // 0 off, 1 A set, 2 looping
    private val abWatch = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && abState == 2 && pointB > pointA && p.currentPosition >= pointB) p.seekTo(pointA)
            ui.postDelayed(this, 200)
        }
    }

    companion object {
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_VAULT = "vault"

        fun intent(ctx: Context, uri: Uri, title: String): Intent =
            Intent(ctx, PlayerActivity::class.java).setData(uri).putExtra(EXTRA_TITLE, title)

        fun open(ctx: Context, uri: Uri, title: String) {
            try { ctx.startActivity(intent(ctx, uri, title).apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }) } catch (_: Exception) { }
        }

        /** Plays a file sealed in the vault. */
        fun startVault(ctx: Context, id: String, name: String) {
            try {
                ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(EXTRA_VAULT, id).putExtra(EXTRA_TITLE, name)
                    .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            } catch (_: Exception) { }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Opened from a "Downloaded" notice while Grab Pro is locked: go by way of the lock screen.
        if (AppLock.locked.value) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_TAB, "downloads"))
            finish(); return
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars()); systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        if (Prefs.lockOn.value && Prefs.hideRecents.value) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        val vaultId = intent.getStringExtra(EXTRA_VAULT)
        title = intent.getStringExtra(EXTRA_TITLE) ?: ""
        if (vaultId != null) {
            vaultItem = try { Vault.list(this).firstOrNull { it.id == vaultId } } catch (_: Exception) { null }
            if (vaultItem == null) { finish(); return }
            path = "vault:$vaultId"
            private = true
        } else {
            val uri = intent?.data ?: run { finish(); return }
            path = uri.toString()
            private = uri.scheme == "file"
            if (title.isBlank()) title = uri.lastPathSegment ?: ""
        }

        // Close at once if Grab Pro locks while a private or vault file is showing.
        lifecycleScope.launch { AppLock.locked.collect { if (it && (private || Prefs.lockOn.value)) finish() } }

        val p = ExoPlayer.Builder(this, DefaultRenderersFactory(this).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
            .build()
        player = p
        view = PlayerView(this).apply {
            player = p
            setShowSubtitleButton(true)
            setShowNextButton(false); setShowPreviousButton(false)
            setShowFastForwardButton(true); setShowRewindButton(true)
            setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
            controllerShowTimeoutMs = 3500
            setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v -> topBar?.visibility = v })
        }
        styleSubtitles()

        val root = GestureFrame(this)
        root.setBackgroundColor(Color.BLACK)
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        label = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); gravity = Gravity.CENTER
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0xAA000000.toInt()) }
            visibility = View.GONE
        }
        root.addView(label, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        topBar = ComposeView(this).apply { setContent { TopBar() } }
        root.addView(topBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        setContentView(root)

        p.addListener(object : Player.Listener {
            // The screen is kept on while something plays, and may go off as usual once it is paused.
            override fun onIsPlayingChanged(isPlaying: Boolean) { view.keepScreenOn = isPlaying }
            override fun onPlayerError(error: PlaybackException) {
                if (isFinishing || player !== p) return
                // A type or codec the main player can't handle goes to the built-in all-formats engine.
                if (!switched && Formats.isFormatError(error.errorCode)) { switchToAllFormats(p.currentPosition.coerceAtLeast(0)); return }
                cantPlay(error.cause?.message ?: error.message ?: "Unknown error")
            }
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                // The picture or the sound is in a format the main player can't decode: hand it to the all-formats engine.
                if (switched || player !== p) return
                val bad = listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO).any { tracks.containsType(it) && !tracks.isTypeSupported(it, true) }
                if (bad) ui.post { if (!switched && player === p) switchToAllFormats(p.currentPosition.coerceAtLeast(0)) }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) { Prefs.setPlayPosition(path, 0); finish() }
            }
        })

        val saved = Prefs.playPosition(path)
        val name = vaultItem?.name ?: title
        if (Formats.allFormatsFirst(name)) { opened = true; ui.post { switchToAllFormats(saved) } }
        else {
            val v = vaultItem
            if (v != null) {
                p.setMediaSource(ProgressiveMediaSource.Factory(DataSource.Factory { VaultDataSource(applicationContext, v) })
                    .createMediaSource(MediaItem.Builder().setUri(Uri.parse("vault://" + v.id + "/" + Uri.encode(v.name))).build()))
            } else p.setMediaItem(MediaItem.fromUri(Uri.parse(path)))
            if (saved > 5000) p.seekTo(saved)
            p.prepare(); p.playWhenReady = true; opened = true
        }
        ui.post(abWatch)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Subtitle size and background from Settings. */
    private fun styleSubtitles() {
        val sizes = floatArrayOf(0.042f, 0.053f, 0.066f, 0.082f)
        view.subtitleView?.apply {
            setFractionalTextSize(sizes[Prefs.subtitleSize.value.coerceIn(0, 3)])
            setStyle(CaptionStyleCompat(Color.WHITE, if (Prefs.subtitleBox.value) 0x99000000.toInt() else Color.TRANSPARENT, Color.TRANSPARENT,
                if (Prefs.subtitleBox.value) CaptionStyleCompat.EDGE_TYPE_NONE else CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, Color.BLACK, null))
        }
    }

    @androidx.compose.runtime.Composable
    private fun TopBar() {
        Row(
            Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(androidx.compose.ui.graphics.Color(0xCC000000), androidx.compose.ui.graphics.Color.Transparent)))
                .statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { finish() }) { Icon(painterResource(R.drawable.ic_back), "Close player", tint = androidx.compose.ui.graphics.Color.White) }
            Text(title, color = androidx.compose.ui.graphics.Color.White, fontFamily = Manrope, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (private) Box(Modifier.clip(RoundedCornerShape(50)).background(Brand.goldGradient).padding(horizontal = 8.dp, vertical = 2.dp)) {
                Text(if (vaultItem != null) "VAULT" else "PRIVATE", color = androidx.compose.ui.graphics.Color(0xFF2A1600), fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, fontFamily = Manrope)
            }
            Spacer(Modifier.width(4.dp))
            // A-B repeat: first tap marks A, second marks B and loops, third clears.
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(50)).background(if (abState > 0) Brand.Red else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable { abTap() },
                contentAlignment = Alignment.Center,
            ) { Text(when (abState) { 0 -> "A-B"; 1 -> "A…"; else -> "A↻B" }, color = androidx.compose.ui.graphics.Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = Manrope) }
            IconButton(onClick = { enterPip() }) { Icon(painterResource(R.drawable.ic_layers), "Picture in picture", tint = androidx.compose.ui.graphics.Color.White) }
            IconButton(onClick = { rotate() }) { Icon(painterResource(R.drawable.ic_rotate), "Turn the picture", tint = androidx.compose.ui.graphics.Color.White) }
        }
    }

    private fun abTap() {
        val p = player ?: run { flash("A-B repeat works in the main player"); return }
        when (abState) {
            0 -> { pointA = p.currentPosition; abState = 1; flash("A set at ${clock(pointA)}. Tap again at the end of the part to repeat.") }
            1 -> {
                pointB = p.currentPosition
                if (pointB <= pointA + 500) { flash("B must be after A"); return }
                abState = 2; p.seekTo(pointA); flash("Repeating ${clock(pointA)} to ${clock(pointB)}")
            }
            else -> { abState = 0; pointA = -1; pointB = -1; flash("Repeat off") }
        }
    }

    private fun rotate() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    private fun enterPip() {
        try {
            val size = player?.videoSize
            val ratio = if (size != null && size.width > 0 && size.height > 0) Rational(size.width, size.height) else Rational(16, 9)
            val clamped = when {
                ratio.toFloat() > 2.39f -> Rational(239, 100)
                ratio.toFloat() < 0.42f -> Rational(42, 100)
                else -> ratio
            }
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(clamped).build())
        } catch (_: Exception) { }
    }

    private val hideLabel = Runnable { label.visibility = View.GONE }
    private fun flash(text: String) {
        label.text = text; label.visibility = View.VISIBLE
        ui.removeCallbacks(hideLabel); ui.postDelayed(hideLabel, 1400)
    }

    /** Touches on the picture: double-tap to skip, swipe sideways to seek, swipe up/down for brightness or volume. */
    private inner class GestureFrame(ctx: Context) : FrameLayout(ctx) {
        private var mode = 0                // 0 none, 1 seek, 2 brightness, 3 volume
        private var seekFrom = 0L
        private var seekTo = 0L
        private var startBright = 0.5f
        private var startVol = 0
        private val audio = getSystemService(AudioManager::class.java)
        private val detector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val p = player ?: return false
                val step = if (e.x < width / 2f) -10_000L else 10_000L
                p.seekTo((p.currentPosition + step).coerceAtLeast(0))
                flash(if (step < 0) "−10 s" else "+10 s")
                return true
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                val start = e1 ?: return false
                val p = player
                val mx = e2.x - start.x; val my = e2.y - start.y
                if (mode == 0) {
                    if (start.y < height * 0.12f || start.y > height * 0.82f) return false   // leave the edges to the controls
                    mode = when {
                        abs(mx) > abs(my) && abs(mx) > 24 && p != null -> { seekFrom = p.currentPosition; seekTo = seekFrom; 1 }
                        abs(my) > 24 && start.x < width / 2f -> { startBright = window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f; 2 }
                        abs(my) > 24 -> { startVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC); 3 }
                        else -> 0
                    }
                }
                when (mode) {
                    1 -> {
                        val len = p?.duration?.takeIf { it > 0 } ?: Long.MAX_VALUE
                        seekTo = (seekFrom + (mx / width * 120_000f).toLong()).coerceIn(0, len)
                        val d = seekTo - seekFrom
                        label.text = "${clock(seekTo)}  (${if (d >= 0) "+" else "−"}${clock(abs(d))})"; label.visibility = View.VISIBLE; ui.removeCallbacks(hideLabel)
                    }
                    2 -> {
                        val b = (startBright - my / height).coerceIn(0.02f, 1f)
                        window.attributes = window.attributes.apply { screenBrightness = b }
                        label.text = "Brightness ${(b * 100).toInt()}%"; label.visibility = View.VISIBLE; ui.removeCallbacks(hideLabel)
                    }
                    3 -> {
                        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        val v = (startVol - (my / height * max * 1.4f).toInt()).coerceIn(0, max)
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                        label.text = "Volume ${v * 100 / max.coerceAtLeast(1)}%"; label.visibility = View.VISIBLE; ui.removeCallbacks(hideLabel)
                    }
                }
                return mode != 0
            }
        })

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (vlc == null) detector.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                if (mode == 1) player?.seekTo(seekTo)
                if (mode != 0) { ui.postDelayed(hideLabel, 500); mode = 0; return true }
            }
            if (mode != 0) return true
            return super.dispatchTouchEvent(ev)
        }
    }

    /** The "Can't play" message. Private and vault files never leave Grab Pro. */
    private fun cantPlay(message: String) {
        if (isFinishing) return
        val b = AlertDialog.Builder(this)
            .setTitle("Can't play this")
            .setMessage(message + if (private) "\n\nPrivate and vault files only open inside Grab Pro. To try another app, copy it out first." else "\n\nYou can try another player app.")
        if (!private) b.setPositiveButton("Open with…") { _, _ ->
            try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(path), contentResolver.getType(Uri.parse(path)) ?: "video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } catch (_: Exception) { }
            finish()
        }
        b.setNegativeButton("Close") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
    }

    /**
     * Hands the file to the built-in all-formats engine, carrying on from [at]. A vault file is read through Grab Pro's
     * own private file handle (no copies, no network socket). A text file of links is refused (see Formats.isLinkList).
     */
    private fun switchToAllFormats(at: Long) {
        if (switched || isFinishing || isDestroyed) return
        switched = true
        player?.release(); player = null
        abState = 0
        val v = AllFormatsPlayer(this, title, private || Prefs.lockOn.value, object : AllFormatsPlayer.Callbacks {
            override fun ended() { Prefs.setPlayPosition(path, 0); finish() }
            override fun failed(message: String) { cantPlay(message) }
        })
        vlc = v
        setContentView(v.root)
        val vault = vaultItem
        val app = applicationContext
        sniff = Thread({
            var reader: SeqReader? = null
            try {
                val head = ByteArray(Formats.HEAD); var n = 0
                when {
                    vault != null -> { reader = SeqReader(vault.size) { VaultDataSource(app, vault) }; n = reader.read(0, head, head.size) }
                    path.startsWith("content://") -> contentResolver.openInputStream(Uri.parse(path))?.use { s -> while (n < head.size) { val r = s.read(head, n, head.size - n); if (r < 0) break; n += r } }
                    else -> java.io.RandomAccessFile(File(Uri.parse(path).path ?: path), "r").use { f -> n = maxOf(0, f.read(head, 0, head.size)) }
                }
                val links = Formats.isLinkList(head, n)
                val r = reader
                ui.post {
                    if (isFinishing || isDestroyed || vlc !== v) { r?.close(); return@post }
                    if (links) { r?.close(); cantPlay("This file isn't a real video: it's a list of web links (a playlist). Grab Pro doesn't open these, because following the links could show your real IP address to whoever made it."); return@post }
                    try {
                        v.start({ l, keep ->
                            when {
                                r != null -> AllFormatsPlayer.secureMedia(app, l, keep, r)
                                path.startsWith("content://") -> AllFormatsPlayer.contentMedia(app, l, keep, Uri.parse(path))
                                else -> AllFormatsPlayer.fileMedia(l, File(Uri.parse(path).path ?: path), emptyList())
                            }
                        }, at)
                        opened = true
                    } catch (_: Throwable) {
                        r?.close()
                        try { v.release() } catch (_: Throwable) { }
                        vlc = null
                        cantPlay("Grab Pro couldn't start its all-formats player on this phone.")
                    }
                }
            } catch (t: Throwable) {
                reader?.close()
                ui.post { if (!isFinishing && !isDestroyed && vlc === v) cantPlay(if (t is java.io.InterruptedIOException) "Stopped." else (t.message ?: "This file couldn't be read.")) }
            }
        }, "grabpro-allformats-open").also { it.start() }
    }

    private fun savePos() {
        if (!opened) return
        val v = vlc; val p = player
        val pos = v?.position ?: p?.currentPosition ?: return
        val dur = v?.duration ?: p?.duration ?: 0
        Prefs.setPlayPosition(path, if (dur > 0 && (pos < 5_000 || pos > dur - 10_000)) 0 else pos, dur)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Leaving while a video plays shrinks it into a small window, unless the sound is set to carry on by itself.
        if (!Prefs.bgAudio.value && (player?.isPlaying == true || vlc?.isPlaying == true)) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (::view.isInitialized) view.useController = !isInPictureInPictureMode
        topBar?.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
        vlc?.allowControls(!isInPictureInPictureMode)
        // The small window was swiped away rather than opened up. Some phones still call it one while onStop runs, so the sound went on.
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) && !Prefs.bgAudio.value) {
            player?.pause(); vlc?.pause()
        }
    }

    override fun onPause() {
        super.onPause()
        savePos()               // now, so the Files screen underneath shows it as soon as it is back
    }

    override fun onStop() {
        super.onStop()
        savePos()
        if (!Prefs.bgAudio.value && !isInPictureInPictureMode) { player?.pause(); vlc?.pause() }
    }

    override fun onDestroy() {
        savePos()
        ui.removeCallbacksAndMessages(null)
        sniff?.interrupt(); sniff = null
        player?.release(); player = null
        vlc?.release(); vlc = null
        super.onDestroy()
    }
}

private fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
