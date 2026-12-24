package uk.jj.grabpro

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.jj.grabpro.check.StrengthMeter
import uk.jj.grabpro.secure.BioKey
import uk.jj.grabpro.secure.Keyring

// ---------------- the lock screen ----------------

/** The lock screen: the Grab Pro mark, the PIN pad or a password box, and a fingerprint button when that is set up. */
@Composable
fun LockScreen() {
    val ctx = LocalContext.current
    val act = ctx as? FragmentActivity
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var waitUntil by remember { mutableLongStateOf(SystemClock.elapsedRealtime() + Keyring.guard.remaining()) }
    val bio = remember { Prefs.lockBio.value && BioKey.enrolled(ctx) && AppLock.strongBiometric(ctx) && !AppLock.presenceOn }
    val password = AppLock.isPassword
    val len = if (password) 1 else Prefs.lockLen.value.coerceIn(4, 12)
    val shake = remember { Animatable(0f) }
    var keyLost by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { if (bio && act != null && waitUntil <= SystemClock.elapsedRealtime()) AppLock.askBiometric(act, { note = it }) {} }
    BackHandler { (ctx as? android.app.Activity)?.moveTaskToBack(true) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(waitUntil) { while (SystemClock.elapsedRealtime() < waitUntil) { now = SystemClock.elapsedRealtime(); delay(500) }; now = SystemClock.elapsedRealtime() }
    val waiting = now < waitUntil

    fun tryPin(p: String, layerKey: ByteArray? = null) {
        if (p.length < len || checking) return
        // The fingerprint step: the phone releases the lock's extra key first, and only then is the PIN or password tried.
        if (layerKey == null && AppLock.presenceOn) {
            if (act == null) { note = "The fingerprint step can't run here. Open Grab Pro from its icon."; return }
            checking = true
            AppLock.askPresence(act, { k -> checking = false; tryPin(p, k) }, { msg, lost -> checking = false; pin = ""; note = msg ?: ""; keyLost = lost })
            return
        }
        checking = true
        scope.launch {
            val r = withContext(Dispatchers.Default) { try { AppLock.tryPin(p, layerKey) } finally { layerKey?.fill(0) } }
            checking = false; pin = ""
            note = AppLock.describe(r)
            when (r) {
                is Keyring.Result.Wrong -> {
                    if (r.waitMs > 0) waitUntil = SystemClock.elapsedRealtime() + r.waitMs
                    launch { for (x in listOf(18f, -14f, 10f, -6f, 0f)) shake.animateTo(x, tween(55)) }
                }
                is Keyring.Result.Wait -> waitUntil = SystemClock.elapsedRealtime() + r.waitMs
                else -> {}
            }
        }
    }

    val c = MaterialTheme.colorScheme
    Box(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2B0A13), Color(0xFF0A0A0D), Color(0xFF0A0A0D)))),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 28.dp)) {
            // On a short screen (sideways, split in two, large display size) everything is smaller, the pad goes beside
            // the dots where there's room, and the lot scrolls, so no key is ever out of reach.
            val short = maxHeight < 700.dp
            val beside = short && !password && maxWidth > maxHeight && maxWidth >= 480.dp
            val room = maxHeight

            val head: @Composable () -> Unit = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (!short) { Spacer(Modifier.height(56.dp)); LockMark() }
                    Spacer(Modifier.height(18.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Grab", color = Color.White, style = MaterialTheme.typography.headlineMedium)
                        Spacer(Modifier.width(8.dp)); ProBadge()
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (waiting) "Try again in ${uk.jj.grabpro.secure.Guard.describe(waitUntil - now)}" else "Enter your ${AppLock.word}",
                        color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(if (short) 14.dp else 26.dp))

                    if (password) {
                        OutlinedTextField(
                            value = pin, onValueChange = { if (!waiting) { pin = it; note = "" } }, singleLine = true, enabled = !waiting && !checking,
                            visualTransformation = PasswordVisualTransformation(), placeholder = { Text(AppLock.word.replaceFirstChar(Char::uppercase)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { if (pin.isNotEmpty()) tryPin(pin) }),
                            shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().offset(x = shake.value.dp),
                        )
                        Spacer(Modifier.height(16.dp))
                        PrimaryButton(if (checking) "Checking…" else "Unlock", Modifier.fillMaxWidth(), icon = R.drawable.ic_lock, enabled = pin.isNotEmpty() && !waiting && !checking) { tryPin(pin) }
                    } else {
                        Row(Modifier.offset(x = shake.value.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            repeat(len) { i ->
                                Box(
                                    Modifier.size(14.dp).clip(CircleShape)
                                        .background(if (i < pin.length) Brand.Gold else Color.Transparent)
                                        .border(1.5.dp, if (i < pin.length) Brand.Gold else Color.White.copy(alpha = 0.4f), CircleShape),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(if (short) 6.dp else 14.dp))
                    Box(Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                        if (checking) CircularProgressIndicator(Modifier.size(22.dp), color = Brand.Gold, strokeWidth = 2.dp)
                        else if (note.isNotEmpty()) Text(note, color = Color(0xFFFF8A9A), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                    }
                }
            }
            val foot: @Composable () -> Unit = {
                if (!password) PinPad(
                    enabled = !waiting && !checking, key = if (short) 58.dp else 72.dp,
                    fingerprint = if (bio && act != null) ({ AppLock.askBiometric(act, { note = it }) {} }) else null,
                    onDigit = { d -> if (pin.length < len) { pin += d; note = ""; if (pin.length == len) tryPin(pin) } },
                    onDelete = { pin = pin.dropLast(1) },
                ) else if (bio && act != null) {
                    SoftButton("Use fingerprint", icon = R.drawable.ic_lock, tint = Brand.Gold) { AppLock.askBiometric(act, { note = it }) {} }
                }
            }

            if (beside) Row(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = room), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { head() }
                Box(Modifier.weight(1f).padding(vertical = 8.dp), contentAlignment = Alignment.Center) { foot() }
            } else Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = room),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween,
            ) {
                head()
                Box(Modifier.padding(bottom = if (short) 12.dp else 28.dp)) { foot() }
            }
        }
    }

    if (keyLost) AlertDialog(
        onDismissRequest = { keyLost = false },
        title = { Text("The lock can't be opened") },
        text = { Text(AppLock.PRESENCE_LOST) },
        confirmButton = { TextButton(onClick = { keyLost = false; AppLock.eraseAll() }) { Text("Erase and start again") } },
        dismissButton = { TextButton(onClick = { keyLost = false }) { Text("Not now") } },
    )
}

