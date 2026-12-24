package uk.jj.grabpro

import android.content.Intent
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import androidx.compose.foundation.verticalScroll

/**
 * The Browser tab: an address bar, the page (or Grab Pro's home page), and the round Download button.
 * The address bar's left icon shows how protected the site is and opens the site panel; the tab button
 * opens the tab list; the menu holds everything else.
 */
@Composable
fun BrowserScreen(padding: PaddingValues, tabs: Tabs, onDownload: (Target) -> Unit, onFound: () -> Unit, say: (String) -> Unit) {
    val browser = tabs.current
    val ctx = LocalContext.current
    val url by browser.url.collectAsStateWithLifecycle()
    val home by browser.home.collectAsStateWithLifecycle()
    val progress by browser.progress.collectAsStateWithLifecycle()
    val fullscreen by browser.fullscreen.collectAsStateWithLifecycle()
    val adsBlocked by browser.adsBlocked.collectAsStateWithLifecycle()
    val strictHere by browser.strictHere.collectAsStateWithLifecycle()
    val streams by browser.sniffer.count.collectAsStateWithLifecycle()
    val players by browser.videos.collectAsStateWithLifecycle()
    val notice by browser.notice.collectAsStateWithLifecycle()
    val insecure by browser.insecureOffer.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    var showMenu by remember { mutableStateOf(false) }
    var showSite by remember { mutableStateOf(false) }
    var showTabs by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }

    // The address box follows the page unless the user is typing in it.
    var address by remember(browser) { mutableStateOf(url) }
    var editing by remember(browser) { mutableStateOf(false) }
    LaunchedEffect(url, editing, home) { if (!editing) address = if (home) "" else url }

    // Back leaves fullscreen first, then walks back through the page history, then to the home page.
    BackHandler(enabled = !home && !fullscreen) { browser.back() }
    BackHandler(enabled = fullscreen) { browser.exitFullscreen() }

    // The page keeps living when this tab is hidden, but anything playing is paused.
    DisposableEffect(browser) {
        browser.resume()
        browser.onDirectDownload = onDownload
        onDispose {
            browser.onDirectDownload = null
            browser.pause()
        }
    }

    // Look for video players on the page while it is on screen (this is what spots YouTube-style players).
    LaunchedEffect(browser, home) {
        if (!home) while (true) {
            delay(1500)
            browser.probeVideos()
        }
    }

    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().padding(padding)) {
        if (browser.isPrivate) Row(
            Modifier.fillMaxWidth().background(Color(0xFF2A1F45)).padding(horizontal = 16.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_private), contentDescription = null, tint = Color(0xFFD9CCFF), modifier = Modifier.size(16.dp))
            Text("Private tab · nothing kept", color = Color(0xFFD9CCFF), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 8.dp))
        }

        // ---- the address bar ----
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        ) {
            val secure = url.startsWith("https://")
            Row(
                Modifier.weight(1f).height(46.dp).clip(RoundedCornerShape(50)).background(c.surfaceContainerHigh)
                    .border(1.dp, if (editing) c.primary.copy(alpha = 0.6f) else LocalPro.current.hairline, RoundedCornerShape(50)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Shield: green when the site is secure and protected, amber when something is relaxed.
                val protectedFully = !home && secure && adsBlocked && strictHere
                Box(
                    Modifier.padding(start = 4.dp).size(38.dp).clip(CircleShape).clickable(enabled = !home) { focus.clearFocus(); showSite = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(
                            when {
                                home -> R.drawable.ic_search
                                !adsBlocked -> R.drawable.ic_shield_off
                                else -> R.drawable.ic_shield
                            }
                        ),
                        contentDescription = if (home) null else "Site protection. Tap for this site's settings.",
                        tint = when {
                            home -> c.onSurfaceVariant
                            protectedFully -> LocalPro.current.success
                            else -> LocalPro.current.warning
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }
                BasicTextField(
                    value = address,
                    onValueChange = { address = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = c.onSurface, fontSize = 15.sp),
                    cursorBrush = SolidColor(c.primary),
                    modifier = Modifier.weight(1f).onFocusChanged { editing = it.isFocused },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = {
                        focus.clearFocus()
                        if (address.isNotBlank()) browser.load(address)
                    }),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (address.isEmpty()) Text("Search or enter address", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                            if (!editing && !home && address.isNotEmpty()) Text(
                                displayAddress(address), style = MaterialTheme.typography.bodyMedium, fontSize = 15.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, color = c.onSurface,
                            ) else inner()
                        }
                    },
                )
                if (!home) Box(Modifier.size(40.dp).clip(CircleShape).clickable { browser.reload() }, contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_refresh), contentDescription = "Reload", tint = c.onSurfaceVariant, modifier = Modifier.size(20.dp))
                }
            }
            Spacer(Modifier.width(6.dp))
            // Tab count, in a rounded square like other browsers.
            Box(
                Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).clickable { focus.clearFocus(); showTabs = true },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(24.dp).border(2.dp, c.onSurface, RoundedCornerShape(7.dp)), contentAlignment = Alignment.Center) {
                    Text("${tabs.list.size}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.ExtraBold, color = c.onSurface)
                }
            }
            Box(Modifier.size(42.dp).clip(CircleShape).clickable { focus.clearFocus(); showMenu = true }, contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_more), contentDescription = "Menu", tint = c.onSurface)
            }
        }
        if (!home && progress < 100) ProgressLine(progress.toFloat(), Modifier.padding(horizontal = 14.dp), height = 3.dp)

        // HTTPS-only: this site has no secure version.
        if (!home) insecure?.let {
            NoticeBar(
                R.drawable.ic_warning, "${hostOf(it) ?: "This site"} has no secure (HTTPS) version. Others on your network could see what you do there.",
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp), tint = LocalPro.current.warning,
                action = "Open anyway", onAction = { browser.openInsecure() },
            )
        }
        // YouTube is refusing to play the video (most often because of a VPN): say so in plain words.
        if (!home) notice?.let { n ->
            NoticeBar(R.drawable.ic_info, n.text, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), onClose = { browser.dismissNotice() })
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            // key: switching tabs must swap in the other web view.
            key(browser) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    // Re-attach the one long-lived web view rather than building a new one each time.
                    factory = { browser.webView.also { (it.parent as? ViewGroup)?.removeView(it) } },
                    // Keep the fixed layout size the web view needs (see Browser): never let it fall back to wrap-content.
                    update = {
                        val lp = it.layoutParams
                        if (lp == null || lp.height != ViewGroup.LayoutParams.MATCH_PARENT || lp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                            it.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        }
                    },
                )
            }
            if (home) {
                HomeScreen(
                    private = browser.isPrivate,
                    onOpen = { browser.load(it) },
                    onPaste = { onDownload(Target(it, userAgent = browser.userAgent)) },
                    onNewPrivate = { if (tabs.open(null, private = true) == null) say("Private tabs need a newer Android System WebView, or the tab limit is reached") },
                    onHistory = { showHistory = true },
                )
            } else {
                // Players seen on the page itself take priority; otherwise the streams it was seen loading.
                GrabButton(found = if (players > 0) players else streams, onLongPress = onFound) {
                    focus.clearFocus()
                    browser.snapshot(onDownload)
                }
            }
        }
    }

    if (showMenu) PageMenu(
        tabs = tabs,
        onDismiss = { showMenu = false },
        onFound = { showMenu = false; onFound() },
        onHistory = { showMenu = false; showHistory = true },
        onSite = { showMenu = false; showSite = true },
        onShare = {
            showMenu = false
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, browser.url.value)
            runCatching { ctx.startActivity(Intent.createChooser(send, "Share page").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        },
        say = say,
    )
    if (showSite) SiteSheet(browser, onDismiss = { showSite = false })
    if (showTabs) TabsSheet(tabs, onDismiss = { showTabs = false }, say = say)
    if (showHistory) HistorySheet(onDismiss = { showHistory = false }) { u -> showHistory = false; browser.load(u) }
}

