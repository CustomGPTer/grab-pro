package uk.jj.grabpro.edit

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.jj.grabpro.AppLock
import uk.jj.grabpro.GrabProTheme
import uk.jj.grabpro.LocalPro
import uk.jj.grabpro.MainActivity
import uk.jj.grabpro.Pill
import uk.jj.grabpro.Prefs
import uk.jj.grabpro.PrimaryButton
import uk.jj.grabpro.ProCard
import uk.jj.grabpro.ProgressLine
import uk.jj.grabpro.R
import uk.jj.grabpro.RoundIcon
import uk.jj.grabpro.SoftButton
import uk.jj.grabpro.humanSize
import uk.jj.grabpro.play.PlayerActivity
import uk.jj.grabpro.play.VaultDataSource
import uk.jj.grabpro.queryGallery
import uk.jj.grabpro.queryPrivate
import uk.jj.grabpro.secure.Keyring
import uk.jj.grabpro.secure.Vault
import java.io.File

/** The part to keep once its start is moved to [at] (0 to 1): never past its end, and always inside the video. */
internal fun startAt(range: ClosedFloatingPointRange<Float>, at: Float): ClosedFloatingPointRange<Float> {
    val end = range.endInclusive.coerceAtLeast(0.001f)
    return at.coerceIn(0f, end - 0.001f)..end
}

/** The part to keep once its end is moved to [at]: never before its start, and always inside the video. */
internal fun endAt(range: ClosedFloatingPointRange<Float>, at: Float): ClosedFloatingPointRange<Float> {
    val start = range.start.coerceAtMost(0.999f)
    return start..at.coerceIn(start + 0.001f, 1f)
}

