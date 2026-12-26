package uk.jj.grabpro

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Message
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream

/** What the download sheet is asked to fetch. */
data class Target(
    val url: String,
    val title: String? = null,
    val streams: List<Stream> = emptyList(),
    val fromBrowser: Boolean = false,
    val userAgent: String? = null,
    /** Skip the page lookup and go straight to this stream (a direct file link tapped in the browser). */
    val startWith: Stream? = null,
    /** Asked for from the private-mode browser, so any login retry uses that browser's own cookies. */
    val privateSession: Boolean = false,
)

/**
 * The in-app browser. One web view lives as long as the activity, so switching tabs keeps the page,
 * its history and its scroll position. Handles ad / pop-up blocking, fullscreen video and video detection.
 *
 * @param startUrl page to open, or null to start on Grab's own home page.
 * @param profile  null for the normal browser; a name gives a separate, disposable store of cookies and
 *                 site data, which is how private mode is kept apart from your normal logins.
 */
class Browser(private val activity: ComponentActivity, startUrl: String?, private val profile: String? = null) {

    val isPrivate: Boolean get() = profile != null

    /** True while Grab's own home page is showing instead of a web page. */
    val home = MutableStateFlow(startUrl == null)
    val url = MutableStateFlow(startUrl ?: "")
    val title = MutableStateFlow("")
    val progress = MutableStateFlow(100)
    val fullscreen = MutableStateFlow(false)
    /** Is blocking on for the site being viewed? */
    val adsBlocked = MutableStateFlow(true)
    /** Addresses of pop-ups and redirects that were stopped, for the "Open anyway" prompt. */
    val blocked = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Video players found on the page itself (covers sites such as YouTube that hide their stream). */
    val videos = MutableStateFlow(0)
    /** Set while YouTube is refusing to play the video on screen: the plain-words explanation shown above the page. */
    val notice = MutableStateFlow<Playback.Notice?>(null)
    /** HTTPS-only: the plain-http address of a site that has no secure version, offered to open anyway. */
    val insecureOffer = MutableStateFlow<String?>(null)
    /** Is the page being shown as the desktop version? */
    val desktop = MutableStateFlow(false)
    /** Are the strict protections on for the site being viewed? */
    val strictHere = MutableStateFlow(true)
    /** The site's small icon, for the tab list. */
    val icon = MutableStateFlow<Bitmap?>(null)
    val sniffer = Sniffer()

    /** The device's real browser identity, minus the markers that make sites treat an app as second-class. */
    val userAgent: String = WebSettings.getDefaultUserAgent(activity)
        .replace("; wv", "")
        .replace(Regex("""Version/\d+(\.\d+)* """), "")

    /** The same browser presenting itself as a desktop computer, for sites' full versions. */
    private val desktopAgent: String = userAgent
        .replace(Regex("""\([^)]*Android[^)]*\)"""), "(X11; Linux x86_64)")
        .replace(" Mobile", "")

    private var startedPage = ""                           // the page whose title is being shown or waited for

    /** The web page's own process has ended (it crashed, or Android needed the memory): this web view is finished. */
    var onGone: (() -> Unit)? = null

    /** A direct media link was tapped in the page. */
    var onDirectDownload: ((Target) -> Unit)? = null

    @Volatile private var pageHost: String? = hostOf(startUrl)
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private var clearHistoryWhenLoaded = false
    private var destroyed = false
    private var lastVisited = ""
    private val consoleLog = ArrayDeque<String>()          // the page's most recent errors and warnings
    private val blockedLog = LinkedHashSet<String>()       // hosts the blocker has stopped on this page
    private var playbackSeen = ""                          // what the last playback check found, with the page it was on
    private var playbackRaw = ""                           // the same without the address, for the page report
    private var noticeDismissed = ""                       // the page whose explanation the user has closed

    /** Can this phone's web view run a script before the page's own scripts? (Needed to stop adverts being lined up.) */
    private val earlyScripts: Boolean = try {
        WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    } catch (_: Throwable) { false }
    private var adScript: ScriptHandler? = null            // the YouTube advert script, while it is installed
    private var guardScript: ScriptHandler? = null         // the fingerprint guard, while it is installed
    private val upgraded = HashSet<String>()               // https addresses that were typed or linked as http (see [same])
    private val insecureOk = HashSet<String>()             // sites the user chose to open without HTTPS this session
    private var cosmeticSent = false                       // the advert-box style sheet is in this page already

