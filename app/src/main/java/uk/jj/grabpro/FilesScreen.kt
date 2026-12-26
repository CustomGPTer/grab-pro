package uk.jj.grabpro

import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.ThumbnailUtils
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import androidx.activity.compose.BackHandler

/** A saved download. [file] is set for one kept in Grab Pro's private folder. */
data class MediaFile(val uri: Uri, val name: String, val size: Long, val added: Long, val mime: String, val isAudio: Boolean, val file: File? = null) {
    val isImage get() = mime.startsWith("image/") || Library.isImage(name)
    val isVideo get() = !isAudio && (mime.startsWith("video/") || Library.isVideo(name))
    val playable get() = isAudio || isVideo
}

/** The Files tab's shelves. */
private val SHELVES = listOf("All", "Videos", "Sound", "Pictures", "Files", "Collections", "Private", "Vault")
private const val S_COLLECTIONS = 5
private const val S_PRIVATE = 6
private const val S_VAULT = 7
private val SORTS = listOf("Newest first", "Oldest first", "Name", "Biggest first")

/** Everything Grab Pro has saved to its folders. No storage permission needed: the app owns these files. */
internal fun queryGallery(ctx: Context, shelf: Int): List<MediaFile> {
    val out = mutableListOf<MediaFile>()
    fun query(collection: Uri, path: String, isAudio: Boolean) {
        val columns = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATA,
        )
        try {
            ctx.contentResolver.query(
                collection, columns, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("$path%"),
                "${MediaStore.MediaColumns.DATE_ADDED} DESC",
            )?.use { c ->
                while (c.moveToNext()) {
                    // Deleted outside Grab Pro but not yet dropped by the media store: leave it out.
                    if (!pathStillThere(c.getString(5))) continue
                    out += MediaFile(
                        uri = ContentUris.withAppendedId(collection, c.getLong(0)),
                        name = c.getString(1) ?: "",
                        size = c.getLong(2),
                        added = c.getLong(3) * 1000,
                        mime = c.getString(4) ?: "*/*",
                        isAudio = isAudio,
                    )
                }
            }
        } catch (_: Exception) { /* storage not ready; show what we have */ }
    }
    val v = MediaStore.VOLUME_EXTERNAL_PRIMARY
    if (shelf == 0 || shelf == 1) query(MediaStore.Video.Media.getContentUri(v), "Movies/${Library.FOLDER}/", false)
    if (shelf == 0 || shelf == 2) query(MediaStore.Audio.Media.getContentUri(v), "Music/${Library.FOLDER}/", true)
    if (shelf == 0 || shelf == 3) query(MediaStore.Images.Media.getContentUri(v), "Pictures/${Library.FOLDER}/", false)
    if (shelf == 0 || shelf == 4) query(MediaStore.Downloads.getContentUri(v), "Download/${Library.FOLDER}/", false)
    return out.distinctBy { it.uri }.sortedByDescending { it.added }
}

/** Files kept inside Grab, which Gallery and other apps cannot see. */
internal fun queryPrivate(ctx: Context): List<MediaFile> =
    Library.privateDir(ctx).listFiles().orEmpty().filter { it.isFile }.sortedByDescending { it.lastModified() }.map {
        val audio = Library.isAudio(it.name)
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.extension.lowercase()) ?: if (audio) "audio/*" else if (Library.isVideo(it.name)) "video/*" else "*/*"
        MediaFile(Uri.fromFile(it), it.name, it.length(), it.lastModified(), mime, audio, it)
    }

private fun sorted(list: List<MediaFile>, sort: Int): List<MediaFile> = when (sort) {
    1 -> list.sortedBy { it.added }
    2 -> list.sortedBy { it.name.lowercase() }
    3 -> list.sortedByDescending { it.size }
    else -> list.sortedByDescending { it.added }
}