/** The gold ring with a padlock: the vault's mark on the lock and setup screens. */
@Composable
private fun LockMark() {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(104.dp)) {
        Canvas(Modifier.size(104.dp)) {
            drawCircle(Brush.radialGradient(listOf(Color(0x55FF3B55), Color.Transparent)), radius = size.minDimension / 2)
            drawCircle(Brush.sweepGradient(Brand.goldSweep), radius = size.minDimension * 0.36f, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3.dp.toPx()))
        }
        Icon(painterResource(R.drawable.ic_lock), null, tint = Color.White, modifier = Modifier.size(34.dp))
    }
}

/** A big, round-keyed number pad. */
@Composable
private fun PinPad(enabled: Boolean, key: Dp, fingerprint: (() -> Unit)?, onDigit: (Char) -> Unit, onDelete: () -> Unit) {
    val rows = listOf("123", "456", "789")
    Column(verticalArrangement = Arrangement.spacedBy(if (key < 72.dp) 8.dp else 14.dp)) {
        rows.forEach { r ->
            Row(horizontalArrangement = Arrangement.spacedBy(26.dp)) { r.forEach { d -> Key(d.toString(), enabled, key) { onDigit(d) } } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(26.dp), verticalAlignment = Alignment.CenterVertically) {
            if (fingerprint != null) Key(null, enabled, key, icon = R.drawable.ic_lock, what = "Use fingerprint", onClick = fingerprint) else Spacer(Modifier.size(key))
            Key("0", enabled, key) { onDigit('0') }
            Key(null, enabled, key, icon = R.drawable.ic_back, what = "Delete", onClick = onDelete)
        }
    }
}

@Composable
private fun Key(label: String?, enabled: Boolean, size: Dp, icon: Int? = null, what: String? = null, onClick: () -> Unit) {
    Box(
        Modifier.size(size).clip(CircleShape).background(if (label != null) Color.White.copy(alpha = 0.08f) else Color.Transparent)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (label != null) Text(label, color = Color.White.copy(alpha = if (enabled) 1f else 0.35f), fontSize = 28.sp, fontFamily = Manrope, fontWeight = FontWeight.SemiBold)
        else if (icon != null) Icon(painterResource(icon), what, tint = Color.White.copy(alpha = if (enabled) 0.85f else 0.3f), modifier = Modifier.size(24.dp))
    }
}

// ---------------- setting up or changing the lock ----------------

/**
 * Sets up the app lock (or changes the PIN or password): choose a PIN or a password, see how long it would hold
 * against someone who has the phone or a copy of its files, type it again, then optionally add a fingerprint.
 */
@Composable
fun LockSetup(changing: Boolean, onDone: (String?) -> Unit) {
    val ctx = LocalContext.current
    val act = ctx as? FragmentActivity
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf(if (changing) AppLock.isPassword else false) }
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var confirming by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf<StrengthMeter.Reading?>(null) }
    var askBio by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { StrengthMeter.preload(ctx) }
    LaunchedEffect(first) {
        val s = first
        reading = if (s.isEmpty()) null else withContext(Dispatchers.Default) { delay(150); StrengthMeter.read(ctx, s) }
    }
    val valid = if (password) first.length >= 6 else first.length in 4..12 && first.all(Char::isDigit)

    Dialog(onDismissRequest = { if (!busy) onDone(null) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (changing) "Change your ${AppLock.word}" else "Lock Grab Pro", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    if (!busy) RoundIcon(R.drawable.ic_close, "Close") { onDone(null) }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Your ${if (password) "password" else "PIN"} becomes the key to the vault. It is never stored: Grab Pro can't tell you what it is, " +
                        "and nobody can open the vault without it. Write it down somewhere safe.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(18.dp))
                if (!confirming) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("PIN", !password) { password = false; first = ""; error = "" }
                    Pill("Password", password) { password = true; first = ""; error = "" }
                }
                Spacer(Modifier.height(14.dp))
                if (!confirming) {
                    OutlinedTextField(
                        value = first, onValueChange = { v -> first = if (password) v.take(128) else v.filter(Char::isDigit).take(12); error = "" },
                        label = { Text(if (password) "New password (6 or more characters)" else "New PIN (4 to 12 digits)") },
                        singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.NumberPassword, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { if (valid) confirming = true }),
                        shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
                    )
                    reading?.let { StrengthBox(it) }
                    Spacer(Modifier.height(18.dp))
                    PrimaryButton("Next", Modifier.fillMaxWidth(), enabled = valid) { confirming = true }
                } else {
                    OutlinedTextField(
                        value = second, onValueChange = { v -> second = if (password) v.take(128) else v.filter(Char::isDigit).take(12); error = "" },
                        label = { Text("Type it again") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(18.dp))
                    PrimaryButton(if (busy) "Securing…" else if (changing) "Change it" else "Turn the lock on", Modifier.fillMaxWidth(), icon = R.drawable.ic_lock, enabled = second.isNotEmpty() && !busy) {
                        if (second != first) { error = "They don't match. Try again."; second = ""; return@PrimaryButton }
                        busy = true
                        scope.launch {
                            val ok = withContext(Dispatchers.Default) {
                                try { if (changing) AppLock.changePin(first, password) else AppLock.turnOn(first, password); true } catch (e: Exception) { false }
                            }
                            busy = false
                            if (!ok) { error = "That didn't work. Close other apps and try again."; return@launch }
                            if (!changing && act != null && AppLock.strongBiometric(ctx)) askBio = true
                            else onDone(if (changing) "Your ${AppLock.word} has been changed" else "The app lock is on")
                        }
                    }
                    TextButton(onClick = { confirming = false; second = "" }, enabled = !busy) { Text("Back") }
                }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
                if (busy) Text(
                    "Making the key. This takes a second on purpose: it's what makes guessing slow.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp),
                )
            }
        }
    }

    if (askBio && act != null) AlertDialog(
        onDismissRequest = { askBio = false; onDone("The app lock is on") },
        icon = { Icon(painterResource(R.drawable.ic_lock), null) },
        title = { Text("Unlock with your fingerprint too?") },
        text = { Text("Your fingerprint opens Grab Pro without typing. Your ${AppLock.word} still works, and is needed if the phone's fingerprints change.") },
        confirmButton = { TextButton(onClick = { askBio = false; AppLock.enrolBiometric(act) { ok -> onDone(if (ok) "The app lock is on, with fingerprint unlock" else "The app lock is on") } }) { Text("Use fingerprint") } },
        dismissButton = { TextButton(onClick = { askBio = false; onDone("The app lock is on") }) { Text("Not now") } },
    )
}