    // RestrictedApi: the "do not send X-Requested-With" switch is still marked experimental in the web view library.
    @SuppressLint("SetJavaScriptEnabled", "RestrictedApi")
    val webView: WebView = WebView(activity).apply {
        // Must come before anything else is done with the web view.
        if (profile != null) {
            ProfileStore.getInstance().getOrCreateProfile(profile)
            WebViewCompat.setProfile(this, profile)
        }
        // Essential. A web view with no fixed layout size goes into "wrap content" mode, in which the CSS
        // unit vh (percentage of screen height) measures as zero. Pages that size things in vh then collapse:
        // YouTube's consent box (max-height: 80vh) shrank to its padding and left the page dimmed and dead.
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.mediaPlaybackRequiresUserGesture = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        settings.setSupportMultipleWindows(true)                 // so pop-ups reach onCreateWindow instead of hijacking the page
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.userAgentString = userAgent
        // A web view normally tells every site which app it is inside (an X-Requested-With header carrying
        // the package name). Send it to no one: it is a privacy leak and marks the browser as "embedded".
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST))
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
        } catch (_: Throwable) { /* older web view: the header cannot be switched off */ }

        webViewClient = Client()
        webChromeClient = Chrome()
        setDownloadListener { link, _, _, _, _ ->
            val page = this@Browser.url.value
            val stream = Stream(link, "File", page, System.currentTimeMillis())
            onDirectDownload?.invoke(Target(page, this@Browser.title.value, listOf(stream), true, userAgent, stream, isPrivate))
        }
        installYouTube(this)                                      // before the first page loads
        installGuard(this)
        if (startUrl != null) loadUrl(secure(startUrl))
    }

    // A change to the advert settings or a newer rules file: install the script afresh for the next page.
    private val settingsWatch = activity.lifecycleScope.launch {
        combine(Prefs.adBlock.flow, Prefs.skipYouTubeAds.flow, Prefs.pruneYouTubeAds.flow, YouTubeAds.changed) { _, _, _, _ -> }
            .drop(1)
            .collect { installYouTube(webView) }
    }
    private val privacyWatch = activity.lifecycleScope.launch {
        combine(Prefs.strict.flow, Prefs.fingerprint.flow, Prefs.blockThirdPartyCookies.flow) { _, _, _ -> }
            .drop(1)
            .collect { installGuard(webView); applySite() }
    }

    /** This browser's cookie store (private mode has its own). */
    val cookieJar: CookieManager? = try {
        if (profile != null) ProfileStore.getInstance().getProfile(profile)?.cookieManager else CookieManager.getInstance()
    } catch (_: Throwable) { null }

    // ---- navigation ----

    fun load(input: String) {
        home.value = false
        insecureOffer.value = null
        webView.onResume()
        webView.loadUrl(secure(normalise(input)))
    }

    // ---- strict privacy ----

    private fun strictFor(host: String?): Boolean = Prefs.strict.value && baseDomain(host) !in Prefs.relaxedSites

    /** HTTPS-only: an http address becomes https unless the user chose to open that site without it. */
    private fun secure(u: String): String {
        if (!u.startsWith("http://")) return u
        val host = hostOf(u)
        if (!Prefs.httpsOnly.value || !strictFor(host) || host in insecureOk || isLocal(host)) return u
        val https = "https://" + u.removePrefix("http://")
        synchronized(upgraded) { upgraded += same(https) }
        return https
    }

    private fun wasUpgraded(u: String): Boolean = synchronized(upgraded) { same(u) in upgraded }

    private fun isLocal(host: String?): Boolean =
        host == null || host == "localhost" || host.endsWith(".local") || host.matches(Regex("""^(10|127|192\.168|172\.(1[6-9]|2\d|3[01]))\..*"""))

    /** The user chose to open a site with no secure version. */
    fun openInsecure() {
        val u = insecureOffer.value ?: return
        insecureOffer.value = null
        hostOf(u)?.let { insecureOk += it }
        webView.loadUrl(u)
    }

    /** Settings that follow the site being viewed: third-party cookies, the desktop version. */
    private fun applySite() {
        val strictNow = strictFor(pageHost)
        strictHere.value = strictNow
        try {
            cookieJar?.setAcceptThirdPartyCookies(webView, !(strictNow && Prefs.blockThirdPartyCookies.value))
        } catch (_: Throwable) { }
        val wantDesktop = baseDomain(pageHost) in Prefs.desktopSites
        if (desktop.value != wantDesktop) {
            desktop.value = wantDesktop
            webView.settings.userAgentString = if (wantDesktop) desktopAgent else userAgent
        }
    }

    /** Relax or restore the strict protections for this site, and reload so it takes effect. */
    fun toggleStrict() {
        val key = baseDomain(pageHost).ifEmpty { return }
        val set = Prefs.relaxedSites
        Prefs.relaxedSites = if (key in set) set - key else set + key
        installGuard(webView)
        applySite()
        webView.reload()
    }

    /** Show this site as the desktop version, or back to the phone version. */
    fun toggleDesktop() {
        val key = baseDomain(pageHost).ifEmpty { return }
        val set = Prefs.desktopSites
        Prefs.desktopSites = if (key in set) set - key else set + key
        applySite()
        webView.settings.useWideViewPort = true
        webView.reload()
    }

    /**
     * The fingerprint guard: before any page script runs, it trims what a page can read about the phone
     * (processor count, memory, battery, graphics chip) and says "do not sell or share" (Global Privacy Control).
     * Sites the user relaxed are skipped.
     */
    private fun installGuard(view: WebView) {
        if (destroyed || !earlyScripts) return
        try { guardScript?.remove() } catch (_: Throwable) { }
        guardScript = null
        if (!Prefs.strict.value || !Prefs.fingerprint.value) return
        val relaxed = org.json.JSONArray(Prefs.relaxedSites.toList()).toString()
        val js = GUARD.replace("__RELAXED__", relaxed)
        guardScript = try { WebViewCompat.addDocumentStartJavaScript(view, js, setOf("*")) } catch (e: Throwable) { null }
    }

    /** Hides the empty boxes left where adverts were blocked. Sent once per page load. */
    private fun cosmetic() {
        if (destroyed || cosmeticSent) return
        val js = AdBlock.cosmeticScript(pageHost) ?: return
        cosmeticSent = true
        webView.evaluateJavascript(js, null)
    }

    /** Back through the page history; from the first page, back to Grab's home page. */
    fun back() {
        if (webView.canGoBack()) webView.goBack() else goHome()
    }

    fun forward() {
        if (home.value) { if (url.value.isNotBlank()) { home.value = false; webView.onResume() } }
        else if (webView.canGoForward()) webView.goForward()
    }

    /** Is there anywhere for Forward to go? */
    fun canForward(): Boolean = if (home.value) url.value.isNotBlank() else webView.canGoForward()

    fun reload() = webView.reload()

    /** Shows Grab's home page. The web page stays loaded underneath, with anything playing stopped. */
    fun goHome() {
        if (home.value) return
        pause()
        home.value = true
    }

    private fun setPage(u: String?) {
        if (u.isNullOrBlank() || u == "about:blank") return
        url.value = u
        pageHost = hostOf(u)
        adsBlocked.value = AdBlock.enabled(pageHost)
        applySite()
        sniffer.pageChanged(u)
        if (!isPrivate) Prefs.lastUrl = u
    }

    /** Switch blocking on or off for the current site and reload so it takes effect. */
    fun toggleAdBlock() {
        adsBlocked.value = AdBlock.toggle(pageHost)
        installYouTube(webView)
        webView.reload()
    }

    /**
     * Blocking that a host list cannot do. YouTube serves its adverts from the same servers as its videos,
     * so they are dealt with inside the page by a script (see [YouTubeAds]). It is installed to run before
     * YouTube's own scripts on every YouTube page and embedded YouTube player, which is what lets it take
     * the advert instructions out before the player reads them. Only while blocking is on for YouTube.
     * Takes effect from the next page load.
     */
    private fun installYouTube(view: WebView) {
        if (destroyed || !earlyScripts) return
        try { adScript?.remove() } catch (_: Throwable) { }
        adScript = null
        if (!Prefs.skipYouTubeAds.value || !AdBlock.enabled("youtube.com")) return
        val js = YouTubeAds.script() ?: return
        adScript = try {
            WebViewCompat.addDocumentStartJavaScript(view, js, YOUTUBE_ORIGINS)
        } catch (e: Throwable) {
            Log.w(App.TAG, "advert script: ${e.message}")
            null
        }
    }

    /**
     * Older web views cannot run a script before the page, so there the same script is added once the page
     * is under way: adverts are still covered and skipped, and removed from the videos opened after the first.
     * The script installs itself once per page; calling this repeatedly is harmless.
     */
    private fun siteScripts() {
        if (destroyed || adScript != null || !Prefs.skipYouTubeAds.value || !AdBlock.enabled(pageHost)) return
        val site = baseDomain(pageHost)
        if (site == "youtube.com" || site == "youtube-nocookie.com") YouTubeAds.script()?.let { webView.evaluateJavascript(it, null) }
    }

    // ---- lifecycle ----

    /** Leaving the browser tab or the app: stop anything that is playing. */
    fun pause() {
        if (destroyed) return
        webView.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m){try{m.pause()}catch(e){}})", null)
        webView.onPause()
    }

    fun resume() {
        if (destroyed) return
        // A site's protection may have been changed from another tab since this one was last shown.
        installYouTube(webView); installGuard(webView)
        if (!home.value) webView.onResume()
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        settingsWatch.cancel()
        privacyWatch.cancel()
        exitFullscreen()
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.destroy()
    }

    /** Wipes cookies, logins, site storage, cache and history, then returns to the home page. */
    fun clearData() {
        cookieJar?.removeAllCookies(null)
        cookieJar?.flush()
        WebStorage.getInstance().deleteAllData()
        webView.clearCache(true)
        webView.clearFormData()
        sniffer.clear()
        videos.value = 0
        clearPlayback()
        noticeDismissed = ""
        clearHistoryWhenLoaded = true
        webView.loadUrl("about:blank")
        url.value = ""
        title.value = ""
        icon.value = null
        startedPage = ""
        home.value = true
    }

    // ---- video detection and download hand-off ----

    /** Counts the video players on the page that have something loaded. Called every second or so while browsing. */
    fun probeVideos() {
        if (destroyed || home.value) return
        webView.evaluateJavascript(COUNT_VIDEOS) { r -> videos.value = r?.trim('"')?.toIntOrNull() ?: 0 }
        probePlayback()
    }

    /**
     * Is YouTube refusing to play the video on screen? If so, [notice] explains it (see [Playback]).
     * The same answer has to come back twice running for the same page before anything is shown, so the
     * moment between one video and the next never flashes a message up.
     */
    private fun probePlayback() {
        val site = baseDomain(pageHost)
        if (site != "youtube.com" && site != "youtube-nocookie.com") { clearPlayback(); return }
        webView.evaluateJavascript(Playback.PROBE) { result ->
            if (destroyed) return@evaluateJavascript
            val raw = try { JSONTokener(result).nextValue() as? String } catch (_: Exception) { null }
            if (raw.isNullOrBlank()) { clearPlayback(); return@evaluateJavascript }
            val page = webView.url ?: url.value
            val key = page + "\n" + raw
            val settled = key == playbackSeen
            playbackSeen = key
            playbackRaw = raw
            if (!settled) return@evaluateJavascript
            val found = Playback.classify(Playback.parse(raw), Net.vpn.value)
            notice.value = if (found != null && noticeDismissed != page) found else null
        }
    }

    private fun clearPlayback() {
        playbackSeen = ""
        playbackRaw = ""
        notice.value = null
    }

    /** The user closed the explanation: keep it closed for this page. */
    fun dismissNotice() {
        noticeDismissed = webView.url ?: url.value
        notice.value = null
    }

    /**
     * Builds the download request for the page on screen: its true current address (single-page sites
     * change it without reloading), its title, and every stream it has been seen playing.
     */
    fun snapshot(done: (Target) -> Unit) {
        val page = webView.url ?: url.value
        webView.evaluateJavascript(PROBE) { result ->
            var pageTitle: String? = title.value.ifBlank { null }
            try {
                val o = JSONObject(JSONTokener(result).nextValue() as String)
                o.optString("t").takeIf { it.isNotBlank() }?.let { pageTitle = it }
                val srcs = o.optJSONArray("s")
                if (srcs != null) for (i in 0 until srcs.length()) sniffer.offer(Uri.parse(srcs.getString(i)), page, force = true)
            } catch (_: Exception) { /* page blocked the probe; the request log is still used */ }
            done(Target(page, pageTitle, sniffer.list(), true, userAgent, null, isPrivate))
        }
    }

    /**
     * Everything on the page that can be saved, for "Found on this page": videos and sound the page is playing
     * or has seen, pictures big enough to be content, and links to files.
     */
    fun inventory(done: (Found) -> Unit) {
        val page = webView.url ?: url.value
        webView.evaluateJavascript(INVENTORY) { result ->
            val media = ArrayList<FoundItem>()
            val images = ArrayList<FoundItem>()
            val files = ArrayList<FoundItem>()
            try {
                val o = JSONObject(JSONTokener(result).nextValue() as String)
                o.optJSONArray("m")?.let { a -> for (i in 0 until a.length()) sniffer.offer(Uri.parse(a.getString(i)), page, force = true) }
                o.optJSONArray("i")?.let { a ->
                    for (i in 0 until a.length()) {
                        val x = a.getJSONObject(i)
                        images += FoundItem(x.getString("u"), x.optString("a").ifBlank { null }, Kind.IMAGE, "${x.optInt("w")}×${x.optInt("h")}")
                    }
                }
                o.optJSONArray("f")?.let { a ->
                    for (i in 0 until a.length()) {
                        val x = a.getJSONObject(i)
                        files += FoundItem(x.getString("u"), x.optString("t").ifBlank { null }, Kind.FILE, x.getString("u").substringAfterLast('.').uppercase().take(5))
                    }
                }
            } catch (_: Exception) { /* page blocked the probe; the request log is still used */ }
            for (st in sniffer.list()) media += FoundItem(st.url, null, Kind.MEDIA, st.kind, st)
            done(Found(page, title.value, media, images.distinctBy { it.url }.take(150), files.distinctBy { it.url }.take(80)))
        }
    }

    // ---- stuck pages ----

    /**
     * Removes whatever is covering the page (a full-screen layer or a pop-up box) and lets it scroll again.
     * For pages whose own pop-up fails to draw and leaves the page dimmed and dead. Reloading undoes it.
     */
    fun removeOverlay(done: (Int) -> Unit) {
        webView.evaluateJavascript(UNSTICK) { r -> done(r?.trim('"')?.toIntOrNull() ?: 0) }
    }

    /** A plain-text description of the page as the web view sees it, for working out why a page misbehaves. */
    fun report(done: (String) -> Unit) {
        webView.evaluateJavascript(REPORT) { result ->
            val page = try { JSONObject(JSONTokener(result).nextValue() as String) } catch (_: Exception) { null }
            val engine = try { WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } } catch (_: Exception) { null }
            val text = buildString {
                append("Grab Pro ${BuildConfig.VERSION_NAME} page report\n")
                append("address: ${webView.url}\n")
                append("web view: $engine\n")
                append("view size: ${webView.width}x${webView.height}px, density ${activity.resources.displayMetrics.density}\n")
                append("identity: $userAgent\n")
                append("blocking on: ${adsBlocked.value} | streams seen: ${sniffer.count.value} | players seen: ${videos.value} | fullscreen: ${fullscreen.value} | private: $isPrivate\n")
                append("vpn on: ${Net.vpn.value} | playback check: ${playbackRaw.ifBlank { "nothing wrong seen" }}\n")
                if (page == null) append("page script failed: ${result?.take(200)}\n")
                else {
                    for (key in listOf("viewport", "units", "state", "html", "body", "total")) append("$key: ${page.opt(key)}\n")
                    for (key in listOf("layers", "centre", "frames")) {
                        val arr = page.optJSONArray(key) ?: continue
                        append("\n[$key]\n")
                        for (i in 0 until arr.length()) append("${arr.optString(i)}\n")
                    }
                    // What the YouTube advert script did and when. Times count from when the page began to load.
                    val ads = page.optJSONObject("ads")
                    if (ads != null) {
                        append("\n[advert timing]\n")
                        append("rules ${ads.opt("rev")} (${YouTubeAds.source}) | script ran ${if (ads.optBoolean("early")) "before the page" else "after the page had loaded"}")
                        append(" | stop adverts loading: ${Prefs.pruneYouTubeAds.value}\n")
                        append("now: ${ads.optString("state")}\n")
                        val log = ads.optJSONArray("log")
                        if (log != null) for (i in 0 until log.length()) append("${log.optString(i)}\n")
                    } else if (baseDomain(pageHost) == "youtube.com") {
                        append("\n[advert timing]\nadvert script not running on this page (skipping is off, or blocking is off for YouTube)\n")
                    }
                }
                append("\n[page errors]\n")
                synchronized(consoleLog) { consoleLog.forEach { append("$it\n") } }
                append("\n[requests blocked]\n")
                synchronized(blockedLog) { append(blockedLog.joinToString(", ")) }
                append("\n")
            }
            done(text)
        }
    }

    private fun noteBlocked(host: String?) {
        if (host == null) return
        synchronized(blockedLog) { if (blockedLog.size < 40) blockedLog.add(host) }
    }

    // ---- fullscreen video ----

    fun exitFullscreen() {
        val v = customView ?: return
        customView = null
        (v.parent as? ViewGroup)?.removeView(v)
        customCallback?.onCustomViewHidden()
        customCallback = null
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).show(WindowInsetsCompat.Type.systemBars())
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        fullscreen.value = false
    }

    private fun enterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customView != null) { callback.onCustomViewHidden(); return }
        customView = view
        customCallback = callback
        view.setBackgroundColor(Color.BLACK)
        (activity.window.decorView as ViewGroup).addView(
            view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        fullscreen.value = true
        // Turn the screen to suit the video: sideways for wide video, upright for tall.
        webView.evaluateJavascript(ASPECT) { r ->
            if (customView != null) activity.requestedOrientation =
                if (r == "false") ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    // ---- pop-ups ----

    private fun handlePopup(target: String?, userGesture: Boolean) {
        if (target == null || !target.startsWith("http")) return
        val blockingOn = AdBlock.enabled(pageHost)
        when {
            // A link the user tapped that stays on the same site: just follow it in this view.
            userGesture && (!blockingOn || sameSite(hostOf(target), pageHost)) -> webView.loadUrl(target)
            // Blocking switched off here, but the page opened a window by itself: ignore it quietly.
            !blockingOn -> Unit
            // Anything else is treated as a pop-up; the user can still choose to open it.
            else -> blocked.tryEmit(target)
        }
    }

    private inner class Client : WebViewClient() {
        override fun onPageStarted(view: WebView, u: String?, favicon: Bitmap?) {
            insecureOffer.value = null
            cosmeticSent = false
            // The page report describes the page on screen, so its logs start afresh with each page load.
            synchronized(consoleLog) { consoleLog.clear() }
            synchronized(blockedLog) { blockedLog.clear() }
            videos.value = 0
            clearPlayback()
            // A new page has a name and icon of its own, or none: never the last page's.
            if (u != startedPage) { startedPage = u.orEmpty(); title.value = ""; icon.value = null }
            setPage(u)
        }

        // Without this, one page's fault (or Android taking its memory back) would close Grab Pro, downloads and all.
        override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
            Log.w(App.TAG, "web page process gone, crashed: ${detail.didCrash()}")
            onGone?.invoke() ?: destroy()
            return true
        }

        // Fires for every address change, including ones a single-page site makes without reloading.
        override fun doUpdateVisitedHistory(view: WebView, u: String?, isReload: Boolean) {
            setPage(u)
            siteScripts()
        }

        override fun onPageCommitVisible(view: WebView, u: String?) { cosmetic() }

        override fun onReceivedSslError(view: WebView, handler: android.webkit.SslErrorHandler, error: android.net.http.SslError) {
            handler.cancel()                                  // never accept a broken certificate
            val u = error.url ?: return
            // The secure version HTTPS-only asked for has a broken certificate: offer the plain one instead.
            if (wasUpgraded(u)) insecureOffer.value = "http://" + u.removePrefix("https://")
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
            if (!request.isForMainFrame) return
            val u = request.url.toString()
            // An address made secure by HTTPS-only failed: offer the plain one, but not when the phone is just offline.
            val online = try { activity.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork != null } catch (_: Exception) { true }
            if (online && wasUpgraded(u)) insecureOffer.value = "http://" + u.removePrefix("https://")
        }

        override fun onPageFinished(view: WebView, u: String?) {
            setPage(u)
            siteScripts()
            cosmetic()
            view.title?.takeIf { it.isNotBlank() && !it.startsWith("http") }?.let { title.value = it }
            if (clearHistoryWhenLoaded) { clearHistoryWhenLoaded = false; view.clearHistory() }
            // Private mode leaves no history.
            if (!isPrivate && u != null && u.startsWith("http") && u != lastVisited) {
                lastVisited = u
                Places.visit(title.value, u)
            }
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val scheme = request.url.scheme
            // Never hand off to other apps (intent://, market:// and the like).
            if (scheme != "http" && scheme != "https") return true
            // HTTPS-only: follow a plain-http link to its secure version.
            if (request.isForMainFrame && scheme == "http") {
                val asked = request.url.toString()
                val before = wasUpgraded("https://" + asked.removePrefix("http://"))
                val safe = secure(asked)
                if (safe != asked) {
                    // The secure address has just sent us back to the plain one: asking again would go round for ever.
                    if (request.isRedirect && before) insecureOffer.value = asked else view.loadUrl(safe)
                    return true
                }
            }
            // Stop the page being dragged off to a known ad / tracker host.
            if (request.isForMainFrame && AdBlock.shouldBlock(request.url.host, pageHost)) {
                blocked.tryEmit(request.url.toString())
                return true
            }
            return false
        }

        // Runs on a background thread for every request the page makes.
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val u = request.url
            if (!request.isForMainFrame && AdBlock.shouldBlock(u.host, pageHost)) {
                noteBlocked(u.host)
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }
            val referer = request.requestHeaders?.entries?.firstOrNull { it.key.equals("Referer", true) }?.value
            sniffer.offer(u, referer ?: url.value)
            return null
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            progress.value = newProgress
            if (newProgress >= 40) siteScripts()        // get in before a pre-roll advert starts
        }

        override fun onReceivedTitle(view: WebView, t: String?) { if (!t.isNullOrBlank() && !t.startsWith("http")) title.value = t }

        override fun onReceivedIcon(view: WebView, bmp: Bitmap?) { icon.value = bmp }

        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
            val level = m.messageLevel()
            if (level == ConsoleMessage.MessageLevel.ERROR || level == ConsoleMessage.MessageLevel.WARNING) synchronized(consoleLog) {
                consoleLog.addLast("$level: ${m.message().take(220)} (${m.sourceId().takeLast(60)}:${m.lineNumber()})")
                while (consoleLog.size > 40) consoleLog.removeFirst()
            }
            return true
        }

        // Shown in place of a video that has nothing to show yet. The web view's own stand-in is a grey
        // picture of a play button; a clear one lets the player's own background show instead.
        override fun getDefaultVideoPoster(): Bitmap = BLANK_POSTER

        override fun onShowCustomView(view: View, callback: CustomViewCallback) = enterFullscreen(view, callback)

        override fun onHideCustomView() = exitFullscreen()

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            // A throwaway view whose only job is to reveal where the new window wanted to go.
            val probe = WebView(view.context)
            // In a private tab it uses the private store too, never the normal tabs' logins.
            if (profile != null) try { WebViewCompat.setProfile(probe, profile) } catch (_: Throwable) { }
            probe.webViewClient = object : WebViewClient() {
                private var done = false
                private fun take(u: String?) {
                    if (done) return
                    done = true
                    handlePopup(u, isUserGesture)
                    probe.post { probe.stopLoading(); probe.destroy() }
                }
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean { take(r.url.toString()); return true }
                override fun onPageStarted(v: WebView, u: String?, favicon: Bitmap?) = take(u)
                override fun onRenderProcessGone(v: WebView, d: android.webkit.RenderProcessGoneDetail): Boolean { done = true; v.destroy(); return true }
            }
            transport.webView = probe
            resultMsg.sendToTarget()
            return true
        }
    }

    companion object {
        const val GOOGLE = "https://www.google.com"
        const val PRIVATE_PROFILE = "private"

        /** Where the YouTube advert script runs. ("*." covers m., www., music. and so on, but not the bare name.) */
        private val YOUTUBE_ORIGINS = setOf(
            "https://youtube.com", "https://*.youtube.com",
            "https://youtube-nocookie.com", "https://*.youtube-nocookie.com",
        )

        private val BLANK_POSTER: Bitmap by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }

        /** Can this phone's web view keep a separate, disposable set of cookies for private mode? */
        fun privateModeSupported(): Boolean = try {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        } catch (_: Throwable) { false }

        /** Deletes everything private mode stored. Only possible once its web view has been destroyed. */
        fun wipePrivateData() {
            try {
                if (privateModeSupported()) ProfileStore.getInstance().deleteProfile(PRIVATE_PROFILE)
            } catch (_: Throwable) { /* still in use or never created */ }
        }

        /** Runs before every page's own scripts when the fingerprint guard is on. */
        private val GUARD = """
(function(){try{
var R=__RELAXED__,h=location.hostname.split('.'),b=h.slice(-2).join('.'),b3=h.slice(-3).join('.');
if(R.indexOf(b)>=0||R.indexOf(b3)>=0||R.indexOf(location.hostname)>=0)return;
var d=Object.defineProperty,n=Navigator.prototype;
function g(o,k,v){try{d(o,k,{get:function(){return v},configurable:true})}catch(e){}}
g(n,'hardwareConcurrency',4);g(n,'deviceMemory',4);g(n,'globalPrivacyControl',true);
try{if(n.getBattery)d(n,'getBattery',{value:undefined,configurable:true})}catch(e){}
[window.WebGLRenderingContext,window.WebGL2RenderingContext].forEach(function(C){if(!C)return;var p=C.prototype.getParameter;
C.prototype.getParameter=function(x){if(x===37445)return 'Google Inc.';if(x===37446)return 'ANGLE (Generic GPU)';return p.apply(this,arguments)}});
}catch(e){}})();
""".trimIndent()

        /** Lists what the page holds that can be saved: media addresses, pictures with their sizes, file links. */
        private val INVENTORY = """
(function(){var o={m:[],i:[],f:[]},seen={};
function abs(u){try{return new URL(u,location.href).href}catch(e){return null}}
document.querySelectorAll('video,audio,video source,audio source').forEach(function(e){var s=e.currentSrc||e.src;if(s&&s.indexOf('http')===0)o.m.push(s)});
document.querySelectorAll('img').forEach(function(e){var s=e.currentSrc||e.src;
if(e.srcset){var best=0;e.srcset.split(',').forEach(function(p){var x=p.trim().split(/\s+/),w=parseInt(x[1])||0;if(w>best){best=w;s=x[0]}})}
s=abs(s);if(!s||s.indexOf('http')!==0||seen[s])return;var w=e.naturalWidth,h=e.naturalHeight;if(w<160||h<160)return;
seen[s]=1;o.i.push({u:s,w:w,h:h,a:(e.alt||'').slice(0,80)})});
var ext=/\.(pdf|zip|rar|7z|apk|xapk|exe|dmg|iso|mp3|m4a|flac|wav|mp4|mkv|webm|mov|epub|mobi|docx?|xlsx?|pptx?|csv|txt|gz|tar)(\?|#|$)/i;
document.querySelectorAll('a[href]').forEach(function(a){var s=abs(a.getAttribute('href'));if(!s||s.indexOf('http')!==0||seen[s])return;
if(ext.test(s)||a.hasAttribute('download')){seen[s]=1;o.f.push({u:s,t:(a.textContent||'').trim().slice(0,80)})}});
return JSON.stringify(o)})()
""".trimIndent()

        private const val PROBE = "(function(){var o=[];document.querySelectorAll('video,audio,video source,audio source')" +
            ".forEach(function(e){var s=e.currentSrc||e.src;if(s&&s.indexOf('http')===0)o.push(s)});" +
            "return JSON.stringify({t:document.title,s:o})})()"

        // A player counts once it has media loaded and is big enough to be the page's content, not a decoration.
        private const val COUNT_VIDEOS = "(function(){var n=0,l=document.querySelectorAll('video');for(var i=0;i<l.length;i++){" +
            "var v=l[i],r=v.getBoundingClientRect();if((v.currentSrc||v.src)&&v.readyState>0&&r.width>=120&&r.height>=60)n++}return n})()"

        private const val ASPECT = "(function(){var l=document.querySelectorAll('video');for(var i=0;i<l.length;i++){" +
            "if(!l[i].paused&&l[i].videoWidth)return l[i].videoWidth>=l[i].videoHeight}" +
            "return l.length&&l[0].videoWidth?l[0].videoWidth>=l[0].videoHeight:true})()"

        // Hides full-screen fixed layers and pop-up boxes (never anything holding the video or most of the page)
        // and undoes the scroll lock they put on the page. Returns how many things were hidden.
        private val UNSTICK = """
(function(){var vw=innerWidth,vh=innerHeight,n=0,total=document.querySelectorAll('body *').length;
function hide(e){e.style.setProperty('display','none','important');n++}
document.querySelectorAll('dialog[open]').forEach(function(e){try{e.close()}catch(x){}hide(e)});
var all=document.querySelectorAll('body *');
for(var i=0;i<all.length;i++){var e=all[i],s=getComputedStyle(e);
if(s.display==='none'||s.visibility==='hidden')continue;
if(parseFloat(s.opacity)===0&&s.pointerEvents==='none')continue;
var role=e.getAttribute('role');
var modal=e.getAttribute('aria-modal')==='true'||role==='dialog'||role==='alertdialog';
if(s.position!=='fixed'&&!modal)continue;
var r=e.getBoundingClientRect();
if(r.width<1||r.height<1||r.right<=0||r.bottom<=0||r.left>=vw||r.top>=vh)continue;
if(!modal&&!(r.width>=vw*0.9&&r.height>=vh*0.6))continue;
if(e.querySelector('video'))continue;
var scrim=/rgba\([^)]*,\s*0?\.\d+\)/.test(s.backgroundColor);
if(!scrim&&!modal&&e.querySelectorAll('*').length>total*0.4)continue;
hide(e)}
[document.documentElement,document.body].forEach(function(e){if(!e)return;
e.style.setProperty('overflow','auto','important');e.style.setProperty('touch-action','auto','important');
if(getComputedStyle(e).position==='fixed')e.style.setProperty('position','static','important');
e.removeAttribute('inert')});
document.querySelectorAll('[inert]').forEach(function(e){e.removeAttribute('inert')});
return n})()
""".trimIndent()

        // Describes the page: viewport, scroll lock, every fixed layer and pop-up box, what sits at the centre
        // of the screen (and everything it is inside), and any embedded frames.
        private val REPORT = """
(function(){
function cs(e){var s=getComputedStyle(e);return 'overflow='+s.overflow+' position='+s.position+' height='+Math.round(e.getBoundingClientRect().height)+' class='+String(e.className).slice(0,80)}
function d(e){var s=getComputedStyle(e),r=e.getBoundingClientRect();
var c=(typeof e.className==='string'&&e.className)?'.'+e.className.trim().replace(/\s+/g,'.').slice(0,70):'';
return e.tagName.toLowerCase()+(e.id?'#'+e.id:'')+c+' at '+Math.round(r.left)+','+Math.round(r.top)+' size '+Math.round(r.width)+'x'+Math.round(r.height)
+' pos='+s.position+' z='+s.zIndex+' opacity='+s.opacity+' bg='+s.backgroundColor+' overflow='+s.overflow
+(s.transform!=='none'?' transform='+s.transform.slice(0,50):'')+(s.pointerEvents!=='auto'?' pointer='+s.pointerEvents:'')
+' | '+(e.innerText||'').replace(/\s+/g,' ').slice(0,90)}
var vw=innerWidth,vh=innerHeight,o={layers:[],centre:[],frames:[]};
o.viewport=vw+'x'+vh+' dpr='+devicePixelRatio+' visual='+(window.visualViewport?Math.round(visualViewport.width)+'x'+Math.round(visualViewport.height)+' scale='+visualViewport.scale:'n/a')+' screen='+screen.width+'x'+screen.height;
o.state='visibility='+document.visibilityState+' scrollY='+Math.round(scrollY)+' docHeight='+document.documentElement.scrollHeight+' dark='+matchMedia('(prefers-color-scheme: dark)').matches+' reducedMotion='+matchMedia('(prefers-reduced-motion: reduce)').matches;
o.html=cs(document.documentElement);o.body=cs(document.body);
var t=document.createElement('div');t.style.cssText='position:absolute;visibility:hidden;left:0;top:0;height:100vh;width:100vw';
document.body.appendChild(t);o.units='100vh='+t.offsetHeight+' 100vw='+t.offsetWidth;document.body.removeChild(t);
var all=document.querySelectorAll('body *');o.total=all.length;
for(var i=0;i<all.length&&o.layers.length<45;i++){var e=all[i],s=getComputedStyle(e);
if(s.display==='none'||s.visibility==='hidden')continue;
var role=e.getAttribute('role');
var modal=e.tagName==='DIALOG'||role==='dialog'||role==='alertdialog'||e.getAttribute('aria-modal')==='true';
if(s.position!=='fixed'&&!modal)continue;
var r=e.getBoundingClientRect();if(!modal&&r.width<vw*0.5)continue;
o.layers.push(d(e))}
var p=document.elementFromPoint(vw/2,vh/2);while(p&&o.centre.length<14){o.centre.push(d(p));p=p.parentElement}
document.querySelectorAll('iframe').forEach(function(f){if(o.frames.length<12){var r=f.getBoundingClientRect();
o.frames.push(String(f.src).slice(0,120)+' size '+Math.round(r.width)+'x'+Math.round(r.height)+' at '+Math.round(r.left)+','+Math.round(r.top))}});
try{var g=window.__grabAds;if(g)o.ads={rev:g.rev,early:g.early,state:g.state(),log:g.log}}catch(e){}
return JSON.stringify(o)})()
""".trimIndent()

        /** One spelling for addresses that mean the same page: "https://Example.com" and "https://example.com/". */
        internal fun same(u: String): String {
            val scheme = u.substringBefore("://", "")
            val rest = u.substringAfter("://").substringBefore('#')
            val end = rest.indexOfFirst { it == '/' || it == '?' }.let { if (it < 0) rest.length else it }
            val path = rest.substring(end)
            return scheme.lowercase() + "://" + rest.substring(0, end).lowercase() + if (path.startsWith("/")) path else "/$path"
        }

        /** Turns whatever was typed into an address: a full URL, a bare host, or a web search. */
        fun normalise(input: String): String {
            val t = input.trim()
            if (t.isEmpty()) return GOOGLE
            if (t.startsWith("http://") || t.startsWith("https://")) return t
            val looksLikeHost = !t.contains(' ') && t.contains('.')
            return if (looksLikeHost) "https://$t" else searchUrl(t)
        }

        /** The search engines offered in Settings, as (name, address before the search words). */
        val ENGINES = listOf(
            "Google" to "https://www.google.com/search?q=",
            "DuckDuckGo" to "https://duckduckgo.com/?q=",
            "Startpage" to "https://www.startpage.com/do/search?q=",
            "Brave Search" to "https://search.brave.com/search?q=",
            "Bing" to "https://www.bing.com/search?q=",
        )

        fun searchUrl(words: String): String = ENGINES.getOrElse(Prefs.searchEngine.value) { ENGINES[0] }.second + Uri.encode(words)

        /** The chosen search engine's home page. */
        fun searchHome(): String = ENGINES.getOrElse(Prefs.searchEngine.value) { ENGINES[0] }.second.let { u ->
            val o = Uri.parse(u); "${o.scheme}://${o.host}"
        }
    }
}