/** "https://www.example.com/path?x" shown as "example.com/path". */
private fun displayAddress(u: String): String =
    u.removePrefix("https://").removePrefix("http://").removePrefix("www.").substringBefore('?').trimEnd('/')

// ---------------- the page menu ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageMenu(
    tabs: Tabs,
    onDismiss: () -> Unit,
    onFound: () -> Unit,
    onHistory: () -> Unit,
    onSite: () -> Unit,
    onShare: () -> Unit,
    say: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val browser = tabs.current
    val home by browser.home.collectAsStateWithLifecycle()
    val pageUrl by browser.url.collectAsStateWithLifecycle()
    val desktop by browser.desktop.collectAsStateWithLifecycle()
    val bookmarks by Places.bookmarks.collectAsStateWithLifecycle()
    val onPage = !home && pageUrl.startsWith("http")
    val saved = bookmarks.any { it.url == pageUrl }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                MenuTop(R.drawable.ic_back, "Back", enabled = !home) { onDismiss(); browser.back() }
                MenuTop(R.drawable.ic_forward, "Forward", enabled = browser.canForward()) { onDismiss(); browser.forward() }
                MenuTop(R.drawable.ic_refresh, "Reload", enabled = onPage) { onDismiss(); browser.reload() }
                MenuTop(if (saved) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark, if (saved) "Saved" else "Bookmark", enabled = onPage) {
                    if (saved) { Places.removeBookmark(pageUrl); say("Removed from your shortcuts") }
                    else { Places.addBookmark(browser.title.value, pageUrl); say("Added to your shortcuts") }
                    onDismiss()
                }
                MenuTop(R.drawable.ic_share, "Share", enabled = onPage, onClick = onShare)
            }
            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = LocalPro.current.hairline)
            MenuRow(R.drawable.ic_layers, "Found on this page", "Every video, sound, picture and file this page holds", enabled = onPage, tint = MaterialTheme.colorScheme.primary, pro = true, onClick = onFound)
            MenuRow(R.drawable.ic_add, "New tab", null) { onDismiss(); if (tabs.open(null) == null) say("You have ${Tabs.MAX} tabs open. Close one first.") }
            MenuRow(R.drawable.ic_private, "New private tab", "Its own logins, no history, wiped when closed") {
                onDismiss(); if (tabs.open(null, private = true) == null) say("Private tabs need a newer Android System WebView, or the tab limit is reached")
            }
            MenuRow(R.drawable.ic_desktop, if (desktop) "Phone version" else "Desktop version", "Always for this site", enabled = onPage) { onDismiss(); browser.toggleDesktop() }
            MenuRow(R.drawable.ic_shield, "This site's protection", "Ad blocking and privacy for ${hostOf(pageUrl)?.removePrefix("www.") ?: "this site"}", enabled = onPage, onClick = onSite)
            MenuRow(R.drawable.ic_history, "History", null, onClick = onHistory)
            MenuRow(R.drawable.ic_eye_off, "Remove page overlay", "For a page left dimmed by its own pop-up", enabled = onPage) {
                onDismiss()
                browser.removeOverlay { n ->
                    say(if (n > 0) "Removed $n overlay${if (n == 1) "" else "s"}. Reloading the page brings them back." else "Nothing found covering this page")
                }
            }
            MenuRow(R.drawable.ic_copy, "Copy page report", "For working out why a page misbehaves", enabled = onPage) {
                onDismiss()
                browser.report { text -> copyText(ctx, text); say("Page report copied") }
            }
        }
    }
}