/** The strength meter: a bar, a word, and how long it would hold in two situations (as in Password Checker). */
@Composable
private fun StrengthBox(r: StrengthMeter.Reading) {
    val colour = Color(StrengthMeter.colour(r.score))
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                Box(Modifier.fillMaxWidth(r.fraction.coerceIn(0.04f, 1f)).height(6.dp).clip(RoundedCornerShape(3.dp)).background(colour))
            }
            Spacer(Modifier.width(10.dp))
            Text(r.label, color = colour, style = MaterialTheme.typography.labelLarge)
        }
        Spacer(Modifier.height(8.dp))
        Text("Someone with your phone: ${r.onPhone}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("A copy of the files on a fast computer: ${r.copiedFile}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (r.advice.isNotBlank()) Text(r.advice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
}

// ---------------- the first-run offer ----------------

/** Shown once, after the opening: offers the app lock and vault, optional. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LockOffer(onSetUp: () -> Unit, onLater: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onLater, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            LockMark()
            Spacer(Modifier.height(10.dp))
            Text("Keep Grab Pro private?", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                "Lock Grab Pro with a PIN or password and get an encrypted vault for anything you download. Your downloads keep going while it's locked.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(14.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OfferLine(R.drawable.ic_lock, "Locks when you leave, and on a schedule you choose")
                OfferLine(R.drawable.ic_shield, "Vault files are encrypted with a key only your PIN opens")
                OfferLine(R.drawable.ic_eye_off, "Hidden from screenshots and the recent apps list")
            }
            Spacer(Modifier.height(18.dp))
            PrimaryButton("Set up the lock", Modifier.fillMaxWidth(), icon = R.drawable.ic_lock, onClick = onSetUp)
            TextButton(onClick = onLater) { Text("Not now. It's in Settings any time.") }
        }
    }
}

@Composable
private fun OfferLine(icon: Int, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconTile(icon, Brand.Gold, size = 34.dp, iconSize = 18.dp)
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
