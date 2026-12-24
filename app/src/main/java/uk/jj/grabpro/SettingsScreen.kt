package uk.jj.grabpro

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

/**
 * Everything that can be personalised, grouped into cards. Each change takes effect straight away and is remembered.
 *
 * @param onClearBrowserData wipes the browser's cookies, logins, cache and site data.
 * @param onThemeChanged     applies a new light/dark choice.
 * @param message            shows a short confirmation at the bottom of the screen.
 */
@Composable
fun SettingsScreen(padding: PaddingValues, onClearBrowserData: () -> Unit, onThemeChanged: () -> Unit, message: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmClear by remember { mutableStateOf(false) }
    var updating by remember { mutableStateOf(false) }
    var filtersBusy by remember { mutableStateOf(false) }
    var update by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var engineVersion by remember { mutableStateOf(Yt.version(ctx)) }
    var pickingWindow by remember { mutableStateOf(false) }
    val parallel by Prefs.parallel.flow.collectAsStateWithLifecycle()
    val startPage by Prefs.startPage.flow.collectAsStateWithLifecycle()
    val engine by Prefs.searchEngine.flow.collectAsStateWithLifecycle()
    val colour by Prefs.buttonColour.flow.collectAsStateWithLifecycle()
    val theme by Prefs.theme.flow.collectAsStateWithLifecycle()
    val turbo by Prefs.turbo.flow.collectAsStateWithLifecycle()
    val limit by Prefs.speedLimit.flow.collectAsStateWithLifecycle()
    val template by Prefs.nameTemplate.flow.collectAsStateWithLifecycle()
    val folder by Prefs.customFolder.flow.collectAsStateWithLifecycle()
    val windowOn by Prefs.windowOn.flow.collectAsStateWithLifecycle()
    val wStart by Prefs.windowStart.flow.collectAsStateWithLifecycle()
    val wEnd by Prefs.windowEnd.flow.collectAsStateWithLifecycle()
    val strict by Prefs.strict.flow.collectAsStateWithLifecycle()
    val channel by Prefs.engineChannel.flow.collectAsStateWithLifecycle()
    val privateDns by Net.privateDns.collectAsStateWithLifecycle()
    val hosts by AdBlock.count.collectAsStateWithLifecycle()
    val listDate by AdBlock.listDate.collectAsStateWithLifecycle()
    var backup by remember { mutableStateOf(Prefs.engineBackup) }
    val subSize by Prefs.subtitleSize.flow.collectAsStateWithLifecycle()
    val sponsor by Prefs.sponsorSkip.flow.collectAsStateWithLifecycle()
    val subs by Subs.list.collectAsStateWithLifecycle()
    var showSubs by remember { mutableStateOf(false) }
    var backupAsk by remember { mutableStateOf<android.net.Uri?>(null) }
    var restoreAsk by remember { mutableStateOf<android.net.Uri?>(null) }
    val makeBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri -> if (uri != null) backupAsk = uri }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) restoreAsk = uri }

    // "Save to": the phone's folder picker. Grab Pro keeps permission to that one folder only.
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                Prefs.customFolder.value = uri.toString()
                message("New downloads go to the folder you picked")
            } catch (_: Exception) { message("That folder can't be used. Pick another.") }
        }
    }

    LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 40.dp)) {
        item {
            Text("Settings", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(start = 6.dp, top = 20.dp, bottom = 12.dp))
            // The Pro card.
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF3A0D18), Color(0xFF120709))))
                    .padding(20.dp),
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_download), null, tint = Color.White, modifier = Modifier.size(26.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Grab", style = MaterialTheme.typography.titleLarge, color = Color.White)
                        Spacer(Modifier.width(6.dp))
                        ProBadge()
                        Spacer(Modifier.weight(1f))
                        Text("v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.6f))
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Every feature on. Free, with no adverts, no accounts and no tracking.",
                        style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.8f),
                    )
                }
            }
        }

        item { Group("Downloads") {
            Pick(R.drawable.ic_download, "Downloads at once", "More at once finishes a queue sooner, but a site is more likely to slow you down.", listOf("1", "2", "3"), parallel - 1) { Prefs.parallel.value = it + 1 }
            Pick(R.drawable.ic_bolt, "Faster downloads", "Fetches each file in several parts at once. Auto uses 8 parts; Maximum uses 16, which some sites slow down.", listOf("Auto", "Maximum", "Off"), turbo) { Prefs.turbo.value = it }
            Pick(R.drawable.ic_speed, "Speed limit", "Leaves room on your connection for other things.", Prefs.SPEED_LIMITS.map { if (it == 0) "None" else "$it MB/s" }, limit) { Prefs.speedLimit.value = it }
            Toggle(R.drawable.ic_tune, "Ask for quality every time", "Off: every download takes the best quality without asking.", Prefs.askQuality)
            Toggle(R.drawable.ic_lock, "Signed-in downloads", "Uses your login from the Browser for that site, so videos behind a sign-in download too. Your login never leaves the phone.", Prefs.useLogin)
            Toggle(R.drawable.ic_info, "Warn about duplicates", "Asks first if you've already downloaded the same thing in the same quality.", Prefs.duplicateWarn)
            Toggle(R.drawable.ic_movie, "Subtitles in the video", "When a site provides subtitles they are saved inside the MP4, to switch on or off in the player.", Prefs.subtitles)
            Toggle(R.drawable.ic_audio, "Cover art and tags on sound", "Sound files get the video's picture as album art, with title and artist filled in.", Prefs.coverArt)
            Toggle(R.drawable.ic_paste, "Offer links I've copied", "If you copied a link in another app, Grab Pro offers to download it when opened.", Prefs.offerCopied)
            Toggle(R.drawable.ic_skip, "Cut out sponsor segments", "Removes the paid-promotion parts of YouTube videos after downloading, using times the SponsorBlock community marks. Only a short, scrambled part of the video's ID is sent to SponsorBlock.", Prefs.sponsorSkip)
            Toggle(R.drawable.ic_skip, "Also cut self-promotion and reminders", "Plugs for the maker's own merchandise and \"like and subscribe\" reminders.", Prefs.sponsorWide, enabled = sponsor)
        } }

        item { Group("Download rules") {
            Toggle(R.drawable.ic_wifi, "Wi-Fi only", "Downloads wait while the phone is on mobile data, and start by themselves when Wi-Fi is back.", Prefs.wifiOnly)
            Toggle(R.drawable.ic_battery, "Only while charging", "Downloads wait until the phone is plugged in.", Prefs.chargingOnly)
            Toggle(
                R.drawable.ic_schedule, "Only between set times",
                if (windowOn) "From %02d:00 to %02d:00. Tap to change the times.".format(wStart, wEnd) else "For example overnight, when your connection is quiet.",
                Prefs.windowOn, onRowClick = { pickingWindow = true },
            )
            Toggle(R.drawable.ic_vpn, "Pause if the VPN drops", "Stops downloads the moment your VPN disconnects and carries on when it's back.", Prefs.vpnPause)
        } }

        item { Group("Saving") {
            Pick(
                R.drawable.ic_edit, "File names", "Example: " + Library.templateName("Holiday clip", "example.com", template) + ".mp4",
                listOf("Title", "Title - site", "Date title", "Site - title"), template,
            ) { Prefs.nameTemplate.value = it }
            Toggle(R.drawable.ic_sort, "Sort into folders by site", "Each site gets its own folder inside Grab Pro's.", Prefs.sortBySite)
            Action(
                R.drawable.ic_folder_open, "Save to",
                if (folder.isBlank()) "Grab Pro folders in Movies, Music, Pictures and Download"
                else "Your folder: ${Uri.parse(folder).lastPathSegment?.substringAfterLast(':') ?: "chosen folder"}",
                if (folder.isBlank()) "Choose" else "Reset",
            ) {
                if (folder.isBlank()) pickFolder.launch(null)
                else {
                    runCatching { ctx.contentResolver.releasePersistableUriPermission(Uri.parse(folder), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
                    Prefs.customFolder.value = ""
                    message("Back to Grab Pro's own folders")
                }
            }
            Toggle(R.drawable.ic_private, "Save privately by default", "Ticks 'Save privately' for you. Private files stay inside Grab Pro, hidden from Gallery, and are deleted if Grab Pro is uninstalled.", Prefs.privateByDefault)
        } }

        item { SecurityGroup(message) }

        item { Group("Subscriptions") {
            Action(R.drawable.ic_subs, "Followed channels and playlists",
                if (subs.isEmpty()) "None yet. Follow one and its new videos download by themselves."
                else "${subs.size} followed. Checked ${Subs.EVERY_HOURS.getOrElse(Prefs.subsEvery.value) { 6 }.let { if (it == 24) "daily" else "every $it hours" }}" +
                    (if (Prefs.subsWifi.value && Prefs.subsCharging.value) " on Wi-Fi while charging." else "."),
                "Open") { showSubs = true }
        } }

        item { Group("Backup") {
            Action(R.drawable.ic_backup, "Make a backup", "Saves your settings, shortcuts, history, subscriptions and collections in one file, locked with a password you choose. The vault and your downloads aren't included.", "Back up") {
                makeBackup.launch(Backup.fileName())
            }
            Action(R.drawable.ic_restore, "Restore a backup", "Puts a backup back, on this phone or a new one.", "Restore") {
                pickBackup.launch(arrayOf("*/*"))
            }
        } }

        item { Group("Player") {
            Pick(R.drawable.ic_movie, "Subtitle size", "How big subtitles appear in Grab Pro's player.", listOf("Small", "Normal", "Large", "Huge"), subSize) { Prefs.subtitleSize.value = it }
            Toggle(R.drawable.ic_tune, "Dark box behind subtitles", "Easier to read over bright pictures.", Prefs.subtitleBox)
            Toggle(R.drawable.ic_audio, "Keep playing the sound when you leave", "Off: leaving a playing video shrinks it into a small window instead.", Prefs.bgAudio)
        } }

        item { Group("Privacy") {
            Toggle(R.drawable.ic_vpn, "Warn when there's no VPN", "A gentle reminder on the Downloads screen and before a download.", Prefs.vpnWarn)
            Toggle(R.drawable.ic_shield, "Strict privacy", "The protections below, on every site. Any one site can be relaxed from its shield in the address bar.", Prefs.strict)
            Toggle(R.drawable.ic_lock, "HTTPS only", "Opens the secure version of every site, and asks before opening one that has none.", Prefs.httpsOnly, enabled = strict)
            Toggle(R.drawable.ic_eye_off, "Block other sites' cookies", "Stops advertisers following you from site to site.", Prefs.blockThirdPartyCookies, enabled = strict)
            Toggle(R.drawable.ic_desktop, "Fingerprint guard", "Hides details of your phone that sites use to recognise you without cookies, and asks them not to sell your data.", Prefs.fingerprint, enabled = strict)
            Action(
                R.drawable.ic_lock, "Encrypted DNS",
                if (privateDns) "On: Android's Private DNS is encrypting your look-ups." else "Off. Android's Private DNS encrypts the site names your phone looks up, for every app. Grab Pro can't switch it on itself.",
                "Open",
            ) { runCatching { ctx.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        } }

        item { Group("Browser") {
            Pick(R.drawable.ic_home, "Opens on", "What the Browser shows when Grab Pro starts.", listOf("Home page", "Search page", "Last tabs"), startPage) { Prefs.startPage.value = it }
            Pick(R.drawable.ic_search, "Search with", "Used when you type words instead of an address.", Browser.ENGINES.map { it.first }, engine) { Prefs.searchEngine.value = it }
            Toggle(R.drawable.ic_shield, "Block ads and trackers", "Master switch. The shield in the address bar still switches it off for one site.", Prefs.adBlock)
            Toggle(R.drawable.ic_eye_off, "Hide empty advert boxes", "Tidies the gaps adverts leave behind. Switch off if a site looks wrong.", Prefs.cosmetic)
            Toggle(
                R.drawable.ic_refresh, "Update blocking lists daily",
                "${NumberFormat.getIntegerInstance().format(hosts)} advert and tracker sites from EasyList, EasyPrivacy and StevenBlack (lists: $listDate).",
                Prefs.filtersAuto,
            )
            Action(R.drawable.ic_refresh, "Update blocking lists now", "Fetches the newest lists from Grab Pro's GitHub page.", if (filtersBusy) "Updating" else "Update", enabled = !filtersBusy) {
                filtersBusy = true
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { AdBlock.refresh(ctx) }.getOrElse { "Couldn't reach GitHub. Try again later." } }
                    filtersBusy = false
                    message(r)
                }
            }
            Toggle(R.drawable.ic_play, "Skip YouTube adverts", "Covers, mutes and skips adverts inside YouTube's player. Switch off if YouTube objects.", Prefs.skipYouTubeAds)
            Toggle(R.drawable.ic_bolt, "Stop YouTube adverts loading", "Faster: the advert is never lined up, so the video starts straight away. Switch off if videos stop playing; adverts are then skipped instead.", Prefs.pruneYouTubeAds)
            Action(R.drawable.ic_history, "Clear history", "Removes the list of pages you have visited.", "Clear") { Places.clearHistory(); message("History cleared") }
            Action(R.drawable.ic_delete, "Clear browser data", "Removes cookies, logins, saved site data and cache.", "Clear") { confirmClear = true }
        } }

        item { Group("Download button") {
            Pick(R.drawable.ic_palette, "Colour when a video is found", "The button is grey until then. Press and hold it for everything on the page.", listOf("Red", "Green", "Gold"), colour) { Prefs.buttonColour.value = it }
            Action(R.drawable.ic_download, "Position", "Drag the button anywhere on the page. This puts it back in the corner.", "Reset") { Prefs.resetButton(); message("Button moved back to the corner") }
        } }

        item { Group("Appearance") {
            Pick(R.drawable.ic_palette, "Light or dark", "Web pages follow the same choice.", listOf("Follow phone", "Dark", "Light"), theme) {
                Prefs.theme.value = it
                onThemeChanged()
            }
        } }

        item { Group("Download engine") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconTile(R.drawable.ic_movie, MaterialTheme.colorScheme.primary, size = 36.dp, iconSize = 19.dp)
                Spacer(Modifier.width(14.dp))
                Label(
                    "YouTube: NewPipe Extractor ${Np.VERSION}",
                    "Reads YouTube videos first. If it can't, yt-dlp below takes over by itself. Updated with each Grab Pro release.",
                    Modifier.weight(1f),
                )
            }
            val checked = Prefs.lastEngineCheck
            Action(
                R.drawable.ic_code, "yt-dlp $engineVersion",
                "Checked ${if (checked == 0L) "not yet" else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(checked))}. " +
                    "A new engine that won't start is put back automatically.",
                if (updating) "Updating" else "Update now", enabled = !updating,
            ) {
                updating = true
                scope.launch {
                    val result = Yt.updateNow(ctx)
                    engineVersion = Yt.version(ctx)
                    backup = Prefs.engineBackup
                    updating = false
                    message(result)
                }
            }
            Toggle(R.drawable.ic_refresh, "Update automatically", "Checks once a day. Sites change often; the newest engine keeps downloads working.", Prefs.engineAuto)
            Pick(R.drawable.ic_tune, "Updates from", "Stable is tested. Newest daily fixes broken sites sooner but is less tested.", listOf("Stable", "Newest daily"), channel) { Prefs.engineChannel.value = it }
            if (backup.isNotBlank()) Action(R.drawable.ic_history, "Go back to the previous engine", "If downloads broke after the last update. Kept: $backup", "Go back", enabled = !updating) {
                updating = true
                scope.launch {
                    val r = Yt.rollbackNow(ctx)
                    engineVersion = Yt.version(ctx)
                    backup = Prefs.engineBackup
                    updating = false
                    message(r)
                }
            }
        } }

        item { Group("Help") {
            Action(R.drawable.ic_help, "Show the walkthrough", "The five quick screens shown when Grab Pro was first opened.", "Show") { Tips.walkthrough.value = true }
            Action(R.drawable.ic_sparkle, "Show the tips again", "Brings back the one-off tips you dismissed with Got it.", "Reset") { Tips.reset(); message("Tips will show again") }
        } }

        item { Group("About") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Grab Pro ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    Text(TorusLinks.DEVELOPER, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(
                "No ads, no analytics, no accounts. Grab Pro only talks to the sites you visit, download from or subscribe to, to GitHub once a day " +
                    "for its download engine and blocking lists, to torusapps.com once a day for its YouTube advert rules and when you tap " +
                    "Check for updates, and to SponsorBlock only if you turn on sponsor cutting.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            val newer = update?.takeIf { isNewerVersion(it, BuildConfig.VERSION_NAME) }
            Action(
                R.drawable.ic_sparkle,
                if (newer != null) "Update available" else "Check for updates",
                when {
                    checking -> "Checking torusapps.com…"
                    newer != null -> "Grab Pro $newer is ready to download from torusapps.com."
                    update != null -> "You have the latest version (${BuildConfig.VERSION_NAME})."
                    else -> "Looks at torusapps.com only when you tap."
                },
                if (newer != null) "Open" else "Check",
                enabled = !checking,
            ) {
                if (newer != null) openLink(ctx, TorusLinks.PAGE)
                else {
                    checking = true
                    scope.launch {
                        val v = TorusLinks.latestVersion()
                        checking = false
                        if (v == null) message("Couldn't reach torusapps.com. Try again later.")
                        update = v
                    }
                }
            }
            Action(R.drawable.ic_globe, "Website", TorusLinks.PAGE.removePrefix("https://"), "Open") { openLink(ctx, TorusLinks.PAGE) }
            Action(R.drawable.ic_sparkle, "More apps", "Jonathan Jackson's other apps on torusapps.com", "Open") { openLink(ctx, TorusLinks.HOME) }
            Action(R.drawable.ic_lock, "Privacy policy", TorusLinks.PRIVACY.removePrefix("https://"), "Open") { openLink(ctx, TorusLinks.PRIVACY) }
            Action(R.drawable.ic_mail, "Email", TorusLinks.EMAIL, "Write") { openLink(ctx, "mailto:" + TorusLinks.EMAIL) }
            Action(R.drawable.ic_code, "Source code", "github.com/CustomGPTer/grab-pro (GPL-3.0)", "Open") { openLink(ctx, "https://github.com/CustomGPTer/grab-pro") }
        } }
    }
    if (showSubs) SubsScreen(onClose = { showSubs = false }, message = message)
    backupAsk?.let { u -> BackupDialog(u, making = true) { backupAsk = null; if (it.isNotEmpty()) message(it) } }
    restoreAsk?.let { u -> BackupDialog(u, making = false) { restoreAsk = null; if (it.isNotEmpty()) message(it) } }

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Clear browser data?") },
        text = { Text("Removes all cookies, logins, saved site data and cache from Grab Pro's browser. Downloaded files, shortcuts and the download list are not touched.") },
        confirmButton = {
            TextButton(onClick = {
                confirmClear = false
                onClearBrowserData()
                message("Browser data cleared")
            }) { Text("Clear") }
        },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
    )

    if (pickingWindow) WindowDialog(wStart, wEnd, onDismiss = { pickingWindow = false }) { a, b ->
        Prefs.windowStart.value = a
        Prefs.windowEnd.value = b
        Prefs.windowOn.value = true
        pickingWindow = false
        Downloads.kick(ctx)
    }
}