@Composable
private fun MenuTop(icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(
        Modifier.clip(RoundedCornerShape(16.dp)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(c.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), label, tint = if (enabled) c.onSurface else c.onSurface.copy(alpha = 0.3f), modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = if (enabled) c.onSurfaceVariant else c.onSurfaceVariant.copy(alpha = 0.4f))
    }
}

@Composable
private fun MenuRow(icon: Int, title: String, subtitle: String?, enabled: Boolean = true, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant, pro: Boolean = false, onClick: () -> Unit) {
    val alpha = if (enabled) 1f else 0.38f
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, tint = tint.copy(alpha = alpha), modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
                if (pro) { Spacer(Modifier.width(8.dp)); ProBadge(small = true) }
            }
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
        }
    }
}

// ---------------- the site panel ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SiteSheet(browser: Browser, onDismiss: () -> Unit) {
    val url by browser.url.collectAsStateWithLifecycle()
    val ads by browser.adsBlocked.collectAsStateWithLifecycle()
    val strictHere by browser.strictHere.collectAsStateWithLifecycle()
    val desktop by browser.desktop.collectAsStateWithLifecycle()
    val strictOn by Prefs.strict.flow.collectAsStateWithLifecycle()
    val host = hostOf(url)?.removePrefix("www.") ?: "This site"
    val secure = url.startsWith("https://")
    val pro = LocalPro.current
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                IconTile(if (secure) R.drawable.ic_lock else R.drawable.ic_warning, if (secure) pro.success else pro.warning, size = 46.dp)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(host, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (secure) "Secure connection (HTTPS)" else "Not secure: the connection isn't encrypted",
                        style = MaterialTheme.typography.bodySmall, color = if (secure) pro.success else pro.warning,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            SiteSwitch(R.drawable.ic_shield, "Block ads and trackers", "Adverts, trackers and pop-ups on $host", ads) { browser.toggleAdBlock() }
            SiteSwitch(
                R.drawable.ic_lock, "Strict privacy",
                if (!strictOn) "Switched off for every site in Settings" else "Blocks other sites' cookies, keeps pages on HTTPS and hides details of your phone",
                strictHere && strictOn, enabled = strictOn,
            ) { browser.toggleStrict() }
            SiteSwitch(R.drawable.ic_desktop, "Desktop version", "Ask $host for its full computer site", desktop) { browser.toggleDesktop() }
            Text(
                "Changes reload the page and are remembered for $host.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun SiteSwitch(icon: Int, title: String, detail: String, on: Boolean, enabled: Boolean = true, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onToggle).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTile(icon, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = on, onCheckedChange = { onToggle() }, enabled = enabled, colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary))
    }
}

