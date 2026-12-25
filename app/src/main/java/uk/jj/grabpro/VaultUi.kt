package uk.jj.grabpro

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.jj.grabpro.play.PlayerActivity
import uk.jj.grabpro.secure.BioKey
import uk.jj.grabpro.secure.Keyring
import uk.jj.grabpro.secure.Vault
import java.text.DateFormat
import java.util.Date

/**
 * The Vault shelf in the Files tab: files sealed with the app lock's key. Videos and sound play in Grab Pro's own
 * player and pictures open in its own viewer, decrypted in memory only. Copy out and Move out ask for a fingerprint
 * or the PIN first.
 */
@Composable
fun VaultShelf(onSetUpLock: () -> Unit, message: (String) -> Unit, search: String = "", sel: Selection = remember { Selection() }) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val lockOn by Prefs.lockOn.flow.collectAsStateWithLifecycle()
    var items by remember { mutableStateOf<List<Vault.Item>?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf<String?>(null) }
    /** The pictures being looked through, as they were when the viewer opened, and the one it opened on. */
    var viewing by remember { mutableStateOf<Pair<List<Vault.Item>, Int>?>(null) }
    var confirmFor by remember { mutableStateOf<Pair<Vault.Item, Boolean>?>(null) }   // item, move (true) or copy
    var deleting by remember { mutableStateOf<Vault.Item?>(null) }

    if (!lockOn) {
        EmptyState(
            "Your vault is waiting", "Turn on the app lock to get an encrypted vault. Anything you put in it can only be opened with your PIN or password, on this phone.",
            icon = R.drawable.ic_lock, action = "Set up the lock", scroll = true, onAction = onSetUpLock,
        )
        return
    }

    val edits by uk.jj.grabpro.edit.EditWork.jobs.collectAsStateWithLifecycle()
    val editsDone = edits.count { it.status == uk.jj.grabpro.edit.EditStatus.DONE }
    LaunchedEffect(refresh, editsDone) { items = withContext(Dispatchers.IO) { try { Vault.list(ctx) } catch (_: Exception) { emptyList() } } }
    val list = items?.let { all -> if (search.isBlank()) all else all.filter { it.name.contains(search.trim(), ignoreCase = true) } }
    val pictures = list.orEmpty().filter { Library.isImage(it.name) }
    LaunchedEffect(list) { if (list != null) sel.show(list.associate { it.id to it.size }) }

    Column(Modifier.fillMaxSize()) {
        if (busy != null) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(busy!!, style = MaterialTheme.typography.bodySmall)
        }
        when {
            list == null -> Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> EmptyState(
                "Nothing in the vault yet",
                "Seal a file from the Files tab's menu, or turn on 'Seal downloads into the vault' in Settings so finished downloads go straight in.",
                icon = R.drawable.ic_lock, scroll = true,
            )
            else -> LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_lock), null, tint = LocalPro.current.gold, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "${list.size} sealed · ${humanSize(list.sumOf { it.size })} · encrypted with your ${AppLock.word}",
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(list, key = { it.id }) { item ->
                    VaultRow(
                        item, sel,
                        onOpen = {
                            when {
                                Library.isImage(item.name) -> viewing = pictures to pictures.indexOf(item)
                                Library.isVideo(item.name) || Library.isAudio(item.name) -> uk.jj.grabpro.play.PlayerActivity.startVault(ctx, item.id, item.name)
                                else -> message("Only videos, sound and pictures open inside Grab Pro. Copy it out to open it in another app.")
                            }
                        },
                        onCopyOut = { confirmFor = item to false },
                        onMoveOut = { confirmFor = item to true },
                        onDelete = { deleting = item },
                        onEdit = if (Library.isVideo(item.name) || Library.isAudio(item.name)) ({
                            uk.jj.grabpro.edit.EditorActivity.start(ctx, uk.jj.grabpro.edit.EditInput(item.id, item.name, uk.jj.grabpro.edit.Place.VAULT))
                        }) else null,
                    )
                }
            }
        }
    }

    confirmFor?.let { (item, move) ->
        ConfirmIdentity(onCancel = { confirmFor = null }) {
            confirmFor = null
            busy = if (move) "Moving ${item.name} out of the vault" else "Copying ${item.name} out of the vault"
            scope.launch {
                val s = withContext(Dispatchers.IO) { if (move) VaultActions.moveOut(ctx, item) else VaultActions.copyOut(ctx, item) }
                busy = null
                message(if (s == null) "That didn't work. Check there's enough free space and try again." else "Saved to ${s.folder}")
                refresh++
            }
        }
    }

    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete from the vault?") },
            text = { Text("${item.name} will be gone for good. There is no other copy.") },
            confirmButton = { TextButton(onClick = { deleting = null; scope.launch { withContext(Dispatchers.IO) { Vault.remove(ctx, item) }; refresh++ } }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }

    val picked = list.orEmpty().filter { it.id in sel }
    if (sel.asking && picked.isNotEmpty()) DeleteFilesDialog(
        if (picked.size == 1) "Delete from the vault?" else "Delete ${picked.size} files from the vault?",
        if (picked.size == 1) "${picked.first().name} will be gone for good. There is no other copy."
        else "They will be gone for good, ${humanSize(picked.sumOf { it.size })} in all. There are no other copies.",
        onDismiss = { sel.asking = false },
    ) {
        sel.clear()
        scope.launch {
            val left = withContext(Dispatchers.IO) { picked.count { !Vault.remove(ctx, it) } }
            message(if (left > 0) "Couldn't delete ${if (left == 1) "one file" else "$left files"}. Please try again." else if (picked.size == 1) "Deleted from the vault" else "${picked.size} files deleted from the vault")
            refresh++
        }
    }

    viewing?.let { (shown, start) ->
        PictureViewer(
            count = shown.size, start = start, title = { shown[it].name },
            load = { i, side -> withContext(Dispatchers.IO) { try { Pictures.load(ctx, shown[i], side) } catch (_: Exception) { null } } },
            onClose = { viewing = null },
        )
    }
}

