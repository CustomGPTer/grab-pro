package uk.jj.grabpro

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.NumberFormat

private val TILE_COLOURS = listOf(
    listOf(Color(0xFF4F8DFF), Color(0xFF2A5BD7)), listOf(Color(0xFFFF5A8A), Color(0xFFD02768)),
    listOf(Color(0xFF34D399), Color(0xFF0E9F6E)), listOf(Color(0xFFFF8A4C), Color(0xFFE0531C)),
    listOf(Color(0xFFB57BFF), Color(0xFF7C3AED)), listOf(Color(0xFF2DD4BF), Color(0xFF0F8F80)),
    listOf(Color(0xFFF5C35B), Color(0xFFC88A12)), listOf(Color(0xFF7DA2FF), Color(0xFF4B5FD6)),
)

/**
 * Grab Pro's own start page: a hero with the search box, quick actions, your shortcut tiles (the bookmarks)
 * and recently visited pages. In a private tab the recent list is not shown and nothing is added to it.
 */
@Composable
fun HomeScreen(private: Boolean, onOpen: (String) -> Unit, onPaste: (String) -> Unit, onNewPrivate: () -> Unit, onHistory: () -> Unit) {
    val bookmarks by Places.bookmarks.collectAsStateWithLifecycle()
    val history by Places.history.collectAsStateWithLifecycle()
    val blocking by AdBlock.count.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Place?>(null) }
    var pasting by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val c = MaterialTheme.colorScheme
    val pro = LocalPro.current

    LazyColumn(Modifier.fillMaxSize().background(c.background), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            // Hero: a deep red wash fading into the page, the word mark and the search box.
            Box(
                Modifier.fillMaxWidth().background(
                    Brush.verticalGradient(
                        if (private) listOf(Color(0xFF2A1F45), c.background) else listOf(pro.heroTop, pro.heroBottom)
                    )
                ).padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 12.dp),
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        WordMark(size = 30)
                        Spacer(Modifier.weight(1f))
                        if (private) Row(
                            Modifier.clip(RoundedCornerShape(50)).background(Color(0x339F86FF)).padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(painterResource(R.drawable.ic_private), null, tint = Color(0xFFD9CCFF), modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Private", style = MaterialTheme.typography.labelMedium, color = Color(0xFFD9CCFF))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (private) "Nothing is added to history here, and logins made here are wiped when the tab closes."
                        else "Browse, find the video, tap the red button. Every size, every format, no adverts.",
                        style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(18.dp))
                    Row(
                        Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(50)).background(c.surfaceContainerHighest)
                            .border(1.dp, pro.hairline, RoundedCornerShape(50)).padding(start = 18.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(painterResource(R.drawable.ic_search), null, tint = c.onSurfaceVariant, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(12.dp))
                        BasicTextField(
                            value = query, onValueChange = { query = it }, singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface),
                            cursorBrush = SolidColor(c.primary),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { focus.clearFocus(); if (query.isNotBlank()) onOpen(query) }),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                Box { if (query.isEmpty()) Text("Search or enter address", style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant); inner() }
                            },
                        )
                        if (query.isNotBlank()) Box(
                            Modifier.size(42.dp).clip(CircleShape).background(Brand.redGradient).clickable { focus.clearFocus(); onOpen(query) },
                            contentAlignment = Alignment.Center,
                        ) { Icon(painterResource(R.drawable.ic_forward), "Go", tint = Color.White, modifier = Modifier.size(20.dp)) }
                    }
                }
            }
        }

        if (!private) item {
            TipCard(
                Tips.HOME, "How to grab a video",
                "Open any site with a video and tap the red Download button. Press and hold it to see every video, picture and file on the page.",
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp), icon = R.drawable.ic_download,
            )
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickAction(R.drawable.ic_paste, "Paste link", c.primary, Modifier.weight(1f)) { pasting = true }
                if (!private) QuickAction(R.drawable.ic_private, "Private tab", Color(0xFF9F86FF), Modifier.weight(1f), onNewPrivate)
                QuickAction(R.drawable.ic_history, "History", pro.gold, Modifier.weight(1f), onHistory)
            }
        }

        item { SectionTitle("Shortcuts") }
        // Four tiles to a row; the last tile adds a new one.
        val tiles: List<Place?> = bookmarks + listOf(null)
        items(tiles.chunked(4)) { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
                row.forEach { place ->
                    Box(Modifier.weight(1f)) {
                        if (place == null) Tile("Add", null, onClick = { adding = true }, onLongClick = {})
                        else Tile(place.title, place, onClick = { onOpen(place.url) }, onLongClick = { removing = place })
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }

        if (!private && history.isNotEmpty()) {
            item {
                SectionTitle("Recent") {
                    TextButton(onClick = { Places.clearHistory() }) { Text("Clear") }
                }
            }
            items(history.take(8), key = { it.url }) { place ->
                Row(
                    Modifier.fillMaxWidth().clickable { onOpen(place.url) }.padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Letter(place.title, place.url, 36)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(place.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(hostOf(place.url)?.removePrefix("www.") ?: place.url, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
        }

        item {
            Row(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_shield), null, tint = pro.success, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    if (blocking > 0) "${NumberFormat.getIntegerInstance().format(blocking)} advert and tracker sites blocked" else "Advert and tracker blocking on",
                    style = MaterialTheme.typography.labelMedium, color = c.onSurfaceVariant, textAlign = TextAlign.Center,
                )
            }
        }
    }

    if (adding) AddShortcutDialog(onDismiss = { adding = false }) { title, url ->
        Places.addBookmark(title, Browser.normalise(url))
        adding = false
    }

    removing?.let { place ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove shortcut?") },
            text = { Text(place.title) },
            confirmButton = { TextButton(onClick = { Places.removeBookmark(place.url); removing = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }

    if (pasting) PasteDialog(onDismiss = { pasting = false }) { pasting = false; onPaste(it) }
}

@Composable
private fun QuickAction(icon: Int, label: String, tint: Color, modifier: Modifier, onClick: () -> Unit) {
    ProCard(modifier, onClick = onClick, padding = PaddingValues(vertical = 14.dp, horizontal = 8.dp), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            IconTile(icon, tint, size = 38.dp, iconSize = 20.dp)
            Spacer(Modifier.height(8.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/** A rounded square in the site's colour with its first letter. No site logos are fetched. */
@Composable
private fun Letter(title: String, url: String, size: Int) {
    val colours = TILE_COLOURS[(baseDomain(hostOf(url)).hashCode() and 0x7fffffff) % TILE_COLOURS.size]
    Box(Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.3f).dp)).background(Brush.linearGradient(colours)), contentAlignment = Alignment.Center) {
        Text(title.trim().take(1).uppercase(), color = Color.White, fontSize = (size * 0.44f).sp, fontWeight = FontWeight.ExtraBold, fontFamily = Manrope)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(label: String, place: Place?, onClick: () -> Unit, onLongClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(vertical = 10.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (place == null) Box(
            Modifier.size(54.dp).clip(RoundedCornerShape(17.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .border(1.dp, LocalPro.current.hairline, RoundedCornerShape(17.dp)),
            contentAlignment = Alignment.Center,
        ) { Icon(painterResource(R.drawable.ic_add), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        else Letter(label, place.url, 54)
        Spacer(Modifier.height(7.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
private fun AddShortcutDialog(onDismiss: () -> Unit, onAdd: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a shortcut") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    value = address, onValueChange = { address = it }, singleLine = true, label = { Text("Address") },
                    placeholder = { Text("example.com") }, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = address.contains('.'), onClick = { onAdd(name.trim(), address.trim()) }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Download from a link: filled in from the clipboard if it holds one. */
@Composable
fun PasteDialog(onDismiss: () -> Unit, onSubmit: (String) -> Unit) {
    val clip = LocalClipboardManager.current
    var text by remember {
        val fromClip = clip.getText()?.text?.let { MainActivity.URL_RE.find(it)?.value } ?: ""
        mutableStateOf(fromClip)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_link), null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Download from a link") },
        text = {
            Column {
                Text("Any page with a video or sound on it, or a direct link to any file.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true,
                    placeholder = { Text("https://…") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = text.trim().startsWith("http"), onClick = { onSubmit(text.trim()) }) { Text("Fetch") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