/** Asks for the backup password, then writes or reads the file. */
@Composable
private fun BackupDialog(uri: android.net.Uri, making: Boolean, onDone: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pw by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // Stopping here leaves the empty file Android made when its place was picked: take it away again, if it is empty.
    fun cancel() {
        if (making) kotlin.concurrent.thread {
            try {
                val size = ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L } ?: -1L
                if (size == 0L) android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, uri)
            } catch (_: Exception) { }
        }
        onDone("")
    }
    val ok = if (making) pw.length >= Backup.MIN_PASSWORD && pw == again else pw.isNotEmpty()
    AlertDialog(
        onDismissRequest = { if (!busy) cancel() },
        icon = { Icon(painterResource(if (making) R.drawable.ic_backup else R.drawable.ic_restore), null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(if (making) "Lock the backup" else "Open the backup") },
        text = {
            Column {
                Text(
                    if (making) "Choose a password of at least ${Backup.MIN_PASSWORD} characters. You'll need it to restore. Nobody can recover it for you."
                    else "Type the password the backup was made with. Your current settings, shortcuts, history and collections are replaced.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                androidx.compose.material3.OutlinedTextField(
                    value = pw, onValueChange = { pw = it; error = null }, singleLine = true, enabled = !busy, label = { Text("Password") },
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                )
                if (making) androidx.compose.material3.OutlinedTextField(
                    value = again, onValueChange = { again = it; error = null }, singleLine = true, enabled = !busy, label = { Text("Same again") },
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
                    isError = again.isNotEmpty() && again != pw,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                if (busy) ProgressLine(-1f, Modifier.fillMaxWidth().padding(top = 14.dp))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }
            }
        },
        confirmButton = {
            TextButton(enabled = ok && !busy, onClick = {
                busy = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        try {
                            if (making) {
                                val bytes = Backup.seal(Backup.gather(), pw)
                                ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw java.io.IOException("The file couldn't be written.")
                                Result.success("Backup saved. Keep the password somewhere safe.")
                            } else {
                                val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw java.io.IOException("The file couldn't be read.")
                                if (bytes.size > 64 * 1024 * 1024) throw Backup.NotABackup()
                                val o = Backup.open(bytes, pw)
                                Result.success(withContext(Dispatchers.Main) { Backup.restore(ctx, o) })
                            }
                        } catch (e: Exception) { Result.failure(e) }
                    }
                    busy = false
                    result.onSuccess { onDone(it) }.onFailure { error = it.message ?: "That didn't work." }
                }
            }) { Text(if (making) "Save" else "Restore") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { cancel() }) { Text("Cancel") } },
    )
}

