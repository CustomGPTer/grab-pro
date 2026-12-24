package uk.jj.grabpro

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.UUID
import androidx.compose.foundation.layout.navigationBarsPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runInterruptible

private sealed interface SheetState {
    data class Loading(val text: String) : SheetState
    data class Video(val info: Lookup.Video, val src: Source, val viaStream: Boolean) : SheetState
    data class Playlist(val info: Lookup.Playlist, val src: Source) : SheetState
    data class PickStream(val reason: String) : SheetState
    /** A direct link to a file that isn't video or sound: a document, an archive, an app, a picture. */
    data class File(val probe: FileFetcher.Probe, val url: String) : SheetState
    data class Failed(val message: String, val log: String) : SheetState
}

/** The per-download choices made on the sheet. */
private class Options {
    var private by mutableStateOf(Prefs.privateByDefault.value)
    var sectionOn by mutableStateOf(false)
    var from by mutableStateOf("")
    var to by mutableStateOf("")
    var startAt by mutableLongStateOf(0L)
    /** File name typed with Rename, or null to use the video's own title. */
    var name by mutableStateOf<String?>(null)

    /** "start-end" in seconds, or null for the whole video. Null also if what was typed is not a valid range. */
    fun section(): String? {
        if (!sectionOn) return null
        val a = if (from.isBlank()) 0 else Yt.parseClock(from) ?: return null
        val b = Yt.parseClock(to) ?: return null
        return if (b > a) "$a-$b" else null
    }

    val sectionInvalid: Boolean get() = sectionOn && section() == null
}