@Composable
private fun VaultRow(item: Vault.Item, sel: Selection, onOpen: () -> Unit, onCopyOut: () -> Unit, onMoveOut: () -> Unit, onDelete: () -> Unit, onEdit: (() -> Unit)?) {
    val ctx = LocalContext.current
    var thumb by remember(item.id) { mutableStateOf(Pictures.cached("${item.id}@240")) }
    var menu by remember { mutableStateOf(false) }
    val image = Library.isImage(item.name)
    LaunchedEffect(item.id) { if (image && thumb == null) thumb = withContext(Dispatchers.IO) { try { Pictures.load(ctx, item, 240) } catch (_: Exception) { null } } }
    val picked = item.id in sel
    ProCard(
        Modifier.fillMaxWidth().pickable(sel, item.id, RoundedCornerShape(22.dp), onOpen), color = pickedColor(picked), edge = pickedEdge(picked),
        padding = PaddingValues(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 72.dp, height = 56.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                val t = thumb
                if (t != null) Image(t, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else Icon(
                    painterResource(when { Library.isAudio(item.name) -> R.drawable.ic_audio; Library.isVideo(item.name) -> R.drawable.ic_movie; image -> R.drawable.ic_image; else -> R.drawable.ic_file }),
                    null, tint = LocalPro.current.gold,
                )
                if (sel.on) Tick(picked, Modifier.align(Alignment.TopStart).padding(5.dp), onPicture = true)
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(item.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(humanSize(item.size), DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(item.added)), item.source.ifBlank { null }).joinToString("  ·  "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
            }
            Box {
                androidx.compose.material3.IconButton(onClick = { menu = true }) { Icon(painterResource(R.drawable.ic_more), "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (onEdit != null) DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text("Copy out") }, onClick = { menu = false; onCopyOut() })
                    DropdownMenuItem(text = { Text("Move out") }, onClick = { menu = false; onMoveOut() })
                    DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

/**
 * Confirms it's you before a file leaves the vault: a fingerprint if that is set up, otherwise the PIN or password.
 * A wrong PIN counts towards the wrong-try limits like on the lock screen.
 */
@Composable
fun ConfirmIdentity(onCancel: () -> Unit, onOk: () -> Unit) {
    val ctx = LocalContext.current
    val act = ctx as? FragmentActivity
    val scope = rememberCoroutineScope()
    var askPin by remember { mutableStateOf(!(Prefs.lockBio.value && BioKey.enrolled(ctx) && act != null && AppLock.strongBiometric(ctx))) }
    var pin by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!askPin && act != null) AppLock.confirmBiometric(act, onOk) { askPin = true } }
    if (askPin) AlertDialog(
        onDismissRequest = onCancel,
        icon = { Icon(painterResource(R.drawable.ic_lock), null) },
        title = { Text("Confirm it's you") },
        text = {
            Column {
                Text("Enter your ${AppLock.word} to take this file out of the vault.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = pin, onValueChange = { pin = if (AppLock.isPassword) it else it.filter(Char::isDigit) }, singleLine = true, enabled = !checking,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = if (AppLock.isPassword) KeyboardType.Password else KeyboardType.NumberPassword),
                    shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth(),
                )
                if (note.isNotEmpty()) Text(note, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            }
        },
        confirmButton = {
            TextButton(enabled = pin.isNotEmpty() && !checking, onClick = {
                checking = true
                scope.launch {
                    val r = withContext(Dispatchers.Default) { Keyring.verify(pin) { AppLock.eraseAll() } }
                    checking = false; pin = ""
                    if (r is Keyring.Result.Ok) onOk() else note = AppLock.describe(r)
                }
            }) { Text(if (checking) "Checking…" else "Confirm") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

/**
 * A full-screen picture viewer: swipe between pictures, pinch or double-tap to zoom, drag to look around.
 * [load] gives a picture for a page at a size; pictures are held in memory only.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PictureViewer(count: Int, start: Int, title: (Int) -> String, load: suspend (Int, Int) -> ImageBitmap?, onClose: () -> Unit) {
    val pager = rememberPagerState(initialPage = start.coerceIn(0, (count - 1).coerceAtLeast(0))) { count }
    var chrome by remember { mutableStateOf(true) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { page ->
                var bmp by remember(page) { mutableStateOf<ImageBitmap?>(null) }
                var failed by remember(page) { mutableStateOf(false) }
                LaunchedEffect(page) { bmp = load(page, 2048); failed = bmp == null }
                var scale by remember(page) { mutableFloatStateOf(1f) }
                var offset by remember(page) { mutableStateOf(Offset.Zero) }
                val state = rememberTransformableState { zoom, pan, _ ->
                    scale = (scale * zoom).coerceIn(1f, 6f)
                    offset = if (scale > 1f) offset + pan else Offset.Zero
                }
                Box(
                    Modifier.fillMaxSize()
                        .pointerInput(page) {
                            detectTapGestures(
                                onTap = { chrome = !chrome },
                                onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f },
                            )
                        }
                        .transformable(state, canPan = { scale > 1f }),
                    contentAlignment = Alignment.Center,
                ) {
                    val b = bmp
                    when {
                        b != null -> Image(
                            b, title(page), contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
                        )
                        failed -> Text("This picture couldn't be shown.", color = Color.White)
                        else -> CircularProgressIndicator(color = Color.White)
                    }
                }
            }
            if (chrome) Row(
                Modifier.fillMaxWidth().background(Color(0x99000000)).statusBarsPadding().padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.IconButton(onClick = onClose) { Icon(painterResource(R.drawable.ic_back), "Close", tint = Color.White) }
                Text(title(pager.currentPage), color = Color.White, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("${pager.currentPage + 1} / $count", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(end = 12.dp))
            }
        }
    }
}
