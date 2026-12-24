package uk.jj.grabpro

import android.Manifest
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.textclassifier.TextClassifier
import androidx.fragment.app.FragmentActivity
import android.view.WindowManager
import androidx.lifecycle.lifecycleScope
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : FragmentActivity() {

    private lateinit var tabs: Tabs
    /** The screen a notification asked to open. */
    private val requestedTab = MutableStateFlow<Int?>(null)
    /** The Quick Settings tile, a widget or a shortcut asked to download the copied link. */
    private var pasteRequested = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Browser.wipePrivateData()          // anything private tabs left behind if Grab Pro was closed abruptly

        tabs = Tabs(this)
        val pref = Prefs.startPage.value
        tabs.restore(
            remembered = savedInstanceState != null || pref == Prefs.START_LAST,
            start = if (pref == Prefs.START_GOOGLE) Browser.searchHome() else null,
        )

        // A shared link is acted on once, not again each time Android rebuilds the screen.
        if (savedInstanceState == null) handleIntent(intent)

        // With the lock on: no screenshots, and a blank card in the recent-apps list.
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(Prefs.lockOn.flow, Prefs.hideRecents.flow) { on, hide -> on && hide }.collect { secure ->
                if (secure) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }

        // Animated opening on a cold start from the launcher (not for shared links).
        val firstStart = savedInstanceState == null && !openingOff && intent?.action == Intent.ACTION_MAIN
        setContent {
            var opening by rememberSaveable { mutableStateOf(firstStart) }
            val locked by AppLock.locked.collectAsStateWithLifecycle()
            val setup by AppLock.setup.collectAsStateWithLifecycle()
            var offer by rememberSaveable { mutableStateOf(!Prefs.lockOffered.value && !Prefs.lockOn.value) }
            // The walkthrough: once, the first time Grab Pro is opened from the launcher, and again from Settings › Help.
            var help by rememberSaveable { mutableStateOf(!Prefs.helpSeen.value && intent?.action == Intent.ACTION_MAIN) }
            val helpAgain by Tips.walkthrough.collectAsStateWithLifecycle()
            // Remembers which screen was open while the lock screen takes its place.
            val place = rememberSaveableStateHolder()
            GrabProTheme {
                Box(Modifier.fillMaxSize()) {
                    // While locked, nothing of the app is drawn: only the lock screen.
                    if (locked) LockScreen()
                    else place.SaveableStateProvider("app") { GrabProApp(
                        tabs = tabs,
                        requestedTab = requestedTab,
                        onThemeChanged = {
                            // Rebuild the screen so the window and the web pages pick the new light/dark choice up at once.
                            App.applyTheme(this@MainActivity)
                            recreate()
                        },
                    ) }
                    if (opening) OpeningScreen(onFinished = { opening = false })
                    else if ((help || helpAgain) && !locked) HelpWalkthrough(onDone = { help = false; Tips.walkthrough.value = false; Prefs.helpSeen.value = true })
                    else if (offer && !locked) LockOffer(
                        onSetUp = { offer = false; Prefs.lockOffered.value = true; AppLock.setup.value = 1 },
                        onLater = { offer = false; Prefs.lockOffered.value = true },
                    )
                    if (setup != 0 && !locked) LockSetup(changing = setup == 2) { msg ->
                        AppLock.setup.value = 0
                        if (msg != null) AppLock.notes.value = msg
                    }
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The phone switched between light and dark without the screen being rebuilt: re-read the theme.
        theme.applyStyle(R.style.Theme_GrabPro, true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        tabs.wake()
        Yt.checkDaily(applicationContext)
        AdBlock.checkDaily(applicationContext)
        YouTubeAds.checkDaily(applicationContext)
        // Carry on with anything that was queued or interrupted last time.
        if (DownloadStore.tasks.value.any { it.status == Status.QUEUED }) Downloads.kick(this)
    }

    override fun onStop() {
        tabs.pauseAll()
        tabs.save()
        super.onStop()
    }

    override fun onDestroy() {
        tabs.save()
        tabs.destroyAll()
        super.onDestroy()
    }

    // The clipboard can only be looked at while Grab Pro has the screen.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && pasteRequested) { pasteRequested = false; pasteFromClipboard(); return }
        if (hasFocus && Prefs.offerCopied.value) checkClipboard()
    }

    /** The tile, widget or shortcut: download the copied link straight away, or ask for one if none was copied. */
    private fun pasteFromClipboard() {
        val url = try {
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard?.primaryClipDescription?.timestamp?.let { Prefs.lastClipStamp = it }
            clipboard?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.let(::linkIn)
        } catch (_: Exception) { null }
        if (url != null) DownloadStore.incomingUrl.value = url else DownloadStore.pasteAsk.value = true
    }

    /**
     * If a link was copied in another app since Grab Pro last looked, offer to download it.
     * The clipboard's description is checked first, so Android's "pasted from clipboard" notice
     * only appears when there is a fresh entry that looks like a web address.
     */
    private fun checkClipboard() {
        try {
            val clipboard = getSystemService(ClipboardManager::class.java) ?: return
            val d = clipboard.primaryClipDescription ?: return
            if (d.label?.toString() == OWN_CLIP) return                                   // something Grab Pro copied itself
            if (!d.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) && !d.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)) return
            val stamp = d.timestamp
            if (stamp == 0L || stamp == Prefs.lastClipStamp) return           // already seen
            Prefs.lastClipStamp = stamp
            if (Build.VERSION.SDK_INT >= 31 && d.classificationStatus == ClipDescription.CLASSIFICATION_COMPLETE &&
                d.getConfidenceScore(TextClassifier.TYPE_URL) < 0.5f) return   // Android says it is not a web address
            val text = clipboard.primaryClip?.getItemAt(0)?.text?.toString() ?: return
            val url = linkIn(text) ?: return
            DownloadStore.copiedUrl.value = url
        } catch (_: Exception) { /* clipboard not readable right now */ }
    }

    /**
     * Things handed to Grab Pro by other apps:
     *  - Share > Grab Pro with a link (or text holding one): offered for download.
     *  - Share > Grab Pro with files (videos, sound, pictures, anything): offered for import.
     *  - Selected text > Grab Pro: a link is offered for download; other words are searched for.
     *  - A notification opening the Downloads screen.
     */
    private fun handleIntent(intent: Intent?) {
        intent ?: return
        // Opened from the recent apps list: Android hands over the last request again, which has been dealt with.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        when (intent.getStringExtra(EXTRA_TAB)) {
            "downloads" -> requestedTab.value = TAB_DOWNLOADS
            "files" -> requestedTab.value = TAB_FILES
        }
        when (intent.action) {
            QuickWays.ACTION_PASTE -> {
                pasteRequested = true
                requestedTab.value = TAB_DOWNLOADS
                if (hasWindowFocus()) { pasteRequested = false; pasteFromClipboard() }
            }
            QuickWays.ACTION_PRIVATE -> {
                // Never leave a normal tab showing as if it were the private one asked for.
                if (tabs.open(null, private = true) == null) AppLock.notes.value = "A private tab couldn't be opened: it needs a newer Android System WebView, or the tab limit is reached"
                requestedTab.value = TAB_BROWSER
            }
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                val url = linkIn(text)
                if (url != null) { DownloadStore.incomingUrl.value = url; return }
                val stream = streamOf(intent)
                if (stream != null) DownloadStore.incomingFiles.value = listOf(stream)
                else AppLock.notes.value = "There was no link or file in what you shared"
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                if (!list.isNullOrEmpty()) DownloadStore.incomingFiles.value = list.take(50)
            }
            Intent.ACTION_PROCESS_TEXT -> {
                val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.trim() ?: return
                val url = linkIn(text)
                if (url != null) DownloadStore.incomingUrl.value = url
                else if (text.isNotBlank()) { tabs.current.load(text); requestedTab.value = TAB_BROWSER }
            }
        }
    }

    private fun streamOf(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)

    companion object {
        @JvmStatic var openingOff = false
        const val EXTRA_TAB = "tab"
    }
}

