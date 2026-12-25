package uk.jj.grabpro

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date

/** Whether the VPN warning was closed for this visit (it comes back next time Grab Pro opens). */
private var vpnNoticeClosed by mutableStateOf(false)

@Composable
fun DownloadsScreen(padding: PaddingValues, onPaste: (String) -> Unit, onOpenSettings: () -> Unit, message: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    val tasks by DownloadStore.tasks.collectAsStateWithLifecycle()
    // Re-read the rules whenever anything they depend on changes.
    val wifi by Net.wifi.collectAsStateWithLifecycle()
    val charging by Net.charging.collectAsStateWithLifecycle()
    val vpn by Net.vpn.collectAsStateWithLifecycle()
    val wifiOnly by Prefs.wifiOnly.flow.collectAsStateWithLifecycle()
    val chargingOnly by Prefs.chargingOnly.flow.collectAsStateWithLifecycle()
    val vpnWarn by Prefs.vpnWarn.flow.collectAsStateWithLifecycle()
    val vpnPause by Prefs.vpnPause.flow.collectAsStateWithLifecycle()
    val windowOn by Prefs.windowOn.flow.collectAsStateWithLifecycle()
    @Suppress("UNUSED_EXPRESSION") listOf(wifi, charging, wifiOnly, chargingOnly, vpnPause, windowOn)
    val blocked = Net.blockedReason()
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var showPaste by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var showSubs by rememberSaveable { mutableStateOf(false) }
    val subs by Subs.list.collectAsStateWithLifecycle()

    val running = tasks.filter { it.status == Status.RUNNING }
    val speed = running.sumOf { it.speed }
    val shown = tasks.filter {
        when (filter) {
            1 -> it.open
            2 -> it.status == Status.DONE
            3 -> it.status == Status.FAILED || it.status == Status.CANCELLED
            else -> true
        }
    }.sortedWith(compareBy<Task> { !it.open }.thenByDescending { it.created })

    // Finished downloads whose file was since deleted outside Grab Pro (in Gallery, say), rechecked whenever
    // Grab Pro comes back to the front or the phone's files change.
    val changes = rememberMediaTick()
    val finished = tasks.filter { it.status == Status.DONE && it.outputUri != null }.map { it.id to it.outputUri!! }
    var missing by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(finished, changes) {
        missing = withContext(Dispatchers.IO) { finished.filterNot { (_, ref) -> stillThere(ctx, ref) }.map { it.first }.toSet() }
    }

    // Long press a download to choose several.
    val sel = remember { Selection() }
    val ids = shown.map { it.id }
    LaunchedEffect(ids) { sel.show(ids.associateWith { 0L }) }
    BackHandler(enabled = sel.on) { sel.clear() }
    val scope = rememberCoroutineScope()

    Box(Modifier.fillMaxSize().padding(padding)) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "header") {
            // The bar lies over this while choosing. It keeps its space, but can't be seen, read out or tapped.
            Box {
            Row(
                Modifier.fillMaxWidth().then(if (sel.on) Modifier.alpha(0f).clearAndSetSemantics { } else Modifier).padding(start = 6.dp, top = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Downloads", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        when {
                            running.isNotEmpty() -> "${running.size} running" + (if (speed > 0) " · ${humanSize(speed)}/s" else "")
                            tasks.any { it.status == Status.QUEUED } -> blocked ?: "Starting…"
                            tasks.isEmpty() -> "Nothing yet"
                            else -> "${tasks.count { it.status == Status.DONE }} finished"
                        },
                        style = MaterialTheme.typography.bodyMedium, color = if (running.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                RoundIcon(R.drawable.ic_subs, "Subscriptions", tint = if (subs.any { !it.paused }) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) { showSubs = true }
                Spacer(Modifier.width(6.dp))
                PrimaryButton("Link", icon = R.drawable.ic_add) { showPaste = true }
                Spacer(Modifier.width(6.dp))
                Box {
                    RoundIcon(R.drawable.ic_more, "More") { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Pause all") }, enabled = tasks.any { it.active }, onClick = { menu = false; Downloads.pauseAll(ctx) })
                        DropdownMenuItem(text = { Text("Resume all") }, enabled = tasks.any { it.status == Status.PAUSED }, onClick = { menu = false; Downloads.resumeAll(ctx) })
                        DropdownMenuItem(text = { Text("Clear finished") }, enabled = tasks.any { !it.open }, onClick = { menu = false; DownloadStore.clearFinished() })
                        DropdownMenuItem(text = { Text("Subscriptions") }, onClick = { menu = false; showSubs = true })
                        DropdownMenuItem(text = { Text("Download rules") }, onClick = { menu = false; onOpenSettings() })
                    }
                }
            }
            if (sel.on) Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { } })
            }
        }

        if (vpnWarn && !vpn && !vpnNoticeClosed) item(key = "vpn") {
            NoticeBar(
                R.drawable.ic_vpn, "No VPN detected. Sites you download from can see your IP address.",
                tint = LocalPro.current.warning, action = "Settings", onAction = onOpenSettings, onClose = { vpnNoticeClosed = true },
            )
        }
        if (blocked != null && tasks.any { it.status == Status.QUEUED }) item(key = "rule") {
            NoticeBar(
                when {
                    blocked.contains("Wi-Fi") -> R.drawable.ic_wifi
                    blocked.contains("charger") -> R.drawable.ic_battery
                    blocked.contains("VPN") -> R.drawable.ic_vpn
                    else -> R.drawable.ic_schedule
                },
                "$blocked. Your downloads start by themselves.", action = "Change", onAction = onOpenSettings,
            )
        }

        item(key = "tip") {
            TipCard(
                Tips.DOWNLOADS, "Follow channels and playlists",
                "Tap the subscriptions button at the top to follow one. Its new videos then download by themselves, on Wi-Fi while charging.",
                icon = R.drawable.ic_subs,
            )
        }

        if (tasks.isNotEmpty()) item(key = "filters") {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("All ${tasks.size}", filter == 0) { filter = 0 }
                Pill("In progress ${tasks.count { it.open }}", filter == 1) { filter = 1 }
                Pill("Finished ${tasks.count { it.status == Status.DONE }}", filter == 2) { filter = 2 }
                val bad = tasks.count { it.status == Status.FAILED || it.status == Status.CANCELLED }
                if (bad > 0) Pill("Failed $bad", filter == 3) { filter = 3 }
            }
        }

        if (tasks.isEmpty()) item(key = "empty") {
            EmptyState(
                "Nothing downloading yet",
                "Open a page in the Browser and tap the red button, share a link to Grab Pro from any app, or paste a link here.",
                action = "Paste a link", onAction = { showPaste = true },
            )
        } else if (shown.isEmpty()) item(key = "none") {
            Text("Nothing here.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
        }

        items(shown, key = { it.id }) { TaskCard(it, ctx, blocked, sel, missing = it.id in missing, message = message) }
    }
    // Laid over the heading rather than pushed in above it, so the list doesn't move under your finger.
    if (sel.on) Surface(color = MaterialTheme.colorScheme.background) {
        SelectBar(sel, Modifier.padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 8.dp))
    }
    }

    val picked = shown.filter { it.id in sel }
    if (sel.asking && picked.isNotEmpty()) DeleteDownloadsDialog(picked, missing, onDismiss = { sel.asking = false }) { files ->
        val going = picked.map { it.id }.toSet()
        sel.clear()
        scope.launch {
            val left = withContext(Dispatchers.IO) { Downloads.discard(ctx, going, files) }
            message(
                if (left > 0) "Taken off the list, but ${if (left == 1) "a file" else "$left files"} couldn't be deleted. Try in your Files app."
                else if (going.size == 1) "Download deleted" else "${going.size} downloads deleted"
            )
        }
    }

    if (showSubs) SubsScreen(onClose = { showSubs = false }, message = message)
    if (showPaste) PasteDialog(onDismiss = { showPaste = false }) { showPaste = false; onPaste(it) }
}