/**
 * Works out what can be downloaded from [target] and lets the user choose.
 * Order of attempts: the download engine on the page address; the same again with the browser's login
 * for that site (only if the first try failed); then the streams the page was seen playing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadSheet(
    target: Target,
    onDismiss: () -> Unit,
    onQueued: (String) -> Unit,
    onOpenInBrowser: (String) -> Unit,
    onMessage: (String) -> Unit = {},
) {
    val ctx = LocalContext.current
    val engineUpdating by Yt.updating.collectAsStateWithLifecycle()

    var state by remember(target) { mutableStateOf<SheetState>(SheetState.Loading("Reading page")) }
    var attempt by remember(target) { mutableIntStateOf(0) }
    var picked by remember(target) { mutableStateOf(target.startWith) }
    val options = remember(target) { Options() }

    var duplicateOf by remember(target) { mutableStateOf<Pair<Task, () -> Unit>?>(null) }
    val site = baseDomain(hostOf(target.url)).ifBlank { null }

    // Each item is (address, title, item number within that address or 0).
    fun queue(items: List<Triple<String, String, Int>>, src: Source, choice: Choice) {
        val section = if (items.size == 1) options.section() else null
        // A name typed with Rename applies to a single video; several videos each keep their own title.
        val renamed = if (items.size == 1) safeName(options.name) else null
        DownloadStore.add(items.map { (url, title, item) ->
            Task(
                id = UUID.randomUUID().toString(),
                url = url,
                title = renamed ?: title,
                playlistItem = item,
                res = choice.res,
                audioFormat = choice.audioFormat,
                cookies = src.cookies,
                referer = src.referer,
                userAgent = src.userAgent,
                fixedName = renamed ?: src.fixedName,
                pageUrl = target.url,
                privateFile = options.private,
                privateSession = target.privateSession,
                section = section,
                startAt = options.startAt,
                site = site,
                // The exact size when the site states it: the phone's free space is checked against it before starting.
                totalBytes = if (items.size == 1 && section == null) choice.size else 0,
            )
        })
        if (options.startAt > System.currentTimeMillis()) Scheduler.arm(ctx) else Downloads.kick(ctx)
        val what = if (items.size == 1) items[0].second else "${items.size} videos"       // .second = title
        onQueued(if (options.startAt > System.currentTimeMillis()) "$what, starting ${clock(options.startAt)}" else what)
    }

    /** One video: warn first if the same thing was downloaded before. */
    fun queueOne(url: String, title: String, item: Int, src: Source, choice: Choice) {
        val go = { queue(listOf(Triple(url, title, item)), src, choice) }
        // Only warn about a copy that is still on the phone.
        val before = if (Prefs.duplicateWarn.value) DownloadStore.previous(url, item, choice.res, choice.audioFormat)
            ?.takeIf { p -> p.outputUri == null || stillThere(ctx, p.outputUri) } else null
        if (before != null) duplicateOf = before to go else go()
    }

    fun queueFile(st: SheetState.File, name: String?) {
        val image = st.probe.mime?.startsWith("image/") == true || Library.isImage(st.probe.name ?: "")
        DownloadStore.add(listOf(Task(
            id = UUID.randomUUID().toString(), url = st.url, title = name ?: st.probe.name ?: "Download",
            fixedName = name?.let { n -> st.probe.name?.substringAfterLast('.', "")?.takeIf { it.isNotEmpty() }?.let { "$n.$it" } ?: n },
            kind = if (image) Kind.IMAGE else Kind.FILE, mime = st.probe.mime, totalBytes = st.probe.size.coerceAtLeast(0),
            referer = target.streams.firstOrNull()?.referer ?: target.url.takeIf { it != st.url }, userAgent = target.userAgent,
            pageUrl = target.url, privateFile = options.private, privateSession = target.privateSession, startAt = options.startAt, site = site,
        )))
        if (options.startAt > System.currentTimeMillis()) Scheduler.arm(ctx) else Downloads.kick(ctx)
        onQueued(name ?: st.probe.name ?: "file")
    }

    // Leaving the sheet cancels this, which also stops the engine process doing the lookup.
    LaunchedEffect(target, attempt, picked) {
        state = SheetState.Loading("Reading page")
        val found = try {
            resolve(ctx, target, picked) { state = SheetState.Loading(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: EngineException) {
            SheetState.Failed(e.message ?: "Something went wrong.", e.log)
        } catch (e: Exception) {
            SheetState.Failed(e.message ?: "Something went wrong.", e.stackTraceToString().take(4000))
        }
        state = found
        // Setting "ask for quality every time" switched off: take best quality straight away.
        if (found is SheetState.Video && !Prefs.askQuality.value)
            queueOne(found.info.url ?: found.src.url, found.info.title, found.info.item, found.src, found.info.choices.first())
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        // Scrolls when the screen (or what the keyboard leaves of it) is too short, so Download is always in reach.
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            val heading = when (val s = state) {
                is SheetState.Video -> options.name ?: s.info.title
                is SheetState.Playlist -> s.info.title
                else -> target.title ?: target.url
            }
            Text(
                heading, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Text(
                target.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            val vpn by Net.vpn.collectAsStateWithLifecycle()
            val warnVpn by Prefs.vpnWarn.flow.collectAsStateWithLifecycle()
            if (warnVpn && !vpn) Row(Modifier.padding(horizontal = 20.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_vpn), null, tint = LocalPro.current.warning, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text("No VPN detected: the site can see your IP address.", style = MaterialTheme.typography.bodySmall, color = LocalPro.current.warning)
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = LocalPro.current.hairline)

            when (val s = state) {
                is SheetState.Loading -> Row(Modifier.fillMaxWidth().padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Text(if (engineUpdating) "Updating the download engine first" else s.text)
                }

                is SheetState.Video -> {
                    if (s.viaStream) Note("The engine did not recognise this page, so this is the stream the page itself was playing.")
                    TipCard(
                        Tips.SHEET, "Pick a quality",
                        "Choose a size and tap Download. The options above can save just part of it, keep it private or start it later. Sound only saves MP3 or M4A.",
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp), icon = R.drawable.ic_tune,
                    )
                    OptionsBar(options, allowSection = true)
                    // Tap a tile to choose it, then Download. The quality picked last time starts highlighted.
                    var selected by remember(s.info) { mutableIntStateOf(preselect(s.info.choices)) }
                    var renaming by remember { mutableStateOf(false) }
                    QualityGrid(s.info.choices, selected) { selected = it }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SoftButton("Rename", icon = R.drawable.ic_edit, tint = MaterialTheme.colorScheme.onSurfaceVariant) { renaming = true }
                        Spacer(Modifier.width(10.dp))
                        PrimaryButton("Download", Modifier.weight(1f), icon = R.drawable.ic_download, enabled = !options.sectionInvalid) {
                            val c = s.info.choices[selected.coerceIn(0, s.info.choices.lastIndex)]
                            Prefs.lastAudio = c.audioFormat ?: ""
                            if (c.audioFormat == null) Prefs.lastRes = c.res
                            queueOne(s.info.url ?: s.src.url, s.info.title, s.info.item, s.src, c)
                        }
                    }
                    if (renaming) RenameDialog(
                        current = options.name ?: s.info.title,
                        onDismiss = { renaming = false },
                    ) { options.name = it; renaming = false }
                    // YouTube plays in small pieces, so its "streams" are never a whole video: no point offering them.
                    if (!Np.isYouTube(target.url) && (target.streams.size > 1 || (target.streams.isNotEmpty() && !s.viaStream))) {
                        TextButton(onClick = { state = SheetState.PickStream("Wrong video? These are the streams this page was seen playing.") },
                            modifier = Modifier.padding(horizontal = 12.dp)) {
                            Text("Not the right video? Show streams found on the page (${target.streams.size})")
                        }
                    }
                }

                is SheetState.Playlist -> {
                    OptionsBar(options, allowSection = false)
                    PlaylistPicker(s.info, onSubscribe = if (Subs.has(s.src.url)) null else ({ choice ->
                        val sub = Subs.add(ctx, s.src.url, s.info, choice, options.private)
                        onMessage("Following ${sub.title}. New videos will download by themselves on Wi-Fi while charging.")
                    })) { entries, choice ->
                        // Each video is its own download, saved under its own title.
                        queue(entries.map { Triple(if (it.item > 0) s.src.url else it.url, it.title, it.item) }, s.src, choice)
                    }
                }

                is SheetState.File -> {
                    var renaming by remember { mutableStateOf(false) }
                    val image = s.probe.mime?.startsWith("image/") == true
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconTile(if (image) R.drawable.ic_image else R.drawable.ic_file, MaterialTheme.colorScheme.primary, size = 52.dp, iconSize = 26.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(options.name ?: s.probe.name ?: "Download", style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(
                                    if (s.probe.size > 0) humanSize(s.probe.size) else "Size not given",
                                    s.probe.mime?.substringBefore(';'),
                                    if (s.probe.ranges) "Faster download available" else null,
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    OptionsBar(options, allowSection = false)
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SoftButton("Rename", icon = R.drawable.ic_edit, tint = MaterialTheme.colorScheme.onSurfaceVariant) { renaming = true }
                        Spacer(Modifier.width(10.dp))
                        PrimaryButton("Download", Modifier.weight(1f), icon = R.drawable.ic_download) { queueFile(s, options.name) }
                    }
                    if (renaming) RenameDialog(
                        current = options.name ?: s.probe.name?.substringBeforeLast('.') ?: "",
                        onDismiss = { renaming = false },
                    ) { options.name = it; renaming = false }
                }

                is SheetState.PickStream -> {
                    Note(s.reason)
                    LazyColumn(Modifier.heightIn(max = 400.dp)) {
                        itemsIndexed(target.streams) { i, st ->
                            ListItem(
                                headlineContent = { Text("Stream ${i + 1} · ${st.label}") },
                                supportingContent = { Text(st.url, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingContent = {
                                    Icon(painterResource(if (st.kind == "Audio file") R.drawable.ic_audio else R.drawable.ic_movie), contentDescription = null)
                                },
                                modifier = Modifier.clickable { if (picked == st) attempt++ else picked = st },
                            )
                        }
                    }
                }

                is SheetState.Failed -> Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                    Text("Couldn't get a video from this", style = MaterialTheme.typography.titleSmall)
                    Text(s.message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
                    val hint = when {
                        // Catching the page's stream can't work on YouTube (it plays in small pieces), so no advice to try it.
                        Np.isYouTube(target.url) -> null
                        !target.fromBrowser -> "Open it in the Browser tab, start the video playing, then tap Download. Grab Pro can then save the stream the page plays."
                        target.streams.isEmpty() -> "Start the video playing on the page, then tap Download again so Grab Pro can catch its stream."
                        else -> null
                    }
                    if (hint != null) Text(
                        hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState())) {
                        TextButton(onClick = { picked = target.startWith; attempt++ }) { Text("Retry") }
                        if (!target.fromBrowser) TextButton(onClick = { onOpenInBrowser(target.url) }) { Text("Open in Browser") }
                        if (target.streams.size > 1 && !Np.isYouTube(target.url)) TextButton(onClick = { state = SheetState.PickStream("Streams this page was seen playing:") }) { Text("Other streams") }
                        TextButton(onClick = { copyText(ctx, "${target.url}\n\n${s.log}") }) { Text("Copy error") }
                    }
                }
            }
        }
    }

    duplicateOf?.let { (before, go) ->
        DuplicateDialog(before, onDismiss = { duplicateOf = null }) { duplicateOf = null; go() }
    }
}

@Composable
private fun DuplicateDialog(before: Task, onDismiss: () -> Unit, onGo: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_info), null) },
        title = { Text("Downloaded before") },
        text = {
            Text(
                "You saved this in the same quality on ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(before.created))}" +
                    (before.outputName?.let { " as \"$it\"" } ?: "") + ". Download another copy?"
            )
        },
        confirmButton = { TextButton(onClick = onGo) { Text("Download again") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Note(text: String) = Text(
    text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
)

private fun clock(at: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))

/** Which tile starts highlighted: the quality picked last time if this video has it, otherwise the highest. */
private fun preselect(choices: List<Choice>): Int {
    val audio = Prefs.lastAudio
    if (audio.isNotEmpty()) choices.indexOfFirst { it.audioFormat == audio }.let { if (it >= 0) return it }
    val res = Prefs.lastRes
    if (res > 0) choices.indexOfFirst { it.audioFormat == null && it.res == res }.let { if (it >= 0) return it }
    return 0
}

/** The qualities as a three-across grid of tiles: resolution (or audio format) with the exact file size where known. */
@Composable
private fun QualityGrid(choices: List<Choice>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 4.dp)) {
        choices.withIndex().chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { (i, c) ->
                    Column(Modifier.weight(1f).padding(5.dp)) { QualityTile(c, i == selected) { onSelect(i) } }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun QualityTile(c: Choice, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val colours = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(if (selected) colours.primaryContainer else colours.surface)
            .border(if (selected) 2.dp else 1.dp, if (selected) colours.primary else colours.outlineVariant, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            c.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            color = if (selected) colours.onPrimaryContainer else colours.onSurface,
        )
        // Second line: "60fps" or "Audio", and the file size when the site states one. Blank otherwise.
        val detail = listOfNotNull(c.detail.ifBlank { null }, if (c.size > 0) humanSize(c.size) else null).joinToString(" · ")
        Text(
            detail.ifBlank { " " }, style = MaterialTheme.typography.bodySmall, maxLines = 1,
            color = if (selected) colours.onPrimaryContainer else colours.onSurfaceVariant,
        )
    }
}

/** Change the name the file will be saved under. The extension (.mp4, .mp3 ...) is added automatically. */
@Composable
private fun RenameDialog(current: String, onDismiss: () -> Unit, onRename: (String?) -> Unit) {
    var text by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("File name") },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("Name") }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
        },
        confirmButton = { TextButton(enabled = safeName(text) != null, onClick = { onRename(safeName(text)) }) { Text("Rename") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Save privately / just a section / start later. Shown above the quality list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OptionsBar(o: Options, allowSection: Boolean) {
    var pickingTime by remember { mutableStateOf(false) }
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Pill("Save privately", o.private, icon = R.drawable.ic_private) { o.private = !o.private }
        if (allowSection) Pill("Just a part", o.sectionOn, icon = R.drawable.ic_edit) { o.sectionOn = !o.sectionOn }
        Pill(if (o.startAt > 0) "Starts ${clock(o.startAt)}" else "Start later", o.startAt > 0, icon = R.drawable.ic_schedule) {
            if (o.startAt > 0) o.startAt = 0 else pickingTime = true
        }
    }
    if (o.private) Note("Kept inside Grab Pro, hidden from Gallery and other apps. Find it under Files, Private.")
    if (allowSection && o.sectionOn) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = o.from, onValueChange = { o.from = it }, singleLine = true, label = { Text("From") }, placeholder = { Text("0:00") },
                modifier = Modifier.width(120.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            )
            Spacer(Modifier.width(12.dp))
            OutlinedTextField(
                value = o.to, onValueChange = { o.to = it }, singleLine = true, label = { Text("To") }, placeholder = { Text("1:30") },
                isError = o.sectionInvalid && o.to.isNotBlank(),
                modifier = Modifier.width(120.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            )
        }
        Note(
            if (o.sectionInvalid) "Enter times as minutes:seconds, for example 1:30. 'To' must be later than 'From'."
            else "Only this part is saved. The cut can be a few seconds out either side."
        )
    }

    if (pickingTime) {
        val now = remember { Calendar.getInstance() }
        val picker = rememberTimePickerState(initialHour = (now.get(Calendar.HOUR_OF_DAY) + 1) % 24, initialMinute = 0, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickingTime = false },
            title = { Text("Start downloading at") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    TimePicker(state = picker)
                    Text("If that time has already passed today, it starts tomorrow.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val at = Calendar.getInstance().apply {
                        set(Calendar.HOUR_OF_DAY, picker.hour); set(Calendar.MINUTE, picker.minute)
                        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                        if (timeInMillis <= System.currentTimeMillis() + 30_000) add(Calendar.DAY_OF_YEAR, 1)
                    }
                    o.startAt = at.timeInMillis
                    pickingTime = false
                }) { Text("Set") }
            },
            dismissButton = { TextButton(onClick = { pickingTime = false }) { Text("Cancel") } },
        )
    }
}