const val TAB_BROWSER = 0
const val TAB_DOWNLOADS = 1
const val TAB_FILES = 2
const val TAB_SETTINGS = 3

private data class Dest(val label: String, val icon: Int)

private val DESTS = listOf(
    Dest("Browser", R.drawable.ic_globe),
    Dest("Downloads", R.drawable.ic_download),
    Dest("Files", R.drawable.ic_folder),
    Dest("Settings", R.drawable.ic_settings),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GrabProApp(tabs: Tabs, requestedTab: MutableStateFlow<Int?>, onThemeChanged: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var tab by rememberSaveable { mutableIntStateOf(TAB_BROWSER) }
    var target by remember { mutableStateOf<Target?>(null) }
    var found by remember { mutableStateOf<Found?>(null) }
    val tasks by DownloadStore.tasks.collectAsStateWithLifecycle()
    val openCount = tasks.count { it.open }
    val browser = tabs.current
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val expanded = LocalConfiguration.current.screenWidthDp >= 840

    fun say(text: String) { scope.launch { snack.currentSnackbarData?.dismiss(); snack.showSnackbar(text) } }

    // Notification permission (Android 13+) so download progress is visible.
    val askNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) askNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    val wanted by requestedTab.collectAsStateWithLifecycle()
    LaunchedEffect(wanted) { wanted?.let { tab = it; requestedTab.value = null } }

    // A link arriving from the share sheet.
    val incoming by DownloadStore.incomingUrl.collectAsStateWithLifecycle()
    LaunchedEffect(incoming) {
        incoming?.let {
            target = Target(it, userAgent = browser.userAgent)
            tab = TAB_DOWNLOADS
            DownloadStore.incomingUrl.value = null
        }
    }

    // Files arriving from the share sheet: offer to import them.
    val files by DownloadStore.incomingFiles.collectAsStateWithLifecycle()
    if (files.isNotEmpty()) AlertDialog(
        onDismissRequest = { DownloadStore.incomingFiles.value = emptyList() },
        icon = { Icon(painterResource(R.drawable.ic_folder), null) },
        title = { Text(if (files.size == 1) "Save this file in Grab Pro?" else "Save these ${files.size} files in Grab Pro?") },
        text = { Text("A copy goes into Grab Pro's folders (Movies, Music, Pictures or Download, under Grab Pro) and shows in the Files tab. The original is not changed.") },
        confirmButton = {
            TextButton(onClick = {
                val list = files
                DownloadStore.incomingFiles.value = emptyList()
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { list.count { runCatching { Library.importShared(ctx, it) }.isSuccess } }
                    say(if (ok == list.size) "Saved ${if (ok == 1) "the file" else "$ok files"} in Grab Pro" else "Saved $ok of ${list.size}. Some couldn't be read.")
                    tab = TAB_FILES
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = { DownloadStore.incomingFiles.value = emptyList() }) { Text("Cancel") } },
    )

    // The tile or widget found no copied link: ask for one.
    val pasteAsk by DownloadStore.pasteAsk.collectAsStateWithLifecycle()
    if (pasteAsk) PasteDialog(onDismiss = { DownloadStore.pasteAsk.value = false }) {
        DownloadStore.pasteAsk.value = false
        target = Target(it, userAgent = browser.userAgent)
    }

    // Messages from the lock and vault.
    val note by AppLock.notes.collectAsStateWithLifecycle()
    LaunchedEffect(note) { note?.let { AppLock.notes.value = null; say(it) } }

    // A link copied in another app: offer it, once.
    val copied by DownloadStore.copiedUrl.collectAsStateWithLifecycle()
    LaunchedEffect(copied) {
        val url = copied ?: return@LaunchedEffect
        DownloadStore.copiedUrl.value = null
        if (target != null) return@LaunchedEffect
        // In its own right: clearing copiedUrl above ends this block, which would take the offer away with it.
        scope.launch {
            val result = snack.showSnackbar("Download the link you copied? ${hostOf(url) ?: ""}", actionLabel = "Download", duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) target = Target(url, userAgent = browser.userAgent)
        }
    }

    // Pop-ups and redirects the browser stopped: say so, and let the user open one if it was wanted.
    LaunchedEffect(browser) {
        browser.blocked.collect { url ->
            snack.currentSnackbarData?.dismiss()
            scope.launch {
                val result = snack.showSnackbar("Pop-up blocked: ${hostOf(url) ?: "unknown site"}", actionLabel = "Open", duration = SnackbarDuration.Short)
                if (result == SnackbarResult.ActionPerformed) browser.load(url)
            }
        }
    }

    val screen: @Composable (PaddingValues) -> Unit = { padding ->
        when (tab) {
            TAB_BROWSER -> BrowserScreen(
                padding = padding, tabs = tabs,
                onDownload = { target = it },
                onFound = { browser.inventory { found = it } },
                say = ::say,
            )
            TAB_DOWNLOADS -> DownloadsScreen(padding, onPaste = { target = Target(it, userAgent = browser.userAgent) }, onOpenSettings = { tab = TAB_SETTINGS }, message = ::say)
            TAB_FILES -> FilesScreen(padding, message = ::say)
            else -> SettingsScreen(padding, onClearBrowserData = { tabs.clearData() }, onThemeChanged = onThemeChanged, message = ::say)
        }
    }

    // Big screens: the browser shares the screen with the download list; other screens keep a readable width.
    val content: @Composable (PaddingValues) -> Unit = { padding ->
        when {
            expanded && tab == TAB_BROWSER -> Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) { screen(padding) }
                androidx.compose.material3.VerticalDivider(color = LocalPro.current.hairline)
                Box(Modifier.width(400.dp).fillMaxHeight()) {
                    DownloadsScreen(padding, onPaste = { target = Target(it, userAgent = browser.userAgent) }, onOpenSettings = { tab = TAB_SETTINGS }, message = ::say)
                }
            }
            wide && tab != TAB_BROWSER -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 840.dp).fillMaxHeight()) { screen(padding) }
            }
            else -> screen(padding)
        }
    }

    val navColours = NavigationBarItemDefaults.colors(
        selectedIconColor = MaterialTheme.colorScheme.primary,
        selectedTextColor = MaterialTheme.colorScheme.onSurface,
        indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    @Composable
    fun DestIcon(i: Int) {
        val d = DESTS[i]
        if (i == TAB_DOWNLOADS && openCount > 0) BadgedBox(badge = { Badge(containerColor = MaterialTheme.colorScheme.primary) { Text("$openCount") } }) {
            Icon(painterResource(d.icon), contentDescription = d.label)
        } else Icon(painterResource(d.icon), contentDescription = d.label)
    }

    if (wide) {
        // Tablets and unfolded phones: the destinations run down the left edge.
        Scaffold(snackbarHost = { SnackbarHost(snack, Modifier.navigationBarsPadding()) }, contentWindowInsets = WindowInsets(0)) { outer ->
            Row(Modifier.fillMaxSize().padding(outer)) {
                NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainerLow, header = {
                    Spacer(Modifier.height(8.dp))
                    Icon(painterResource(R.drawable.ic_download), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                    ProBadge(small = true, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
                }) {
                    DESTS.forEachIndexed { i, d ->
                        NavigationRailItem(
                            selected = tab == i, onClick = { tab = i }, icon = { DestIcon(i) }, label = { Text(d.label) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            ),
                        )
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    Scaffold(contentWindowInsets = WindowInsets.systemBars) { content(it) }
                }
            }
        }
    } else {
        Scaffold(
            bottomBar = {
                // Docked to the bottom edge, full width.
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 0.dp) {
                    DESTS.forEachIndexed { i, d ->
                        NavigationBarItem(
                            selected = tab == i, onClick = { tab = i }, icon = { DestIcon(i) },
                            label = { Text(d.label, maxLines = 1, style = MaterialTheme.typography.labelMedium) }, colors = navColours,
                        )
                    }
                }
            },
            snackbarHost = { SnackbarHost(snack) },
        ) { content(it) }
    }

    target?.let { t ->
        DownloadSheet(
            target = t,
            onDismiss = { target = null },
            onQueued = { what ->
                target = null
                tab = TAB_DOWNLOADS
                say("Added: $what")
            },
            onOpenInBrowser = { url ->
                target = null
                browser.load(url)
                tab = TAB_BROWSER
            },
            onMessage = { target = null; say(it) },
        )
    }

    found?.let { f ->
        FoundSheet(
            found = f, privateSession = browser.isPrivate, userAgent = browser.userAgent,
            onDismiss = { found = null },
            onVideo = { item -> found = null; target = Target(f.page, f.title, listOfNotNull(item.stream), true, browser.userAgent, item.stream, browser.isPrivate) },
            onQueued = { n -> found = null; tab = TAB_DOWNLOADS; say(if (n == 1) "Added 1 download" else "Added $n downloads") },
        )
    }
}
