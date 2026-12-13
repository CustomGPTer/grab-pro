package uk.jj.grabpro

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/** "3 hours ago", "just now", "never". */
fun agoText(at: Long, now: Long = System.currentTimeMillis()): String {
    if (at <= 0) return "never"
    val m = (now - at) / 60_000
    return when {
        m < 1 -> "just now"
        m < 60 -> "$m min ago"
        m < 48 * 60 -> "${m / 60} h ago"
        else -> "${m / (24 * 60)} days ago"
    }
}

/** Subscriptions: followed channels and playlists, and when they are checked. Opened from Downloads. */
@Composable
fun SubsScreen(onClose: () -> Unit, message: (String) -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        SubsScreenBody(onClose, message)
    }
}

@Composable
internal fun SubsScreenBody(onClose: () -> Unit = {}, message: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val subs by Subs.list.collectAsStateWithLifecycle()
    val checking by Subs.checking.collectAsStateWithLifecycle()
    val every by Prefs.subsEvery.flow.collectAsStateWithLifecycle()
    val wifi by Prefs.subsWifi.flow.collectAsStateWithLifecycle()
    val charging by Prefs.subsCharging.flow.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Sub?>(null) }
    val pro = LocalPro.current

    fun reschedule() = Subs.schedule(ctx)

    run {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    RoundIcon(R.drawable.ic_back, "Back", onClick = onClose)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text("Subscriptions", style = MaterialTheme.typography.titleLarge)
                        Text(
                            if (subs.isEmpty()) "New videos, downloaded for you" else "Following ${subs.size}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    PrimaryButton("Add", icon = R.drawable.ic_add) { adding = true }
                }
                LazyColumn(
                    Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (subs.isEmpty()) item {
                        EmptyState(
                            "Follow a channel or playlist",
                            "Paste its link with Add, or open a playlist link and tap Subscribe. Only videos added after you subscribe are downloaded.",
                            icon = R.drawable.ic_subs, action = "Add a subscription", onAction = { adding = true },
                        )
                    }
                    items(subs, key = { it.id }) { s -> SubCard(s, checking, onCheck = {
                        Subs.checkNow(ctx, s.id) { n -> message(if (n == 0) "Nothing new from ${s.title}" else "$n new from ${s.title}, downloading") }
                    }, onPause = { Subs.setPaused(ctx, s.id, !s.paused) }, onRemove = { removing = s }) }

                    if (subs.isNotEmpty()) {
                        item {
                            SoftButton(if (checking) "Checking…" else "Check all now", Modifier.fillMaxWidth(), icon = R.drawable.ic_refresh, enabled = !checking) {
                                Subs.checkNow(ctx) { n -> message(if (n == 0) "Nothing new" else "$n new video${if (n == 1) "" else "s"}, downloading") }
                            }
                        }
                        item {
                            ProCard(Modifier.fillMaxWidth()) {
                                Text("When to check", style = MaterialTheme.typography.titleSmall)
                                Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Subs.EVERY_HOURS.forEachIndexed { i, h -> Pill(if (h == 24) "Daily" else "Every $h h", every == i) { Prefs.subsEvery.value = i; reschedule() } }
                                }
                                SwitchLine(R.drawable.ic_wifi, "Only on Wi-Fi", "Doesn't use your mobile data.", wifi) { Prefs.subsWifi.value = it; reschedule() }
                                SwitchLine(R.drawable.ic_battery, "Only while charging", "Saves your battery. Overnight on the charger is ideal.", charging) { Prefs.subsCharging.value = it; reschedule() }
                                Text(
                                    "Android picks the exact moment to save battery, so a check can come a little late. Up to ${Subs.PER_CHECK} new videos are fetched from each subscription per check, using your download rules.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (adding) AddSubDialog(onClose = { adding = false }, message = message)

    removing?.let { s ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Unsubscribe from ${s.title}?") },
            text = { Text("Nothing more will be downloaded from it. Videos already downloaded stay.") },
            confirmButton = { TextButton(onClick = { Subs.remove(ctx, s.id); removing = null }) { Text("Unsubscribe") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SwitchLine(icon: Int, title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onChange(!on) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTile(icon, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, size = 34.dp, iconSize = 18.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = on, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary))
    }
}

@Composable
private fun SubCard(s: Sub, checking: Boolean, onCheck: () -> Unit, onPause: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val pro = LocalPro.current
    ProCard(Modifier.fillMaxWidth(), padding = PaddingValues(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (s.paused) Brush.linearGradient(listOf(Color(0xFF3A3A40), Color(0xFF26262B))) else Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, pro.gold))),
                contentAlignment = Alignment.Center,
            ) {
                Text(s.title.trim().take(1).uppercase().ifBlank { "S" }, color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(s.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(
                        hostOf(s.url)?.removePrefix("www.")?.removePrefix("m."),
                        s.quality,
                        if (s.private) "Private" else null,
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
                Text(
                    when {
                        s.paused -> "Paused"
                        s.error != null -> "Last check didn't work: ${s.error}"
                        else -> "Checked ${agoText(s.lastCheck)}" + (if (s.got > 0) " · ${s.got} downloaded" else "")
                    },
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (s.error != null && !s.paused) pro.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (checking) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Box {
                IconButton(onClick = { menu = true }) { Icon(painterResource(R.drawable.ic_more), "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Check now") }, enabled = !checking && !s.paused, onClick = { menu = false; onCheck() })
                    DropdownMenuItem(text = { Text(if (s.paused) "Resume" else "Pause") }, onClick = { menu = false; onPause() })
                    DropdownMenuItem(text = { Text("Unsubscribe") }, onClick = { menu = false; onRemove() })
                }
            }
        }
    }
}

/** Paste a channel or playlist link, choose quality, subscribe. */
@Composable
private fun AddSubDialog(onClose: () -> Unit, message: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var quality by remember { mutableIntStateOf(0) }
    var private by remember { mutableStateOf(Prefs.privateByDefault.value) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        icon = { Icon(painterResource(R.drawable.ic_subs), null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Add a subscription") },
        text = {
            Column {
                OutlinedTextField(
                    value = link, onValueChange = { link = it.trim(); error = null }, singleLine = true, enabled = !busy,
                    label = { Text("Channel or playlist link") }, modifier = Modifier.fillMaxWidth(),
                )
                Text("Save as", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Yt.batchChoices.forEachIndexed { i, c -> Pill(c.label, quality == i) { quality = i } }
                }
                Row(Modifier.fillMaxWidth().clickable { private = !private }, verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(checked = private, onCheckedChange = null)
                    Text("Save privately", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
                }
                if (busy) Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp))
                    Text("Reading the list", style = MaterialTheme.typography.bodySmall)
                }
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && link.startsWith("http"), onClick = {
                if (Subs.has(link)) { error = "You already follow that."; return@TextButton }
                busy = true
                scope.launch {
                    try {
                        when (val found = Yt.lookup(ctx, Source(Subs.feedUrl(link)), Subs.LOOK)) {
                            is Lookup.Playlist -> {
                                val s = Subs.add(ctx, link, found, Yt.batchChoices[quality], private, fromFeed = true)
                                message("Following ${s.title}. New videos will download by themselves.")
                                onClose()
                            }
                            is Lookup.Video -> error = "That's a single video. Paste the link of a channel or playlist."
                        }
                    } catch (e: Exception) {
                        error = e.message ?: "That link couldn't be read."
                    } finally { busy = false }
                }
            }) { Text("Subscribe") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Cancel") } },
    )
}