/** Tick list for a link holding several videos. Each one is saved under its own title. */
@Composable
private fun PlaylistPicker(info: Lookup.Playlist, onSubscribe: ((Choice) -> Unit)? = null, onDownload: (List<Entry>, Choice) -> Unit) {
    val ticked: SnapshotStateList<Boolean> = remember(info) { info.entries.map { true }.toMutableStateList() }
    var quality by remember { mutableIntStateOf(0) }
    val count = ticked.count { it }

    Row(
        Modifier.fillMaxWidth().clickable {
            val all = count < info.entries.size
            for (i in ticked.indices) ticked[i] = all
        }.padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = count == info.entries.size, onCheckedChange = null, modifier = Modifier.padding(12.dp))
        Text("Select all (${info.entries.size} videos)", style = MaterialTheme.typography.bodyLarge)
    }
    LazyColumn(Modifier.heightIn(max = 260.dp)) {
        itemsIndexed(info.entries) { i, e ->
            Row(
                Modifier.fillMaxWidth().clickable { ticked[i] = !ticked[i] }.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = ticked[i], onCheckedChange = null, modifier = Modifier.padding(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(e.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (e.duration > 0) Text(
                        "%d:%02d".format(e.duration / 60, e.duration % 60),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    Text("Quality", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 20.dp, top = 12.dp))
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Yt.batchChoices.forEachIndexed { i, c ->
            Pill(c.label, quality == i) { quality = i }
        }
    }
    PrimaryButton(
        if (count == 1) "Download 1 video" else "Download $count videos",
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), icon = R.drawable.ic_download, enabled = count > 0,
    ) { onDownload(info.entries.filterIndexed { i, _ -> ticked[i] }, Yt.batchChoices[quality]) }
    if (onSubscribe != null) {
        SoftButton("Subscribe: get new videos automatically", Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 4.dp), icon = R.drawable.ic_subs) {
            onSubscribe(Yt.batchChoices[quality])
        }
        Text(
            "Only videos added from now on are downloaded, at the quality picked above.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
        )
    }
}

private fun toState(found: Lookup, src: Source, viaStream: Boolean, pageTitle: String?): SheetState = when (found) {
    // A caught stream has no title of its own, so it takes the page's.
    is Lookup.Video -> SheetState.Video(if (viaStream && pageTitle != null) found.copy(title = pageTitle) else found, src, viaStream)
    is Lookup.Playlist -> SheetState.Playlist(found, src)
}

private val FILE_EXT = Regex("""\.(pdf|zip|rar|7z|apk|xapk|apks|exe|msi|dmg|iso|img|epub|mobi|docx?|xlsx?|pptx?|csv|txt|gz|tgz|tar|bz2|xz|jpe?g|png|gif|webp|svg|bmp|heic|avif|torrent|json|xml)$""")

private suspend fun resolve(ctx: Context, t: Target, picked: Stream?, stage: (String) -> Unit): SheetState {
    val log = StringBuilder()
    var reason = "No downloadable video was recognised at this address."
    val private = t.privateSession
    val loginFirst = Prefs.useLogin.value

    /** A direct link that isn't a web page, video or sound: offered as a file download. */
    suspend fun asFile(url: String): SheetState.File? = withContext(Dispatchers.IO) {
        try {
            val cookie = if (loginFirst) Cookies.get(private, url) else null
            val p = FileFetcher.probe(url, FileFetcher.Headers(t.userAgent, t.url.takeIf { it != url }, cookie))
            val mime = p.mime?.lowercase() ?: ""
            if (mime.startsWith("text/html") || mime.startsWith("video/") || mime.startsWith("audio/") ||
                mime.contains("mpegurl") || mime.contains("dash+xml")) null else SheetState.File(p, url)
        } catch (_: Exception) { null }
    }

    // A file link tapped in the browser (the page's own download): if it isn't video or sound, it's a plain file.
    if (picked != null && picked.kind == "File") {
        stage("Checking the file")
        asFile(picked.url)?.let { return it }
    }

    // YouTube's bot check (nearly always a VPN) is the real reason whenever it happens, whatever else fails after it.
    var botCheck = false
    fun failed(e: EngineException) {
        if (e.botCheck) botCheck = true
        reason = if (botCheck) Yt.botMessage() else e.message ?: reason
        log.append(e.log).append("\n\n")
    }

    suspend fun attempt(src: Source): Lookup? = try {
        Yt.lookup(ctx, src)
    } catch (e: EngineException) {
        failed(e)
        null
    }

    // One YouTube video: the YouTube engine (NewPipe) first; yt-dlp below is the backup.
    if (picked == null && Np.handles(t.url)) {
        stage("Reading video")
        try {
            val v = runInterruptible(Dispatchers.IO) { Np.lookup(t.url) }
            return SheetState.Video(v, Source(t.url, privateSession = private), false)
        } catch (e: EngineException) {
            failed(e)
            stage("Trying the backup engine")
        }
    }

    // An address that plainly ends in a document, archive or app: straight to the file check.
    if (picked == null && FILE_EXT.containsMatchIn(t.url.substringBefore('?').substringBefore('#').lowercase())) {
        stage("Checking the file")
        asFile(t.url)?.let { return it }
    }

    if (picked == null) {
        // Signed-in downloads: use the browser's login for the site from the first try.
        val first = if (loginFirst && Cookies.has(private, t.url)) Source(t.url, cookies = true, userAgent = t.userAgent, privateSession = private)
        else Source(t.url, privateSession = private)
        attempt(first)?.let { return toState(it, first, false, t.title) }
        // Not a page the engine knows: perhaps a direct link to a file.
        if (!t.fromBrowser || t.streams.isEmpty()) asFile(t.url)?.let { return it }
        if (!first.cookies && Cookies.has(private, t.url)) {
            stage("Retrying with your login for this site")
            val withLogin = Source(t.url, cookies = true, userAgent = t.userAgent, privateSession = private)
            attempt(withLogin)?.let { return toState(it, withLogin, false, t.title) }
        }
        // On YouTube a caught "stream" is only a fragment of the video, so it is never offered in its place.
        if (t.streams.isEmpty() || Np.isYouTube(t.url)) return SheetState.Failed(reason, log.toString())
    }

    val stream = picked ?: t.streams.first()
    stage("Reading the stream this page played")
    val plain = Source(stream.url, referer = stream.referer ?: t.url, userAgent = t.userAgent, fixedName = safeName(t.title), privateSession = private)
    attempt(plain)?.let { return toState(it, plain, true, t.title) }
    if (Cookies.has(private, stream.url, t.url)) {
        stage("Retrying the stream with your login")
        val withLogin = plain.copy(cookies = true)
        attempt(withLogin)?.let { return toState(it, withLogin, true, t.title) }
    }
    return if (picked == null && t.streams.size > 1) SheetState.PickStream("The first stream could not be read. Try another one this page played:")
    else SheetState.Failed(reason, log.toString())
}