/** "75000" -> "1:15", "3725000" -> "1:02:05". */
fun clockOf(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/**
 * The editor: trim, convert, compress, make a GIF, or join clips. Every edit makes a new file beside the
 * original, which is never changed. Work carries on in the background if you leave.
 */
@OptIn(UnstableApi::class)
class EditorActivity : FragmentActivity() {
    private var player: ExoPlayer? = null

    companion object {
        private const val EXTRA_REF = "ref"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_PLACE = "place"

        fun start(ctx: Context, input: EditInput) {
            try {
                ctx.startActivity(Intent(ctx, EditorActivity::class.java)
                    .putExtra(EXTRA_REF, input.ref).putExtra(EXTRA_NAME, input.name).putExtra(EXTRA_PLACE, input.place.name)
                    .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            } catch (_: Exception) { }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Prefs.lockOn.value && Prefs.hideRecents.value) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val ref = intent.getStringExtra(EXTRA_REF) ?: run { finish(); return }
        val name = intent.getStringExtra(EXTRA_NAME) ?: "File"
        val place = try { Place.valueOf(intent.getStringExtra(EXTRA_PLACE) ?: "") } catch (_: Exception) { finish(); return }
        val input = EditInput(ref, name, place)
        val vaultItem = if (place == Place.VAULT) (try { Vault.list(this).firstOrNull { it.id == ref } } catch (_: Exception) { null } ?: run { finish(); return }) else null

        lifecycleScope.launch { AppLock.locked.collect { if (it && (place != Place.GALLERY || Prefs.lockOn.value)) finish() } }

        val p = ExoPlayer.Builder(this, DefaultRenderersFactory(this).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)).build()
        player = p
        if (vaultItem != null) {
            p.setMediaSource(ProgressiveMediaSource.Factory(DataSource.Factory { VaultDataSource(applicationContext, vaultItem) })
                .createMediaSource(MediaItem.Builder().setUri(Uri.parse("vault://" + vaultItem.id + "/" + Uri.encode(vaultItem.name))).build()))
        } else {
            p.setMediaItem(MediaItem.fromUri(if (place == Place.PRIVATE) Uri.fromFile(File(ref)) else Uri.parse(ref)))
        }
        p.prepare()

        setContent { GrabProTheme { EditorScreen(input, p, vaultItem?.size) { finish() } } }
    }

    override fun onPause() {
        super.onPause()
        player?.pause()
    }

    override fun onDestroy() {
        player?.release(); player = null
        super.onDestroy()
    }
}

private enum class Tool(val label: String, val icon: Int) {
    TRIM("Trim", R.drawable.ic_cut),
    CONVERT("Convert", R.drawable.ic_convert),
    COMPRESS("Compress", R.drawable.ic_compress),
    GIF("GIF", R.drawable.ic_gif),
    JOIN("Join", R.drawable.ic_merge),
}

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorScreen(input: EditInput, player: Player, vaultSize: Long?, close: () -> Unit) {
    val ctx = LocalContext.current
    val pro = LocalPro.current
    var duration by remember { mutableLongStateOf(0L) }
    var position by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var hasVideo by remember { mutableStateOf<Boolean?>(null) }
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    var previewError by remember { mutableStateOf<String?>(null) }
    var tool by remember { mutableStateOf(Tool.TRIM) }
    var range by remember { mutableStateOf(0f..1f) }
    val fast by Prefs.editFast.flow.collectAsStateWithLifecycle()
    val exact = !fast
    var format by remember { mutableStateOf(Format.MP4) }
    var level by remember { mutableIntStateOf(1) }
    var side by remember { mutableIntStateOf(2) }
    var gifWidth by remember { mutableIntStateOf(1) }
    var gifFps by remember { mutableIntStateOf(1) }
    val clips = remember { mutableStateListOf(input) }
    var picking by remember { mutableStateOf(false) }
    var jobId by remember { mutableStateOf<String?>(null) }
    val jobs by EditWork.jobs.collectAsStateWithLifecycle()
    val job = jobs.firstOrNull { it.id == jobId }
    val size = remember(input) { vaultSize ?: fileSize(ctx, input) }

    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && player.duration > 0 && duration == 0L) duration = player.duration
                if (state == Player.STATE_ENDED) { player.pause(); player.seekTo((range.start * duration).toLong()) }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            }
            override fun onTracksChanged(tracks: Tracks) {
                if (!tracks.isEmpty) hasVideo = tracks.containsType(C.TRACK_TYPE_VIDEO)
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                previewError = "No preview for this file, but it can still be edited."
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }
    // When the preview can't play the file, FFprobe still reads its length.
    LaunchedEffect(previewError) {
        if (previewError != null && duration == 0L) withContext(Dispatchers.IO) {
            probeInput(ctx, input)?.let { duration = it.durationMs; hasVideo = it.hasVideo; if (it.width > 0 && it.height > 0) aspect = it.width.toFloat() / it.height }
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            if (duration == 0L && player.duration > 0) duration = player.duration
            position = player.currentPosition
            // Playing "the part" stops at its end.
            if (playing && duration > 0 && tool != Tool.CONVERT && tool != Tool.COMPRESS && tool != Tool.JOIN && position >= (range.endInclusive * duration).toLong()) {
                player.pause()
            }
            delay(100)
        }
    }
    val video = hasVideo ?: true
    val startMs = (range.start * duration).toLong()
    val endMs = (range.endInclusive * duration).toLong()
    val tools = Tool.entries.filter { it != Tool.GIF || video }
    LaunchedEffect(video) { if (!video && !format.sound) format = Format.MP3 }

    BackHandler { close() }

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding()) {
    // On a short screen (sideways, split in two) the preview is smaller and everything scrolls together, so the tools
    // and the Save button are never pushed off the bottom.
    val short = maxHeight < 620.dp
    val room = maxHeight
    Column(if (short) Modifier.fillMaxWidth().verticalScroll(rememberScrollState()) else Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundIcon(R.drawable.ic_back, "Back", onClick = close)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text("Edit", style = MaterialTheme.typography.titleLarge)
                Text(input.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (input.place == Place.VAULT) Surface(shape = RoundedCornerShape(50), color = pro.goldSoft) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_lock), null, tint = pro.gold, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp)); Text("VAULT", style = MaterialTheme.typography.labelSmall, color = pro.gold)
                }
            }
        }

        // Preview
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(max = if (short) (room * 0.45f).coerceIn(120.dp, 300.dp) else 300.dp).aspectRatio(if (video) aspect.coerceIn(0.5f, 2.4f) else 2.2f, matchHeightConstraintsFirst = true)
                .clip(RoundedCornerShape(20.dp)).background(Color.Black).align(Alignment.CenterHorizontally)
                .clickable { if (playing) player.pause() else { if (position >= endMs - 200 && tool == Tool.TRIM) player.seekTo(startMs); player.play() } },
            contentAlignment = Alignment.Center,
        ) {
            if (video) AndroidView(
                factory = { c -> PlayerView(c).apply { useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT; this.player = player } },
                modifier = Modifier.fillMaxSize(),
            ) else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF3A0F18), Color(0xFF0A0A0D)))), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_audio), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp))
            }
            if (!playing) Box(Modifier.size(56.dp).clip(CircleShape).background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_play), "Play", tint = Color.White, modifier = Modifier.size(30.dp))
            }
            previewError?.let {
                Text(it, color = Color.White, style = MaterialTheme.typography.bodySmall, modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp))
            }
        }
        // Scrubber
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(clockOf(position), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(
                value = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                onValueChange = { if (duration > 0) { position = (it * duration).toLong(); player.seekTo(position) } },
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = MaterialTheme.colorScheme.primary, inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest),
            )
            Text(clockOf(duration), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            tools.forEach { t -> Pill(t.label, tool == t, icon = t.icon) { tool = t } }
        }

        Column((if (short) Modifier else Modifier.weight(1f).verticalScroll(rememberScrollState())).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (tool) {
                Tool.TRIM, Tool.GIF -> {
                    ProCard(Modifier.fillMaxWidth()) {
                        Text(if (tool == Tool.GIF) "Part to turn into a GIF" else "Part to keep", style = MaterialTheme.typography.titleSmall)
                        RangeSlider(
                            value = range, onValueChange = { range = it }, enabled = duration > 0,
                            colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary, activeTrackColor = MaterialTheme.colorScheme.primary, inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                            onValueChangeFinished = { player.seekTo((range.start * duration).toLong()) },
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${clockOf(startMs)} to ${clockOf(endMs)}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text("${clockOf(endMs - startMs)} long", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SoftButton("Start here", Modifier.weight(1f), enabled = duration > 0) {
                                range = startAt(range, position.toFloat() / duration)
                            }
                            SoftButton("End here", Modifier.weight(1f), enabled = duration > 0) {
                                range = endAt(range, position.toFloat() / duration)
                            }
                        }
                        SoftButton("Play the part", Modifier.fillMaxWidth().padding(top = 8.dp), icon = R.drawable.ic_play, enabled = duration > 0) {
                            player.seekTo(startMs); player.play()
                        }
                    }
                    if (tool == Tool.TRIM && video) ProCard(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Exact cut", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    if (exact) "Cuts on the exact frame. Slower, because the video is made again."
                                    else "Off: instant, with no loss of quality. The cut lands on the nearest key frame, so it can be a second or two out.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = exact, onCheckedChange = { Prefs.editFast.value = !it }, colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary))
                        }
                    }
                    if (tool == Tool.GIF) ProCard(Modifier.fillMaxWidth()) {
                        Text("Width", style = MaterialTheme.typography.titleSmall)
                        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Recipes.GIF_WIDTHS.forEachIndexed { i, w -> Pill("$w px", gifWidth == i) { gifWidth = i } }
                        }
                        Text("Smoothness", style = MaterialTheme.typography.titleSmall)
                        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Recipes.GIF_FPS.forEachIndexed { i, f -> Pill("$f a second", gifFps == i) { gifFps = i } }
                        }
                        if (endMs - startMs > 20_000) Text(
                            "GIFs get very big. Keep it under 20 seconds for something easy to share.",
                            style = MaterialTheme.typography.bodySmall, color = pro.warning,
                        )
                    }
                }

                Tool.CONVERT -> ProCard(Modifier.fillMaxWidth(), padding = PaddingValues(vertical = 6.dp)) {
                    Format.entries.filter { it.sound || video }.forEach { f ->
                        Row(Modifier.fillMaxWidth().clickable { format = f }.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = format == f, onClick = { format = f })
                            Column(Modifier.padding(start = 6.dp)) {
                                Text(f.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                                Text(f.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }

                Tool.COMPRESS -> ProCard(Modifier.fillMaxWidth()) {
                    if (size > 0) Text("Now ${humanSize(size)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Aim for", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
                    Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Smallest", "Balanced", "Best quality").forEachIndexed { i, l -> Pill(l, level == i) { level = i } }
                    }
                    if (video) {
                        Text("Picture size", style = MaterialTheme.typography.titleSmall)
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Keep", "1080p", "720p", "480p").forEachIndexed { i, l -> Pill(l, side == i) { side = i } }
                        }
                    }
                    Text(
                        if (video) "Videos are made again as H.264, which every phone, computer and TV plays. 720p looks sharp on a phone and is usually well under half the size."
                        else "Sound is saved as M4A at ${Recipes.AUDIO_KBPS[level]} kbps.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Tool.JOIN -> {
                    ProCard(Modifier.fillMaxWidth(), padding = PaddingValues(vertical = 6.dp)) {
                        clips.forEachIndexed { i, c ->
                            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                                    Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                }
                                Text(c.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                                IconButton(onClick = { if (i in 1..clips.lastIndex) clips.add(i - 1, clips.removeAt(i)) }, enabled = i > 0) { Icon(painterResource(R.drawable.ic_up), "Move up") }
                                IconButton(onClick = { if (i in 0 until clips.lastIndex) clips.add(i + 1, clips.removeAt(i)) }, enabled = i < clips.size - 1) { Icon(painterResource(R.drawable.ic_down), "Move down") }
                                IconButton(onClick = { clips.removeAt(i) }, enabled = i > 0) { Icon(painterResource(R.drawable.ic_close), "Remove") }
                            }
                        }
                    }
                    SoftButton("Add a clip", Modifier.fillMaxWidth(), icon = R.drawable.ic_add) { picking = true }
                    Text(
                        "Clips play one after another in this order. Ones of a different shape get black bars so nothing is stretched. The result is saved where the first clip is.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        val label = when (tool) {
            Tool.TRIM -> "Save the trimmed copy"
            Tool.CONVERT -> "Convert to ${format.label}"
            Tool.COMPRESS -> "Compress"
            Tool.GIF -> "Make the GIF"
            Tool.JOIN -> if (clips.size < 2) "Add another clip to join" else "Join ${clips.size} clips"
        }
        val ready = duration > 0 && when (tool) {
            Tool.TRIM, Tool.GIF -> endMs - startMs >= 300 && (range.start > 0f || range.endInclusive < 1f || tool == Tool.GIF)
            Tool.JOIN -> clips.size >= 2
            else -> true
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            PrimaryButton(label, Modifier.fillMaxWidth(), icon = tool.icon, enabled = ready && job?.status != EditStatus.RUNNING && job?.status != EditStatus.WAITING) {
                player.pause()
                val op = when (tool) {
                    Tool.TRIM -> Op.Trim(startMs, endMs, exact && video)
                    Tool.CONVERT -> Op.Convert(format)
                    Tool.COMPRESS -> Op.Compress(level, Recipes.SIDES[side])
                    Tool.GIF -> Op.Gif(startMs, endMs, Recipes.GIF_WIDTHS[gifWidth], Recipes.GIF_FPS[gifFps])
                    Tool.JOIN -> Op.Merge
                }
                jobId = EditWork.submit(ctx, if (tool == Tool.JOIN) clips.toList() else listOf(input), op)
            }
            Text(
                "Your original is kept. The new file is saved beside it.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp),
            )
        }
    }
    }

    if (picking) ClipPicker(vaultAllowed = Keyring.unlocked, onPick = { clips.addAll(it); picking = false }, onClose = { picking = false })
    job?.let { j -> JobPanel(j, onClose = { if (j.status != EditStatus.RUNNING && j.status != EditStatus.WAITING) { EditWork.dismiss(j.id); jobId = null } }, onLeave = close) }
}

private fun fileSize(ctx: Context, input: EditInput): Long = when (input.place) {
    Place.PRIVATE -> File(input.ref).length()
    Place.GALLERY -> try {
        ctx.contentResolver.query(Uri.parse(input.ref), arrayOf(android.provider.MediaStore.MediaColumns.SIZE), null, null, null)
            ?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L
    } catch (_: Exception) { 0L }
    Place.VAULT -> 0L
}

/** FFprobe on a file the preview couldn't play. */
private fun probeInput(ctx: Context, input: EditInput): MediaInfo? = when (input.place) {
    Place.PRIVATE -> Ff.probe(ctx, input.ref)
    Place.GALLERY -> try {
        ctx.contentResolver.query(Uri.parse(input.ref), arrayOf(android.provider.MediaStore.MediaColumns.DATA), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }?.takeIf { File(it).canRead() }?.let { Ff.probe(ctx, it) }
    } catch (_: Exception) { null }
    Place.VAULT -> try {
        Vault.list(ctx).firstOrNull { it.id == input.ref }?.let { item -> VaultFeed(ctx, listOf(item)).use { Ff.probe(ctx, it.url(0)) } }
    } catch (_: Exception) { null }
}

/** Progress of an edit, then the result. */
@Composable
private fun JobPanel(j: EditJob, onClose: () -> Unit, onLeave: () -> Unit) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val running = j.status == EditStatus.RUNNING || j.status == EditStatus.WAITING
    AlertDialog(
        onDismissRequest = { if (!running) onClose() },
        icon = {
            Icon(
                painterResource(when (j.status) { EditStatus.DONE -> R.drawable.ic_check; EditStatus.FAILED -> R.drawable.ic_warning; else -> R.drawable.ic_sparkle }),
                null, tint = when (j.status) { EditStatus.DONE -> LocalPro.current.success; EditStatus.FAILED -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.primary },
            )
        },
        title = {
            Text(when (j.status) {
                EditStatus.DONE -> "Done"
                EditStatus.FAILED -> "That didn't work"
                EditStatus.CANCELLED -> "Cancelled"
                else -> EditWork.verb(j.op)
            })
        },
        text = {
            Column {
                Text(j.message.ifBlank { "Getting ready" }, style = MaterialTheme.typography.bodyMedium)
                if (running) {
                    ProgressLine(if (j.message == "Getting ready" || j.message.startsWith("Reading")) -1f else j.progress * 100f, Modifier.fillMaxWidth().padding(top = 14.dp))
                    Text("${(j.progress * 100).toInt()}%", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                    Text(
                        "You can leave this screen. It carries on and lets you know when it's done.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            when {
                running -> TextButton(onClick = onLeave) { Text("Leave it running") }
                j.status == EditStatus.DONE && j.resultRef != null && !j.outName.endsWith(".gif") -> TextButton(onClick = { openResult(ctx, j) }) { Text("Play it") }
                j.status == EditStatus.DONE -> TextButton(onClick = {
                    ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_TAB, "files"))
                }) { Text("Show in Files") }
                else -> TextButton(onClick = onClose) { Text("OK") }
            }
        },
        dismissButton = {
            when {
                running -> TextButton(onClick = { EditWork.cancel(j.id) }) { Text("Cancel") }
                j.status == EditStatus.FAILED && j.log.isNotBlank() -> TextButton(onClick = { clip.setText(AnnotatedString(j.log)) }) { Text("Copy details") }
                j.status == EditStatus.DONE -> TextButton(onClick = onClose) { Text("Close") }
                else -> {}
            }
        },
    )
}

private fun openResult(ctx: Context, j: EditJob) {
    val ref = j.resultRef ?: return
    when {
        ref.startsWith("vault:") -> PlayerActivity.startVault(ctx, ref.removePrefix("vault:"), j.outName)
        ref.startsWith("/") -> PlayerActivity.open(ctx, Uri.fromFile(File(ref)), j.outName)
        else -> PlayerActivity.open(ctx, Uri.parse(ref), j.outName)
    }
}

/** Picks clips to join, from Grab Pro's folders, private files and (when unlocked) the vault. */
@Composable
private fun ClipPicker(vaultAllowed: Boolean, onPick: (List<EditInput>) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var options by remember { mutableStateOf<List<EditInput>?>(null) }
    val ticked = remember { mutableStateListOf<EditInput>() }
    LaunchedEffect(Unit) {
        options = withContext(Dispatchers.IO) {
            val gallery = (queryGallery(ctx, 1) + queryGallery(ctx, 2)).sortedByDescending { it.added }.map { EditInput(it.uri.toString(), it.name, Place.GALLERY) }
            val private = queryPrivate(ctx).filter { it.playable }.map { EditInput(it.file!!.absolutePath, it.name, Place.PRIVATE) }
            val vault = if (vaultAllowed) try {
                Vault.list(ctx).filter { uk.jj.grabpro.Library.isVideo(it.name) || uk.jj.grabpro.Library.isAudio(it.name) }.map { EditInput(it.id, it.name, Place.VAULT) }
            } catch (_: Exception) { emptyList() } else emptyList()
            gallery + private + vault
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Add clips") },
        text = {
            val o = options
            when {
                o == null -> ProgressLine(-1f, Modifier.fillMaxWidth())
                o.isEmpty() -> Text("No other videos or sound files yet.")
                else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(o, key = { it.key() }) { c ->
                        Row(Modifier.fillMaxWidth().clickable { if (c in ticked) ticked.remove(c) else ticked.add(c) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.Checkbox(checked = c in ticked, onCheckedChange = null)
                            Column(Modifier.padding(start = 10.dp).weight(1f)) {
                                Text(c.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(when (c.place) { Place.GALLERY -> "Grab Pro folders"; Place.PRIVATE -> "Private"; Place.VAULT -> "Vault" },
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(ticked.toList()) }, enabled = ticked.isNotEmpty()) { Text(if (ticked.size > 1) "Add ${ticked.size}" else "Add") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}