@Composable
fun FilesScreen(padding: PaddingValues, message: (String) -> Unit, startShelf: Int = 0) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val tasks by DownloadStore.tasks.collectAsStateWithLifecycle()
    val edits by uk.jj.grabpro.edit.EditWork.jobs.collectAsStateWithLifecycle()
    val collections by Shelves.collections.collectAsStateWithLifecycle()
    val sort by Prefs.librarySort.flow.collectAsStateWithLifecycle()
    val doneCount = tasks.count { it.status == Status.DONE } + edits.count { it.status == uk.jj.grabpro.edit.EditStatus.DONE }
    var shelf by rememberSaveable { mutableIntStateOf(startShelf) }
    var openCollection by rememberSaveable { mutableStateOf<String?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var all by remember { mutableStateOf<List<MediaFile>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    var pendingDelete by remember { mutableStateOf<MediaFile?>(null) }
    var renaming by remember { mutableStateOf<MediaFile?>(null) }
    var collecting by remember { mutableStateOf<MediaFile?>(null) }
    var newCollection by remember { mutableStateOf(false) }
    var collectionMenu by remember { mutableStateOf<LibCollection?>(null) }
    /** The pictures being looked through, as they were when the viewer opened, and the one it opened on. */
    var viewing by remember { mutableStateOf<Pair<List<MediaFile>, Int>?>(null) }
    var sealing by remember { mutableStateOf<String?>(null) }
    var sortMenu by remember { mutableStateOf(false) }
    val lockOn by Prefs.lockOn.flow.collectAsStateWithLifecycle()
    val showVault = shelf == S_VAULT
    val showPrivate = shelf == S_PRIVATE
    val inCollections = shelf == S_COLLECTIONS
    val current = collections.firstOrNull { it.id == openCollection }

    // Reloads when Grab Pro comes back to the front or a file changes elsewhere (deleted in Gallery, say).
    val changes = rememberMediaTick()
    LaunchedEffect(doneCount, refresh, shelf, changes) {
        all = when {
            showVault -> emptyList()
            showPrivate -> withContext(Dispatchers.IO) { queryPrivate(ctx) }
            inCollections -> withContext(Dispatchers.IO) { queryGallery(ctx, 0) + queryPrivate(ctx) }
            else -> withContext(Dispatchers.IO) { queryGallery(ctx, shelf) }
        }
    }
    // Back closes a collection or the search first, as their own arrows do, rather than leaving Grab Pro.
    BackHandler(enabled = (inCollections && current != null) || searching) {
        if (searching) { searching = false; query = "" } else openCollection = null
    }
    val files = remember(all, sort, query, current, inCollections) {
        val base = if (inCollections) {
            if (current == null) emptyList() else { val byUri = all.associateBy { it.uri.toString() }; current.items.mapNotNull { byUri[it] } }
        } else sorted(all, sort)
        if (query.isBlank()) base else base.filter { it.name.contains(query.trim(), ignoreCase = true) }
    }
    // Long press a file to choose several. Moving to another shelf or collection starts afresh.
    val sel = remember { Selection() }
    LaunchedEffect(shelf, openCollection) { sel.clear() }
    LaunchedEffect(files, showVault) { if (!showVault) sel.show(files.associate { it.uri.toString() to it.size }) }
    BackHandler(enabled = sel.on) { sel.clear() }
    val pictures = files.filter { it.isImage }
    val watching = remember(all, shelf, query, refresh, changes) {
        if (query.isNotBlank() || shelf !in 0..2) emptyList()
        else { val byUri = all.associateBy { it.uri.toString() }; Prefs.partWatched().mapNotNull { (k, pd) -> byUri[k]?.let { it to pd } }.take(10) }
    }

    fun seal(f: MediaFile) {
        sealing = "Sealing ${f.name} into the vault"
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                if (f.file != null) VaultActions.sealFile(ctx, f.file) else VaultActions.sealShared(ctx, f.uri, f.name)
            }
            sealing = null
            if (err == null) Shelves.forget(f.uri.toString())
            message(err ?: "Sealed into the vault")
            refresh++
        }
    }

    fun delete(gone: List<MediaFile>) {
        scope.launch {
            val left = withContext(Dispatchers.IO) { Library.delete(ctx, gone.map { it.uri.toString() }) }
            when {
                left.isNotEmpty() -> message("Couldn't delete ${if (left.size == 1) gone.first { it.uri.toString() in left }.name else "${left.size} files"}. Try deleting ${if (left.size == 1) "it" else "them"} in your Files app.")
                gone.size > 1 -> message("${gone.size} files deleted")
            }
            refresh++
        }
    }

    fun open(f: MediaFile) = when {
        f.playable -> uk.jj.grabpro.play.PlayerActivity.open(ctx, f.uri, f.name)
        f.isImage -> viewing = pictures to pictures.indexOf(f)
        else -> openElsewhere(ctx, f, message)
    }

    fun edit(f: MediaFile) = uk.jj.grabpro.edit.EditorActivity.start(
        ctx, if (f.file != null) uk.jj.grabpro.edit.EditInput(f.file.absolutePath, f.name, uk.jj.grabpro.edit.Place.PRIVATE)
        else uk.jj.grabpro.edit.EditInput(f.uri.toString(), f.name, uk.jj.grabpro.edit.Place.GALLERY),
    )

    Column(Modifier.fillMaxSize().padding(padding)) {
        if (sel.on) SelectBar(sel, Modifier.padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 4.dp))
        else Row(Modifier.heightIn(min = 80.dp).padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Files", style = MaterialTheme.typography.headlineMedium)
                Text(
                    when {
                        showVault -> "Encrypted. Only your ${AppLock.word} opens it."
                        inCollections && current == null -> if (collections.isEmpty()) "Group files your way" else "${collections.size} collection${if (collections.size == 1) "" else "s"}"
                        files.isEmpty() -> "Everything you save lands here"
                        else -> "${files.size} item${if (files.size == 1) "" else "s"} · ${humanSize(files.sumOf { it.size })}"
                    },
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            RoundIcon(if (searching) R.drawable.ic_close else R.drawable.ic_search, if (searching) "Close search" else "Search") {
                searching = !searching; if (!searching) query = ""
            }
            if (!inCollections && !showVault) Box {
                RoundIcon(R.drawable.ic_sort, "Sort", Modifier.padding(start = 8.dp)) { sortMenu = true }
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    SORTS.forEachIndexed { i, label ->
                        DropdownMenuItem(
                            text = { Text(label, fontWeight = if (sort == i) androidx.compose.ui.text.font.FontWeight.Bold else null) },
                            leadingIcon = if (sort == i) ({ Icon(painterResource(R.drawable.ic_check), null, tint = MaterialTheme.colorScheme.primary) }) else null,
                            onClick = { Prefs.librarySort.value = i; sortMenu = false },
                        )
                    }
                }
            }
        }
        if (searching) OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text("Search by name") },
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
            shape = RoundedCornerShape(50),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        )
        val pills = rememberScrollState()
        // A shelf far along the row (Collections, Private, Vault) is scrolled into view when the screen opens on it.
        LaunchedEffect(Unit) { if (shelf >= S_COLLECTIONS) pills.scrollTo(pills.maxValue) }
        Row(Modifier.horizontalScroll(pills).padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SHELVES.forEachIndexed { i, label ->
                Pill(label, shelf == i, icon = when (i) { S_COLLECTIONS -> R.drawable.ic_collection; S_PRIVATE -> R.drawable.ic_private; S_VAULT -> R.drawable.ic_lock; else -> null }) {
                    shelf = i; if (i != S_COLLECTIONS) openCollection = null
                }
            }
        }
        if (!showVault && !inCollections && files.isNotEmpty()) TipCard(
            Tips.FILES, "Do more with a file",
            "Tap ⋯ on any file to trim, convert, compress or join it, add it to a collection, or seal it into the vault. Touch and hold a file to choose several.",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp), icon = R.drawable.ic_cut,
        )
        sealing?.let { NoticeBar(R.drawable.ic_lock, it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), tint = LocalPro.current.gold) }
        edits.firstOrNull { it.status == uk.jj.grabpro.edit.EditStatus.RUNNING }?.let { j ->
            NoticeBar(R.drawable.ic_edit, "${uk.jj.grabpro.edit.EditWork.verb(j.op)} ${j.inputs.first().name} · ${(j.progress * 100).toInt()}%",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp), tint = MaterialTheme.colorScheme.primary,
                action = "Cancel", onAction = { uk.jj.grabpro.edit.EditWork.cancel(j.id) })
        }
        when {
            showVault -> VaultShelf(onSetUpLock = { AppLock.setup.value = 1 }, message = message, search = query, sel = sel)
            inCollections && current == null -> CollectionGrid(collections, onOpen = { openCollection = it.id }, onMenu = { collectionMenu = it }, onNew = { newCollection = true })
            files.isEmpty() && watching.isEmpty() -> when {
                inCollections -> Column {
                    CollectionHeader(current!!, onBack = { openCollection = null }, onMenu = { collectionMenu = current })
                    EmptyState("Nothing here yet", "Add files from any shelf with their ⋯ menu, Add to a collection.", icon = R.drawable.ic_collection, scroll = true)
                }
                query.isNotBlank() -> EmptyState("Nothing matches", "No file name contains \"${query.trim()}\".", icon = R.drawable.ic_search, scroll = true)
                showPrivate -> EmptyState("No private files", "Tick 'Save privately' when downloading to keep a file here, hidden from Gallery and other apps. Private files are deleted if Grab Pro is uninstalled.", icon = R.drawable.ic_private, scroll = true)
                else -> EmptyState("No files yet", "Finished downloads are saved under Grab Pro in Movies, Music, Pictures and Download. They appear here and in your other apps.", icon = R.drawable.ic_folder, scroll = true)
            }
            else -> LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (inCollections && current != null) item { CollectionHeader(current, onBack = { openCollection = null }, onMenu = { collectionMenu = current }) }
                if (watching.isNotEmpty()) item {
                    Column {
                        Text("Continue watching", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 8.dp, top = 4.dp, bottom = 8.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            watching.forEach { (f, pd) -> ContinueCard(f, pd.first, pd.second, enabled = !sel.on) { open(f) } }
                        }
                        if (files.isNotEmpty()) Text("Everything", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 8.dp, top = 14.dp))
                    }
                }
                items(files, key = { it.uri.toString() }) { f ->
                    FileRow(
                        f, changes, message, sel,
                        onOpen = { open(f) },
                        onSeal = if (lockOn) ({ seal(f) }) else null,
                        onDelete = { pendingDelete = f },
                        onRename = { renaming = f },
                        onEdit = if (f.playable) ({ edit(f) }) else null,
                        onCollect = { collecting = f },
                        onUncollect = if (inCollections && current != null) ({ Shelves.toggle(current.id, f.uri.toString()) }) else null,
                        onMoveToGallery = {
                            scope.launch {
                                val moved = withContext(Dispatchers.IO) { try { f.file?.let { Library.moveToGallery(ctx, it) }; true } catch (_: Exception) { false } }
                                message(if (moved) "Moved to Gallery" else "Couldn't move ${f.name}. Check there's enough free space and try again.")
                                refresh++
                            }
                        },
                    )
                }
            }
        }
    }

    viewing?.let { (shown, start) ->
        PictureViewer(
            count = shown.size, start = start, title = { shown[it].name },
            load = { i, side -> withContext(Dispatchers.IO) { loadPicture(ctx, shown[i], side) } },
            onClose = { viewing = null },
        )
    }

    collecting?.let { f ->
        val key = f.uri.toString()
        AlertDialog(
            onDismissRequest = { collecting = null },
            title = { Text("Add to a collection") },
            text = {
                Column {
                    if (collections.isEmpty()) Text("No collections yet. Make one to start grouping files.", style = MaterialTheme.typography.bodyMedium)
                    collections.forEach { c ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { Shelves.toggle(c.id, key) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.Checkbox(checked = key in c.items, onCheckedChange = null)
                            Text(c.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 10.dp).weight(1f))
                            Text("${c.items.size}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    TextButton(onClick = { newCollection = true }) { Text("+ New collection") }
                }
            },
            confirmButton = { TextButton(onClick = { collecting = null }) { Text("Done") } },
        )
    }

    if (newCollection) NameDialog("New collection", "", "Create", onDismiss = { newCollection = false }) { name ->
        val c = Shelves.create(name, collecting?.uri?.toString())
        newCollection = false
        if (collecting == null) { shelf = S_COLLECTIONS; openCollection = c.id }
    }

    collectionMenu?.let { c ->
        var renamingC by remember(c.id) { mutableStateOf(false) }
        var deletingC by remember(c.id) { mutableStateOf(false) }
        when {
            renamingC -> NameDialog("Rename collection", c.name, "Rename", onDismiss = { collectionMenu = null }) { Shelves.rename(c.id, it); collectionMenu = null }
            deletingC -> AlertDialog(
                onDismissRequest = { collectionMenu = null },
                title = { Text("Delete \"${c.name}\"?") },
                text = { Text("Only the collection goes. The files in it stay where they are.") },
                confirmButton = { TextButton(onClick = { Shelves.delete(c.id); if (openCollection == c.id) openCollection = null; collectionMenu = null }) { Text("Delete") } },
                dismissButton = { TextButton(onClick = { collectionMenu = null }) { Text("Cancel") } },
            )
            else -> AlertDialog(
                onDismissRequest = { collectionMenu = null },
                title = { Text(c.name) },
                text = { Text("${c.items.size} file${if (c.items.size == 1) "" else "s"}") },
                confirmButton = { TextButton(onClick = { renamingC = true }) { Text("Rename") } },
                dismissButton = { TextButton(onClick = { deletingC = true }) { Text("Delete") } },
            )
        }
    }

    renaming?.let { f ->
        var text by remember(f) { mutableStateOf(f.name.substringBeforeLast('.')) }
        var failed by remember(f) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename file") },
            text = {
                Column {
                    OutlinedTextField(value = text, onValueChange = { text = it; failed = false }, label = { Text("Name") }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
                    if (failed) Text(
                        "That name could not be used. Another file may already have it.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = safeName(text) != null, onClick = {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { rename(ctx, f, text) }
                        if (ok) { renaming = null; refresh++ } else failed = true
                    }
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }

    pendingDelete?.let { f ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete this file?") },
            text = { Text(f.name) },
            confirmButton = {
                TextButton(onClick = { pendingDelete = null; delete(listOf(f)) }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
        )
    }

    val picked = if (showVault) emptyList() else files.filter { it.uri.toString() in sel }
    if (sel.asking && picked.isNotEmpty()) DeleteFilesDialog(
        if (picked.size == 1) "Delete this file?" else "Delete ${picked.size} files?",
        if (picked.size == 1) picked.first().name
        else "They will be deleted from this phone, ${humanSize(picked.sumOf { it.size })} in all." + if (inCollections) " Not just from this collection." else "",
        onDismiss = { sel.asking = false },
    ) { sel.clear(); delete(picked) }
}

@Composable
private fun NameDialog(title: String, start: String, confirm: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(start) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = text, onValueChange = { text = it.take(60) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { onDone(text) }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The collections, as cards. */
@Composable
internal fun CollectionGrid(list: List<LibCollection>, onOpen: (LibCollection) -> Unit, onMenu: (LibCollection) -> Unit, onNew: () -> Unit) {
    if (list.isEmpty()) {
        EmptyState("No collections yet", "Make collections to group files your way: a series, an album, a trip. A file can be in as many as you like.",
            icon = R.drawable.ic_collection, action = "New collection", scroll = true, onAction = onNew)
        return
    }
    val pro = LocalPro.current
    LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(list, key = { it.id }) { c ->
            ProCard(Modifier.fillMaxWidth(), onClick = { onOpen(c) }, padding = PaddingValues(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(52.dp).clip(RoundedCornerShape(14.dp))
                            .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, pro.gold))),
                        contentAlignment = Alignment.Center,
                    ) { Icon(painterResource(R.drawable.ic_collection), null, tint = androidx.compose.ui.graphics.Color.White) }
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                        Text(c.name, style = MaterialTheme.typography.bodyLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${c.items.size} file${if (c.items.size == 1) "" else "s"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { onMenu(c) }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
                }
            }
        }
        item { SoftButton("New collection", Modifier.fillMaxWidth().padding(top = 4.dp), icon = R.drawable.ic_add, onClick = onNew) }
    }
}

@Composable
private fun CollectionHeader(c: LibCollection, onBack: () -> Unit, onMenu: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), "All collections") }
        Text(c.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        IconButton(onClick = onMenu) { Icon(Icons.Filled.MoreVert, contentDescription = "Collection options") }
    }
}

/** A part-watched video or sound file, with how far through it is. */
@Composable
private fun ContinueCard(f: MediaFile, pos: Long, dur: Long, enabled: Boolean = true, onClick: () -> Unit) {
    val thumb = rememberThumb(f)
    Column(Modifier.width(168.dp).alpha(if (enabled) 1f else 0.4f).clip(RoundedCornerShape(16.dp)).clickable(enabled = enabled, onClick = onClick)) {
        Box(Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
            val t = thumb
            if (t != null) Image(t, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Icon(painterResource(if (f.isAudio) R.drawable.ic_audio else R.drawable.ic_movie), null, tint = MaterialTheme.colorScheme.primary)
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(50)).background(androidx.compose.ui.graphics.Color(0x99000000)), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_play), null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(20.dp))
            }
            if (dur > 0) ProgressLine((pos * 100f / dur).coerceIn(0f, 100f), Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp), height = 4.dp)
        }
        Text(f.name, style = MaterialTheme.typography.bodySmall, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp))
        if (dur > 0) Text("${uk.jj.grabpro.edit.clockOf(dur - pos)} left", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 2.dp))
    }
}