// ---------------- tabs ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TabsSheet(tabs: Tabs, onDismiss: () -> Unit, say: (String) -> Unit) {
    val c = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = c.surfaceContainerLow) {
        Column(Modifier.navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${tabs.list.size} tab${if (tabs.list.size == 1) "" else "s"}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (tabs.privateCount > 0) TextButton(onClick = { tabs.closePrivate(); say("Private tabs closed and wiped") }) { Text("Close private") }
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(150.dp),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                // On a short screen the tabs scroll in what's left, so the buttons under them stay in reach.
                modifier = Modifier.weight(1f, fill = false).heightIn(max = 460.dp),
            ) {
                itemsIndexed(tabs.list, key = { _, b -> System.identityHashCode(b) }) { i, b ->
                    TabCard(b, selected = i == tabs.index, onOpen = { tabs.select(i); onDismiss() }, onClose = { tabs.close(i) })
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryButton("New tab", Modifier.weight(1f), icon = R.drawable.ic_add) {
                    if (tabs.open(null) == null) say("You have ${Tabs.MAX} tabs open. Close one first.") else onDismiss()
                }
                SoftButton("Private", Modifier.weight(1f).height(50.dp), icon = R.drawable.ic_private, tint = Color(0xFF9F86FF)) {
                    if (tabs.open(null, private = true) == null) say("Private tabs need a newer Android System WebView, or the tab limit is reached") else onDismiss()
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun TabCard(b: Browser, selected: Boolean, onOpen: () -> Unit, onClose: () -> Unit) {
    val title by b.title.collectAsStateWithLifecycle()
    val url by b.url.collectAsStateWithLifecycle()
    val home by b.home.collectAsStateWithLifecycle()
    val icon by b.icon.collectAsStateWithLifecycle()
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = onOpen, shape = RoundedCornerShape(18.dp),
        color = if (b.isPrivate) Color(0xFF2A1F45) else c.surfaceContainerHigh,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) c.primary else LocalPro.current.hairline),
        modifier = Modifier.aspectRatio(0.95f),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val bmp = icon
                if (bmp != null && !home) Image(bmp.asImageBitmap(), null, Modifier.size(18.dp).clip(RoundedCornerShape(4.dp)))
                else Icon(painterResource(if (b.isPrivate) R.drawable.ic_private else R.drawable.ic_globe), null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(28.dp).clip(CircleShape).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_close), "Close tab", Modifier.size(16.dp), tint = c.onSurfaceVariant)
                }
            }
            Spacer(Modifier.weight(1f))
            Text(
                if (home) (if (b.isPrivate) "Private tab" else "Home") else title.ifBlank { hostOf(url) ?: url },
                style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis,
                color = if (b.isPrivate) Color(0xFFE7DEFF) else c.onSurface,
            )
            if (!home) Text(
                hostOf(url)?.removePrefix("www.") ?: "", style = MaterialTheme.typography.bodySmall, maxLines = 1,
                color = if (b.isPrivate) Color(0xFFB9A8F0) else c.onSurfaceVariant,
            )
        }
    }
}

// ---------------- history ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistorySheet(onDismiss: () -> Unit, onOpen: (String) -> Unit) {
    val history by Places.history.collectAsStateWithLifecycle()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("History", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (history.isNotEmpty()) TextButton(onClick = { Places.clearHistory() }) { Text("Clear all") }
            }
            if (history.isEmpty()) Text(
                "No pages visited yet. Pages opened in private tabs are never listed here.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Start,
                modifier = Modifier.padding(20.dp),
            ) else LazyColumn(Modifier.heightIn(max = 520.dp)) {
                items(history, key = { it.url }) { place ->
                    ListRow(place.title, hostOf(place.url)?.removePrefix("www.") ?: place.url, icon = R.drawable.ic_history, tint = MaterialTheme.colorScheme.onSurfaceVariant, onClick = { onOpen(place.url) })
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