/** App lock and vault settings. */
@Composable
private fun SecurityGroup(message: (String) -> Unit) {
    val ctx = LocalContext.current
    val act = ctx as? androidx.fragment.app.FragmentActivity
    val lockOn by Prefs.lockOn.flow.collectAsStateWithLifecycle()
    val bio by Prefs.lockBio.flow.collectAsStateWithLifecycle()
    val after by Prefs.lockAfter.flow.collectAsStateWithLifecycle()
    var presence by remember(lockOn) { mutableStateOf(AppLock.presenceOn) }
    var erase by remember(lockOn) { mutableStateOf(try { uk.jj.grabpro.secure.Keyring.guard.eraseEnabled } catch (_: Throwable) { false }) }
    var confirmOff by remember { mutableStateOf(false) }
    var confirmErase by remember { mutableStateOf(false) }
    Group("App lock and vault") {
        if (!lockOn) {
            Action(R.drawable.ic_lock, "App lock", "Off. Lock Grab Pro with a PIN or password and get an encrypted vault. Downloads keep going while it's locked.", "Turn on") { AppLock.setup.value = 1 }
            return@Group
        }
        Action(R.drawable.ic_lock, "App lock", "On, with a ${AppLock.word}. ${if (uk.jj.grabpro.secure.Keyring.chipBound) "Sealed by this phone's security chip." else "This phone's security chip couldn't be used, so the lock relies on your ${AppLock.word} alone. A long password is strongly advised."}", "Turn off") { confirmOff = true }
        Action(R.drawable.ic_edit, "Change ${AppLock.word}", "Switch between a PIN and a password too. The vault keeps its files.", "Change") { AppLock.setup.value = 2 }
        Action(R.drawable.ic_lock, "Lock now", "Locks Grab Pro straight away. Downloads carry on.", "Lock") { AppLock.lock() }
        Pick(R.drawable.ic_schedule, "Lock after you leave", "How long Grab Pro stays open after you switch away.", listOf("At once", "30 seconds", "1 minute", "5 minutes"), after) { Prefs.lockAfter.value = it }
        if (!presence && AppLock.strongBiometric(ctx)) SwitchRow(R.drawable.ic_lock, "Fingerprint unlock", "Opens Grab Pro without typing. Your ${AppLock.word} still works.", bio) { on ->
            if (on && act != null) AppLock.enrolBiometric(act) { ok -> message(if (ok) "Fingerprint unlock is on" else "Fingerprint unlock wasn't turned on") }
            else { uk.jj.grabpro.secure.BioKey.disable(ctx); Prefs.lockBio.value = false }
        }
        SwitchRow(R.drawable.ic_shield, "Fingerprint step", "The phone checks it's you (fingerprint or its screen lock) before your ${AppLock.word} is even tried. Strongest protection.", presence) { on ->
            if (on && act != null) AppLock.turnOnPresence(act) { err -> presence = AppLock.presenceOn; message(err ?: "The fingerprint step is on") }
            else if (!on) { if (AppLock.turnOffPresence()) { presence = false; message("The fingerprint step is off") } }
        }
        SwitchRow(R.drawable.ic_delete, "Erase after 10 wrong tries", "Wipes the vault and private files if someone keeps guessing. Each wrong try already makes them wait longer.", erase) { on ->
            if (on) confirmErase = true else { uk.jj.grabpro.secure.Keyring.guard.setErase(false); erase = false }
        }
        Toggle(R.drawable.ic_download, "Seal downloads into the vault", "Finished downloads go straight into the vault instead of a folder, even while Grab Pro is locked. Off: you seal files yourself from Files.", Prefs.autoSeal)
        Toggle(R.drawable.ic_eye_off, "Hide from screenshots and recent apps", "Grab Pro shows as a blank card in recent apps and can't be screenshotted.", Prefs.hideRecents)
    }
    if (confirmOff) AlertDialog(
        onDismissRequest = { confirmOff = false },
        title = { Text("Turn the app lock off?") },
        text = { Text("Grab Pro will open without a ${AppLock.word}. The vault must be empty first, because its key goes with the lock.") },
        confirmButton = { TextButton(onClick = { confirmOff = false; message(if (AppLock.turnOff()) "The app lock is off" else "Empty the vault first: move or delete what's in it in Files, Vault.") }) { Text("Turn off") } },
        dismissButton = { TextButton(onClick = { confirmOff = false }) { Text("Cancel") } },
    )
    if (confirmErase) AlertDialog(
        onDismissRequest = { confirmErase = false },
        title = { Text("Erase after 10 wrong tries?") },
        text = { Text("After 10 wrong ${AppLock.word}s in a row, Grab Pro erases the vault, private files and history, and turns the lock off. There is no undo, so only turn this on if you're sure you'll remember your ${AppLock.word}.") },
        confirmButton = { TextButton(onClick = { confirmErase = false; uk.jj.grabpro.secure.Keyring.guard.setErase(true); erase = true }) { Text("Turn on") } },
        dismissButton = { TextButton(onClick = { confirmErase = false }) { Text("Cancel") } },
    )
}

/** An on/off row whose state isn't a plain setting. */
@Composable
private fun SwitchRow(icon: Int, title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTile(icon, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, size = 36.dp, iconSize = 19.dp)
        Spacer(Modifier.width(14.dp))
        Label(title, detail, Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked = on, onCheckedChange = { onChange(it) }, colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary))
    }
}