/** A small picture for a video, picture or sound file (its cover art), or null while loading or if there is none. */
@Composable
private fun rememberThumb(f: MediaFile): ImageBitmap? {
    val ctx = LocalContext.current
    var thumb by remember(f.uri) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(f.uri) {
        thumb = withContext(Dispatchers.IO) {
            try {
                val size = Size(320, 180)
                (if (f.file != null) when {
                    f.isImage -> ThumbnailUtils.createImageThumbnail(f.file, size, null)
                    f.isVideo -> ThumbnailUtils.createVideoThumbnail(f.file, size, null)
                    f.isAudio -> ThumbnailUtils.createAudioThumbnail(f.file, size, null)
                    else -> null
                } else if (f.isVideo || f.isImage || f.isAudio) ctx.contentResolver.loadThumbnail(f.uri, size, null) else null)?.asImageBitmap()
            } catch (_: Exception) { null }
        }
    }
    return thumb
}

@Composable
private fun FileRow(
    f: MediaFile, changes: Int, message: (String) -> Unit, sel: Selection, onOpen: () -> Unit, onDelete: () -> Unit, onRename: () -> Unit, onMoveToGallery: () -> Unit, onSeal: (() -> Unit)?,
    onEdit: (() -> Unit)?, onCollect: () -> Unit, onUncollect: (() -> Unit)?,
) {
    val ctx = LocalContext.current
    val thumb = rememberThumb(f)
    var menu by remember { mutableStateOf(false) }
    val progress = remember(f.uri, changes) { Prefs.playPosition(f.uri.toString()) to Prefs.playDuration(f.uri.toString()) }
    val picked = f.uri.toString() in sel
    ProCard(
        Modifier.fillMaxWidth().pickable(sel, f.uri.toString(), RoundedCornerShape(22.dp), onOpen), color = pickedColor(picked), edge = pickedEdge(picked),
        padding = PaddingValues(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 2.dp),
    ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(width = 96.dp, height = 58.dp).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            val t = thumb
            if (t != null) Image(t, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Icon(
                painterResource(when { f.isAudio -> R.drawable.ic_audio; f.isVideo -> R.drawable.ic_movie; f.isImage -> R.drawable.ic_image; else -> R.drawable.ic_file }),
                contentDescription = null, tint = MaterialTheme.colorScheme.primary,
            )
            if (f.isVideo && t != null) Box(Modifier.size(26.dp).clip(RoundedCornerShape(50)).background(androidx.compose.ui.graphics.Color(0x99000000)), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_play), null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(16.dp))
            }
            if (progress.first > 0 && progress.second > 0) ProgressLine(
                (progress.first * 100f / progress.second).coerceIn(0f, 100f), Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(5.dp), height = 3.dp,
            )
            if (sel.on) Tick(picked, Modifier.align(Alignment.TopStart).padding(5.dp), onPicture = true)
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(f.name, style = MaterialTheme.typography.bodyMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "${humanSize(f.size)}  ·  ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(f.added))}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (onEdit != null) DropdownMenuItem(text = { Text("Edit") }, leadingIcon = { Icon(painterResource(R.drawable.ic_cut), null) }, onClick = { menu = false; onEdit() })
                DropdownMenuItem(text = { Text("Add to a collection") }, leadingIcon = { Icon(painterResource(R.drawable.ic_collection), null) }, onClick = { menu = false; onCollect() })
                if (onUncollect != null) DropdownMenuItem(text = { Text("Remove from this collection") }, onClick = { menu = false; onUncollect() })
                if (f.file == null) DropdownMenuItem(text = { Text("Open in another app") }, onClick = { menu = false; openElsewhere(ctx, f, message) })
                else DropdownMenuItem(text = { Text("Move to Gallery") }, onClick = { menu = false; onMoveToGallery() })
                if (onSeal != null) DropdownMenuItem(text = { Text("Seal into the vault") }, onClick = { menu = false; onSeal() })
                DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; onRename() })
                DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; onDelete() })
            }
        }
    }
    }
}

