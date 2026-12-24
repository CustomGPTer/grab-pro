package uk.jj.grabpro

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import androidx.compose.foundation.verticalScroll

/** One thing on a page that can be saved. [stream] is set for video and sound caught playing. */
data class FoundItem(val url: String, val label: String?, val kind: Kind, val detail: String, val stream: Stream? = null)

/** Everything "Found on this page" lists. */
data class Found(val page: String, val title: String, val media: List<FoundItem>, val images: List<FoundItem>, val files: List<FoundItem>)

/**
 * Found on this page: the videos and sound the page has played, its pictures and its file links, to tick and
 * download together. A video opens the usual quality sheet; pictures and files go straight into the queue.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FoundSheet(
    found: Found,
    privateSession: Boolean,
    userAgent: String,
    onDismiss: () -> Unit,
    onVideo: (FoundItem) -> Unit,
    onQueued: (Int) -> Unit,
) {
    val ctx = LocalContext.current
    val c = MaterialTheme.colorScheme
    var section by remember { mutableIntStateOf(if (found.media.isNotEmpty()) 0 else if (found.images.isNotEmpty()) 1 else 2) }
    val imageTicks = remember(found) { found.images.map { false }.toMutableStateList() }
    val fileTicks = remember(found) { found.files.map { false }.toMutableStateList() }

    fun queue(items: List<FoundItem>) {
        val site = baseDomain(hostOf(found.page)).ifBlank { null }
        DownloadStore.add(items.map { it ->
            Task(
                id = UUID.randomUUID().toString(), url = it.url,
                title = it.label?.let { l -> safeName(l) } ?: FileFetcher.chooseName(it.url, null, null),
                kind = it.kind, referer = found.page, userAgent = userAgent, pageUrl = found.page,
                privateSession = privateSession, privateFile = Prefs.privateByDefault.value, site = site,
            )
        })
        Downloads.kick(ctx)
        onQueued(items.size)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = c.surfaceContainerLow) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState())) {
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Found on this page", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.width(8.dp))
                ProBadge(small = true)
            }
            Text(
                found.title.ifBlank { hostOf(found.page) ?: found.page }, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
            )
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Video & sound ${found.media.size}", section == 0, icon = R.drawable.ic_movie) { section = 0 }
                Pill("Pictures ${found.images.size}", section == 1, icon = R.drawable.ic_image) { section = 1 }
                Pill("Files ${found.files.size}", section == 2, icon = R.drawable.ic_file) { section = 2 }
            }

            when (section) {
                0 -> if (found.media.isEmpty()) Hint("Nothing playing has been seen on this page yet. Start the video playing, then look again. The red button also works for most sites without this.")
                else LazyColumn(Modifier.heightIn(max = 440.dp)) {
                    itemsIndexed(found.media) { i, item ->
                        ListRow(
                            "${if (item.detail == "Audio file") "Sound" else "Video"} ${i + 1} · ${item.detail}",
                            item.url, icon = if (item.detail == "Audio file") R.drawable.ic_audio else R.drawable.ic_movie,
                            onClick = { onVideo(item) },
                        ) { Icon(painterResource(R.drawable.ic_forward), null, tint = c.onSurfaceVariant, modifier = Modifier.size(18.dp)) }
                    }
                }

                1 -> if (found.images.isEmpty()) Hint("No pictures big enough to be worth saving. Scroll the page so more of it loads, then look again.")
                else {
                    SelectAllRow(imageTicks.count { it }, found.images.size) { all -> for (i in imageTicks.indices) imageTicks[i] = all }
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(104.dp), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.heightIn(max = 400.dp),
                    ) {
                        itemsIndexed(found.images) { i, item ->
                            Thumb(item, imageTicks[i], found.page, userAgent, privateSession) { imageTicks[i] = !imageTicks[i] }
                        }
                    }
                    Footer(imageTicks.count { it }, "picture") { queue(found.images.filterIndexed { i, _ -> imageTicks[i] }) }
                }

                else -> if (found.files.isEmpty()) Hint("No links to files (documents, archives, apps, music) on this page.")
                else {
                    SelectAllRow(fileTicks.count { it }, found.files.size) { all -> for (i in fileTicks.indices) fileTicks[i] = all }
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        itemsIndexed(found.files) { i, item ->
                            Row(
                                Modifier.fillMaxWidth().clickable { fileTicks[i] = !fileTicks[i] }.padding(horizontal = 12.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(fileTicks[i], null, colors = CheckboxDefaults.colors(checkedColor = c.primary))
                                Spacer(Modifier.width(8.dp))
                                Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(c.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                                    Text(item.detail.ifBlank { "FILE" }, style = MaterialTheme.typography.labelSmall, color = c.primary, maxLines = 1)
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(item.label ?: FileFetcher.chooseName(item.url, null, null), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(item.url, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    Footer(fileTicks.count { it }, "file") { queue(found.files.filterIndexed { i, _ -> fileTicks[i] }) }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun Hint(text: String) = Text(
    text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
)

@Composable
private fun SelectAllRow(ticked: Int, total: Int, onAll: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (ticked == 0) "Tap to choose" else "$ticked of $total chosen", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        TextButton(onClick = { onAll(ticked < total) }) { Text(if (ticked < total) "Select all" else "Select none") }
    }
}

@Composable
private fun Footer(count: Int, noun: String, onGo: () -> Unit) {
    PrimaryButton(
        if (count == 0) "Choose ${noun}s to download" else "Download $count $noun${if (count == 1) "" else "s"}",
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), icon = R.drawable.ic_download, enabled = count > 0, onClick = onGo,
    )
}

@Composable
private fun Thumb(item: FoundItem, ticked: Boolean, page: String, userAgent: String, privateSession: Boolean, onTap: () -> Unit) {
    var bmp by remember(item.url) { mutableStateOf(Thumbs.cached(item.url)) }
    LaunchedEffect(item.url) {
        if (bmp == null) bmp = withContext(Dispatchers.IO) { Thumbs.load(item.url, page, userAgent, privateSession) }
    }
    val c = MaterialTheme.colorScheme
    Box(
        Modifier.aspectRatio(1f).clip(RoundedCornerShape(14.dp)).background(c.surfaceContainerHigh)
            .border(if (ticked) 3.dp else 1.dp, if (ticked) c.primary else LocalPro.current.hairline, RoundedCornerShape(14.dp))
            .clickable(onClick = onTap),
    ) {
        val b = bmp
        if (b != null) Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Icon(painterResource(R.drawable.ic_image), null, tint = c.onSurfaceVariant, modifier = Modifier.align(Alignment.Center))
        Box(
            Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp).clip(CircleShape)
                .background(if (ticked) c.primary else Color(0x66000000)).border(1.5.dp, Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) { if (ticked) Icon(painterResource(R.drawable.ic_check), null, tint = Color.White, modifier = Modifier.size(14.dp)) }
        Text(
            item.detail, style = MaterialTheme.typography.labelSmall, color = Color.White,
            modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).clip(RoundedCornerShape(6.dp)).background(Color(0x99000000)).padding(horizontal = 5.dp, vertical = 1.dp),
        )
    }
}

/** Small previews of a page's pictures, fetched like the page fetches them and kept in memory only. */
object Thumbs {
    private val cache = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    fun cached(url: String): ImageBitmap? = cache.get(url)

    fun load(url: String, referer: String, userAgent: String, privateSession: Boolean): ImageBitmap? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000
        c.setRequestProperty("User-Agent", userAgent)
        c.setRequestProperty("Referer", referer)
        Cookies.get(privateSession, url)?.let { c.setRequestProperty("Cookie", it) }
        val bytes = try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 240 && bounds.outHeight / (sample * 2) >= 240) sample *= 2
        val bmp: Bitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        bmp?.asImageBitmap()?.also { cache.put(url, it) }
    } catch (_: Exception) { null }
}
