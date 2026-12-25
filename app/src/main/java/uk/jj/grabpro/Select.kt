package uk.jj.grabpro

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * What is ticked in a list, for deleting several things at once. A long press ticks the first one; from then on a tap
 * ticks or unticks, until nothing is ticked. The list says what it is showing ([show]), so nothing out of sight is ever
 * counted, picked by "Select all" or deleted.
 */
@Stable
class Selection {
    var keys by mutableStateOf(emptySet<String>()); private set

    /** What the list shows now: each row's key, and its size where that means something. */
    private var shown by mutableStateOf(emptyMap<String, Long>())

    /** Delete was tapped: the list asks before doing it. */
    var asking by mutableStateOf(false)

    val on: Boolean get() = keys.isNotEmpty()
    val everything: Boolean get() = on && shown.keys.all { it in keys }
    val bytes: Long get() = keys.sumOf { shown[it] ?: 0L }

    operator fun contains(key: String) = key in keys

    fun toggle(key: String) { keys = if (key in keys) keys - key else keys + key }

    /** Ticks everything the list shows, or clears the lot when it is all ticked already. */
    fun all() { if (everything) clear() else keys = shown.keys.toSet() }

    fun clear() { keys = emptySet(); asking = false }

    /** The list changed: anything no longer in it is no longer ticked. */
    fun show(rows: Map<String, Long>) {
        shown = rows
        if (keys.any { it !in rows }) keys = keys.filter { it in rows }.toSet()
        if (!on) asking = false
    }
}

/**
 * Makes a row one that a long press ticks. While choosing, a tap ticks or unticks it; otherwise a tap does [onOpen]
 * (rows that open nothing leave taps alone).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.pickable(sel: Selection, key: String, shape: Shape, onOpen: (() -> Unit)? = null): Modifier {
    val haptic = LocalHapticFeedback.current
    val open by rememberUpdatedState(onOpen)
    val hold = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); sel.toggle(key) }
    if (!sel.on && onOpen == null) return clip(shape)
        .pointerInput(sel, key) { detectTapGestures(onLongPress = { hold() }) }
        .semantics(mergeDescendants = true) { onLongClick("Select") { hold(); true } }
    return clip(shape).combinedClickable(
        role = if (sel.on) Role.Checkbox else null,
        onLongClickLabel = if (sel.on) null else "Select",
        onLongClick = hold,
        onClick = { if (sel.on) sel.toggle(key) else open?.invoke() },
    ).then(if (sel.on) Modifier.semantics { toggleableState = ToggleableState(key in sel) } else Modifier)
}

/** A row's colour, washed with red while it is ticked. */
@Composable
fun pickedColor(picked: Boolean): Color {
    val c = MaterialTheme.colorScheme
    return if (picked) c.primary.copy(alpha = 0.14f).compositeOver(c.surfaceContainer) else c.surfaceContainer
}

@Composable
fun pickedEdge(picked: Boolean): Color = if (picked) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f) else LocalPro.current.hairline

/** The round tick on a row while choosing: filled when ticked. [onPicture] keeps the empty one visible over a picture. */
@Composable
fun Tick(on: Boolean, modifier: Modifier = Modifier, onPicture: Boolean = false) {
    val c = MaterialTheme.colorScheme
    Box(
        modifier.size(24.dp).clip(CircleShape)
            .background(if (on) c.primary else if (onPicture) Color(0x73000000) else Color.Transparent)
            .border(2.dp, if (onPicture) Color.White else if (on) c.primary else c.onSurfaceVariant, CircleShape),
        contentAlignment = Alignment.Center,
    ) { if (on) Icon(painterResource(R.drawable.ic_check), null, tint = c.onPrimary, modifier = Modifier.size(16.dp)) }
}

/** Takes the place of a screen's heading while choosing: how many are ticked, Select all and Delete. */
@Composable
fun SelectBar(sel: Selection, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundIcon(R.drawable.ic_close, "Stop selecting") { sel.clear() }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text("${sel.keys.size} selected", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sel.bytes > 0) Text(humanSize(sel.bytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        Pill(if (sel.everything) "Select none" else "Select all", false) { sel.all() }
        Spacer(Modifier.width(8.dp))
        RoundIcon(R.drawable.ic_delete, "Delete selected", tint = Color.White, background = MaterialTheme.colorScheme.primary) { sel.asking = true }
    }
}

/** Asks before ticked files are deleted. */
@Composable
fun DeleteFilesDialog(title: String, text: String, onDismiss: () -> Unit, onDelete: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { TextButton(onClick = onDelete) { Text("Delete") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
)

/**
 * Asks before ticked downloads leave the list. Their saved files stay unless the box is ticked; ones in the vault are
 * only ever deleted from the vault itself.
 */
@Composable
fun DeleteDownloadsDialog(picked: List<Task>, missing: Set<String>, onDismiss: () -> Unit, onDelete: (files: Boolean) -> Unit) {
    val n = picked.size
    // A failed one can still carry on from what it has, until it is taken off the list.
    val unfinished = picked.count { it.open || it.status == Status.FAILED }
    val saved = picked.filter { it.savedFile && it.id !in missing }
    val sealed = picked.count { it.status == Status.DONE && it.outputUri?.startsWith("vault:") == true && it.id !in missing }
    var files by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (n == 1) "Delete this download?" else "Delete $n downloads?") },
        text = {
            Column {
                Text(if (n == 1) "It will be taken off this list." else "They will be taken off this list.")
                if (unfinished > 0) Text(
                    if (n == 1) "It hasn't finished, so what it has so far will go." else "$unfinished ${if (unfinished == 1) "hasn't" else "haven't"} finished. What ${if (unfinished == 1) "it has" else "they have"} so far will go.",
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (sealed > 0) Text(
                    if (sealed == 1) "The file in the vault stays there. Delete it from Files, Vault." else "The $sealed files in the vault stay there. Delete them from Files, Vault.",
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (saved.isNotEmpty()) Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(12.dp)).toggleable(files, role = Role.Checkbox) { files = it }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = files, onCheckedChange = null)
                    Text(if (saved.size == 1) "Also delete the saved file from this phone" else "Also delete the ${saved.size} saved files from this phone", modifier = Modifier.padding(start = 12.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDelete(files) }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