/** Renames a saved file, keeping its extension. Works for Gallery files (which Grab owns) and private ones. */
private fun rename(ctx: Context, f: MediaFile, newName: String): Boolean {
    val base = safeName(newName) ?: return false
    val ext = f.name.substringAfterLast('.', "")
    val name = if (ext.isEmpty()) base else "$base.$ext"
    if (name == f.name) return true
    return try {
        if (f.file != null) {
            val dest = File(f.file.parentFile, name)
            if (dest.exists()) false
            // Everything that knows the file by its address is told the new one.
            else f.file.renameTo(dest).also { moved -> if (moved) Library.moved(f.uri.toString(), Uri.fromFile(dest).toString(), name) }
        } else {
            val done = ctx.contentResolver.update(f.uri, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }, null, null) > 0
            if (done) Library.moved(f.uri.toString(), f.uri.toString(), name)
            done
        }
    } catch (_: Exception) { false }
}

private fun openElsewhere(ctx: Context, f: MediaFile, message: (String) -> Unit) = openWith(ctx, f.uri, f.mime, message, choose = false)

/**
 * Opens a saved file in another app, asking which when [choose] is set. One of Grab Pro's private files is lent to
 * that app, that file only.
 */
internal fun openWith(ctx: Context, uri: Uri, mime: String?, message: (String) -> Unit, choose: Boolean = true) {
    try {
        val shared = if (uri.scheme == "file") androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File(uri.path ?: "")) else uri
        val type = mime?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.contains('/') && !it.endsWith("/octet-stream") } ?: ctx.contentResolver.getType(shared) ?: "*/*"
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(shared, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity((if (choose) Intent.createChooser(i, "Open with") else i).apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    } catch (_: ActivityNotFoundException) { message("No app on this phone can open that file") } catch (e: Exception) { message("That file couldn't be opened: ${e.message ?: "please try again"}") }
}


/** A picture from Grab Pro's folders or private folder, scaled to about [side] pixels. */
private fun loadPicture(ctx: Context, f: MediaFile, side: Int): androidx.compose.ui.graphics.ImageBitmap? = try {
    fun open() = if (f.file != null) f.file.inputStream() else ctx.contentResolver.openInputStream(f.uri)
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open()?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= side && bounds.outHeight / (sample * 2) >= side) sample *= 2
    open()?.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) }?.asImageBitmap()
} catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