/** Pick the hours of the download window. */
@Composable
private fun WindowDialog(start: Int, end: Int, onDismiss: () -> Unit, onSet: (Int, Int) -> Unit) {
    var a by remember { mutableStateOf(start) }
    var b by remember { mutableStateOf(end) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_schedule), null) },
        title = { Text("Download only between") },
        text = {
            Column {
                Text("From", style = MaterialTheme.typography.labelLarge)
                HourRow(a) { a = it }
                Spacer(Modifier.height(10.dp))
                Text("To", style = MaterialTheme.typography.labelLarge)
                HourRow(b) { b = it }
                Spacer(Modifier.height(8.dp))
                Text("Downloads wait outside these hours and start by themselves when the time comes.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(enabled = a != b, onClick = { onSet(a, b) }) { Text("Set") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun HourRow(value: Int, onPick: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (h in 0 until 24) Pill("%02d:00".format(h), value == h) { onPick(h) }
    }
}

/** A titled card holding a group of settings. */
@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    SectionTitle(title, Modifier.padding(start = 0.dp))
    ProCard(Modifier.fillMaxWidth(), padding = PaddingValues(vertical = 6.dp), content = content)
}

@Composable
private fun Label(title: String, detail: String, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.4f))
        if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.5f))
    }
}

/** An on/off setting. Tapping the row flips it (or does [onRowClick] instead, for settings with more to choose). */
@Composable
private fun Toggle(icon: Int, title: String, detail: String, pref: Prefs.Bool, enabled: Boolean = true, onRowClick: (() -> Unit)? = null) {
    val on by pref.flow.collectAsStateWithLifecycle()
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { if (onRowClick != null) onRowClick() else pref.value = !on }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTile(icon, if (on && enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, size = 36.dp, iconSize = 19.dp)
        Spacer(Modifier.width(14.dp))
        Label(title, detail, Modifier.weight(1f).padding(end = 12.dp), enabled)
        Switch(
            checked = on, enabled = enabled, onCheckedChange = { pref.value = it },
            colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary),
        )
    }
}