@Composable
private fun TaskCard(task: Task, ctx: Context, blocked: String?, sel: Selection, missing: Boolean = false, message: (String) -> Unit = {}) {
    val c = MaterialTheme.colorScheme
    val pro = LocalPro.current
    val failed = task.status == Status.FAILED
    val scheduled = task.status == Status.QUEUED && task.startAt > System.currentTimeMillis()
    val name = task.outputName ?: task.title
    val icon = when {
        task.outputUri?.startsWith("vault:") == true -> R.drawable.ic_lock
        task.kind == Kind.IMAGE || Library.isImage(name) -> R.drawable.ic_image
        task.audioFormat != null || Library.isAudio(name) -> R.drawable.ic_audio
        task.kind == Kind.FILE -> R.drawable.ic_file
        else -> R.drawable.ic_movie
    }
    val tint = when (task.status) {
        Status.DONE -> if (missing) c.onSurfaceVariant else pro.success
        Status.FAILED, Status.CANCELLED -> c.error
        Status.PAUSED -> c.onSurfaceVariant
        else -> c.primary
    }
    val picked = task.id in sel
    ProCard(
        Modifier.fillMaxWidth().pickable(sel, task.id, RoundedCornerShape(22.dp)), color = pickedColor(picked), edge = pickedEdge(picked),
        padding = PaddingValues(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (sel.on) Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Tick(picked) } else IconTile(icon, tint, size = 44.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(task.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    if (missing) "Deleted from this phone" else statusLine(task, blocked),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (failed) c.error else c.onSurfaceVariant,
                    maxLines = 4, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            // Out of the way while choosing, so a tap meant to tick a row never cancels or removes it.
            if (!sel.on) Row {
                val small = Modifier.padding(start = 4.dp)
                when {
                    task.active -> {
                        if (scheduled) RoundIcon(R.drawable.ic_play, "Start now", small) { Downloads.resume(ctx, task.id) }
                        else RoundIcon(R.drawable.ic_pause, "Pause", small) { Downloads.pause(ctx, task.id) }
                        RoundIcon(R.drawable.ic_close, "Cancel", small) { Downloads.cancel(ctx, task.id) }
                    }
                    task.status == Status.PAUSED -> {
                        RoundIcon(R.drawable.ic_play, "Resume", small, tint = Color.White, background = c.primary) { Downloads.resume(ctx, task.id) }
                        RoundIcon(R.drawable.ic_close, "Cancel", small) { Downloads.cancel(ctx, task.id) }
                    }
                    task.status == Status.DONE && missing -> {
                        // The file was deleted outside Grab Pro: only tidying the list makes sense now.
                        RoundIcon(R.drawable.ic_close, "Remove from list", small) { DownloadStore.remove(task.id) }
                    }
                    task.status == Status.DONE && task.outputUri?.startsWith("vault:") == true -> {
                        // Sealed into the vault: plays from the vault, decrypted as it goes.
                        if (Library.isVideo(name) || Library.isAudio(name)) RoundIcon(R.drawable.ic_play, "Play from the vault", small, tint = Color.White, background = c.primary) {
                            uk.jj.grabpro.play.PlayerActivity.startVault(ctx, task.outputUri.removePrefix("vault:"), name)
                        }
                        if (Library.isVideo(name) || Library.isAudio(name)) RoundIcon(R.drawable.ic_cut, "Edit", small) {
                            uk.jj.grabpro.edit.EditorActivity.start(ctx, uk.jj.grabpro.edit.EditInput(task.outputUri.removePrefix("vault:"), name, uk.jj.grabpro.edit.Place.VAULT))
                        }
                        RoundIcon(R.drawable.ic_close, "Remove from list", small) { DownloadStore.remove(task.id) }
                    }
                    task.status == Status.DONE -> {
                        if (task.outputUri != null && (task.kind == Kind.MEDIA || Library.isVideo(name) || Library.isAudio(name)))
                            RoundIcon(R.drawable.ic_play, "Play", small, tint = Color.White, background = c.primary) {
                                uk.jj.grabpro.play.PlayerActivity.open(ctx, Uri.parse(task.outputUri), task.outputName ?: task.title)
                            }
                        else if (task.outputUri != null) RoundIcon(R.drawable.ic_open, "Open", small) { openWith(ctx, Uri.parse(task.outputUri), task.mime, message) }
                        if (task.outputUri != null && (Library.isVideo(name) || Library.isAudio(name))) RoundIcon(R.drawable.ic_cut, "Edit", small) {
                            val u = Uri.parse(task.outputUri)
                            uk.jj.grabpro.edit.EditorActivity.start(ctx,
                                if (u.scheme == "file") uk.jj.grabpro.edit.EditInput(u.path ?: "", name, uk.jj.grabpro.edit.Place.PRIVATE)
                                else uk.jj.grabpro.edit.EditInput(task.outputUri, name, uk.jj.grabpro.edit.Place.GALLERY))
                        }
                        RoundIcon(R.drawable.ic_close, "Remove from list", small) { DownloadStore.remove(task.id) }
                    }
                    else -> {
                        RoundIcon(R.drawable.ic_refresh, "Try again", small) { Downloads.resume(ctx, task.id) }
                        if (failed && task.log != null) RoundIcon(R.drawable.ic_copy, "Copy error details", small) { copyText(ctx, "${task.pageUrl ?: task.url}\n\n${task.log}") }
                        RoundIcon(R.drawable.ic_close, "Remove from list", small) { DownloadStore.remove(task.id) }
                    }
                }
            }
        }
        if (task.status == Status.RUNNING) {
            Spacer(Modifier.height(10.dp))
            ProgressLine(if (task.progress in 0f..99.9f) task.progress else if (task.phase == "Finishing" || task.phase == "Saving") 100f else -1f, Modifier.padding(end = 8.dp))
        } else if (task.status == Status.PAUSED && task.progress in 0f..99.9f) {
            Spacer(Modifier.height(10.dp))
            ProgressLine(task.progress, Modifier.padding(end = 8.dp), muted = true)
        }
    }
}

private fun quality(t: Task): String = buildString {
    append(
        when {
            t.kind == Kind.FILE -> if (t.totalBytes > 0) humanSize(t.totalBytes) else "File"
            t.kind == Kind.IMAGE -> "Picture"
            t.audioFormat != null -> "Sound ${t.audioFormat.uppercase()}"
            t.res > 0 -> "${t.res}p"
            else -> "Best"
        }
    )
    if (t.section != null) append(" · part")
    if (t.privateFile) append(" · private")
}

private fun statusLine(t: Task, blocked: String?): String = when (t.status) {
    Status.QUEUED -> when {
        t.startAt > System.currentTimeMillis() -> "Starts ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(t.startAt))} · ${quality(t)}"
        blocked != null -> "$blocked · ${quality(t)}"
        else -> "Waiting · ${quality(t)}"
    }
    Status.RUNNING -> buildString {
        append(t.phase.ifBlank { "Starting" })
        if (t.progress in 0f..99.9f) append(" · ${t.progress.toInt()}%")
        if (t.speed > 0) append(" · ${humanSize(t.speed)}/s")
        fmtEta(t.eta).takeIf { it.isNotEmpty() && t.progress in 0f..99.9f }?.let { append(" · $it") }
        if (t.kind != Kind.MEDIA && t.totalBytes > 0) append(" · ${humanSize(t.doneBytes)} of ${humanSize(t.totalBytes)}") else append(" · ${quality(t)}")
    }
    Status.PAUSED -> buildString {
        append("Paused")
        if (t.progress in 0f..99.9f) append(" · ${t.progress.toInt()}%")
        append(" · ${quality(t)}")
    }
    Status.DONE -> listOfNotNull(t.outputName ?: "Done", t.folder).joinToString(" · ")
    Status.FAILED -> t.error ?: "Failed"
    Status.CANCELLED -> "Cancelled"
}