/** A pick-one setting shown as a row of pills. */
@Composable
private fun Pick(icon: Int, title: String, detail: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(icon, MaterialTheme.colorScheme.primary, size = 36.dp, iconSize = 19.dp)
            Spacer(Modifier.width(14.dp))
            Label(title, detail, Modifier.weight(1f))
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 50.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEachIndexed { i, label -> Pill(label, selected == i) { onSelect(i) } }
        }
    }
}

/** A setting that is a one-off action, with a button. */
@Composable
private fun Action(icon: Int, title: String, detail: String, button: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTile(icon, MaterialTheme.colorScheme.onSurfaceVariant, size = 36.dp, iconSize = 19.dp)
        Spacer(Modifier.width(14.dp))
        Label(title, detail, Modifier.weight(1f).padding(end = 12.dp))
        SoftButton(button, enabled = enabled, onClick = onClick)
    }
}

/** True when [latest] is a higher version than [current] (2.2.10 > 2.2.9). */
internal fun isNewerVersion(latest: String, current: String): Boolean {
    val a = latest.split('.').map { it.toIntOrNull() ?: 0 }
    val b = current.split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
        if (x != y) return x > y
    }
    return false
}

private fun openLink(ctx: android.content.Context, url: String) {
    val i = if (url.startsWith("mailto:")) Intent(Intent.ACTION_SENDTO, Uri.parse(url))
    else Intent(Intent.ACTION_VIEW, Uri.parse(url))
    runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

