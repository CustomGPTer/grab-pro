package uk.jj.grabpro

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Arrays
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

/**
 * Advert and tracker blocking for the in-app browser.
 *
 * Three lists, built from EasyList, EasyPrivacy and the StevenBlack hosts list by tools/build_filters.py:
 *  - hosts:    requests to these hosts (or any sub-domain) from another site are stopped
 *  - allow:    hosts that are never stopped (the lists' own exceptions)
 *  - cosmetic: page elements hidden after the advert inside them was blocked, on every site or on named sites
 *
 * A copy ships inside the app. Once a day (a setting) a fresher copy is fetched from Grab Pro's GitHub page,
 * checked, and used from then on. Hosts are held as sorted 64-bit hashes: ~170,000 of them cost about
 * 1.4 MB of memory and a lookup is a handful of binary searches.
 */
object AdBlock {
    @Volatile private var table = LongArray(0)
    @Volatile private var allow = LongArray(0)
    @Volatile private var off: Set<String> = emptySet()
    @Volatile private var genericCss = ""
    @Volatile private var siteRules: Map<String, List<String>> = emptyMap()

    /** Number of hosts on the list, and when the lists in use were made, for Settings. */
    val count = MutableStateFlow(0)
    val listDate = MutableStateFlow("built in")

    private const val BASE = "https://raw.githubusercontent.com/CustomGPTer/grab-pro/filters/"
    private const val DAY = 24 * 60 * 60 * 1000L

    fun init(ctx: Context) {
        off = Prefs.adblockOff
        thread(name = "adblock-load", isDaemon = true) {
            try {
                loadAll(ctx)
            } catch (e: Exception) {
                Log.w(App.TAG, "blocklist load failed", e)
            }
            loaded = true
            if (due()) try { refresh(ctx) } catch (e: Exception) { Log.w(App.TAG, "blocklist refresh: ${e.message}") }
        }
    }

    @Volatile private var loaded = false
    private fun due() = Prefs.filtersAuto.value && System.currentTimeMillis() - Prefs.lastFiltersCheck >= DAY

    /** Called each time Grab Pro comes to the front: Android can keep it alive for days, and "daily" has to hold then too. */
    fun checkDaily(ctx: Context) {
        if (loaded && due()) thread(name = "adblock-refresh", isDaemon = true) {
            try { if (due()) refresh(ctx) } catch (e: Exception) { Log.w(App.TAG, "blocklist refresh: ${e.message}") }
        }
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "filters")

    /** Downloaded lists if there is a complete, valid set; otherwise the copy built into the app. */
    private fun loadAll(ctx: Context) {
        val d = dir(ctx)
        val fresh = listOf("hosts.txt", "allow.txt", "cosmetic.txt").all { File(d, it).isFile }
        fun open(name: String): InputStream = if (fresh) File(d, name).inputStream() else ctx.assets.open(name)
        try {
            apply(open("hosts.txt"), open("allow.txt"), open("cosmetic.txt"))
            listDate.value = if (fresh) File(d, "version.txt").takeIf { it.isFile }?.readText()?.trim() ?: "downloaded" else "built in"
        } catch (e: Exception) {
            if (!fresh) throw e
            Log.w(App.TAG, "downloaded lists unreadable, using the built-in ones", e)
            d.deleteRecursively()
            apply(ctx.assets.open("hosts.txt"), ctx.assets.open("allow.txt"), ctx.assets.open("cosmetic.txt"))
            listDate.value = "built in"
        }
    }

    private fun apply(hosts: InputStream, allowIn: InputStream, cosmetic: InputStream) {
        val t = hosts.bufferedReader().use { readHosts(it, "hosts") }
        val a = allowIn.bufferedReader().use { readHosts(it, "allow") }
        val (g, s) = cosmetic.bufferedReader().use { readCosmetic(it) }
        table = t
        allow = a
        genericCss = g
        siteRules = s
        count.value = t.size
    }

    /** Reads a host list: a "#grabpro <kind> <count>" header, then one host per line. Throws if it is not one. */
    internal fun readHosts(r: BufferedReader, kind: String): LongArray {
        val n = header(r.readLine(), kind)
        val t = LongArray(n)
        var i = 0
        while (i < n) {
            val line = r.readLine() ?: break
            if (line.isNotBlank()) t[i++] = hash(line.trim(), 0)
        }
        if (i != n) throw IllegalStateException("$kind list is cut short ($i of $n)")
        Arrays.sort(t)
        return t
    }

    /** Loads lists straight from files, for the unit tests. */
    internal fun loadForTest(hosts: File, allowList: File) {
        table = hosts.bufferedReader().use { readHosts(it, "hosts") }
        allow = allowList.bufferedReader().use { readHosts(it, "allow") }
    }

    /** Generic selectors become one style sheet; site selectors are kept per domain. */
    internal fun readCosmetic(r: BufferedReader): Pair<String, Map<String, List<String>>> {
        val n = header(r.readLine(), "cosmetic")
        val generic = ArrayList<String>()
        val sites = HashMap<String, MutableList<String>>()
        var i = 0
        while (i < n) {
            val line = r.readLine() ?: break
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            i++
            val sel = line.substring(tab + 1)
            val domains = line.substring(0, tab)
            if (domains == "*") generic += sel
            else domains.split(',').forEach { sites.getOrPut(it) { ArrayList() } += sel }
        }
        if (i != n) throw IllegalStateException("cosmetic list is cut short ($i of $n)")
        return css(generic) to sites
    }

    private fun header(line: String?, kind: String): Int {
        val parts = line?.trim()?.split(' ') ?: emptyList()
        if (parts.size != 3 || parts[0] != "#grabpro" || parts[1] != kind) throw IllegalStateException("not a $kind list")
        return parts[2].toIntOrNull()?.takeIf { it in 0..2_000_000 } ?: throw IllegalStateException("bad $kind count")
    }

    /** Selectors in batches of 200, so one the web view cannot parse only loses its own batch. */
    private fun css(selectors: List<String>): String =
        selectors.chunked(200).joinToString("\n") { it.joinToString(",") + "{display:none!important}" }

    private fun hash(s: CharSequence, from: Int): Long {
        var x = 0xcbf29ce484222325UL.toLong()
        for (i in from until s.length) {
            x = x xor s[i].lowercaseChar().code.toLong()
            x *= 0x100000001b3L
        }
        return x
    }

    private fun onList(list: LongArray, host: String?): Boolean {
        if (host.isNullOrEmpty() || list.isEmpty()) return false
        var i = 0
        while (true) {
            if (Arrays.binarySearch(list, hash(host, i)) >= 0) return true
            val dot = host.indexOf('.', i)
            if (dot < 0 || host.indexOf('.', dot + 1) < 0) return false   // never test a bare top-level suffix
            i = dot + 1
        }
    }

    /** True if the host, or any parent domain of it, is on the block list and not on the allow list. */
    fun isBlocked(host: String?): Boolean = onList(table, host) && !onList(allow, host)

    /** Is blocking switched on for the site currently being viewed? */
    fun enabled(pageHost: String?): Boolean = Prefs.adBlock.value && baseDomain(pageHost) !in off

    /** Block a request? Never blocks the site's own hosts, only third parties on the list. */
    fun shouldBlock(requestHost: String?, pageHost: String?): Boolean =
        enabled(pageHost) && !sameSite(requestHost, pageHost) && isBlocked(requestHost)

    /** Flip blocking for one site. Returns the new state (true = blocking on). */
    fun toggle(pageHost: String?): Boolean {
        val key = baseDomain(pageHost)
        if (key.isEmpty()) return true
        val next = if (key in off) off - key else off + key
        off = next
        Prefs.adblockOff = next
        return key !in next
    }

    /**
     * The script that hides leftover advert boxes on this page, or null if there is nothing to hide.
     * Site rules apply to the page's host and every parent domain of it.
     */
    fun cosmeticScript(pageHost: String?): String? {
        if (!Prefs.cosmetic.value || !enabled(pageHost) || pageHost == null) return null
        val own = ArrayList<String>()
        var h: String = pageHost.lowercase()
        while (true) {
            siteRules[h]?.let { own += it }
            val dot = h.indexOf('.')
            if (dot < 0 || h.indexOf('.', dot + 1) < 0) break
            h = h.substring(dot + 1)
        }
        val sheet = genericCss + if (own.isEmpty()) "" else "\n" + css(own)
        if (sheet.isBlank()) return null
        val quoted = org.json.JSONObject.quote(sheet)
        return "(function(){if(document.getElementById('__gp_cf'))return;var s=document.createElement('style');s.id='__gp_cf';" +
            "s.textContent=$quoted;(document.head||document.documentElement).appendChild(s)})()"
    }

    /**
     * Fetches fresher lists if Grab Pro's GitHub page has newer ones. Checks a small version file first,
     * so nothing large is downloaded when nothing has changed. Every list must read back cleanly before
     * any of them replaces the ones in use.
     */
    @Synchronized fun refresh(ctx: Context): String {
        val version = String(get(BASE + "version.txt"), Charsets.UTF_8).trim()
        Prefs.lastFiltersCheck = System.currentTimeMillis()
        if (version.isBlank() || version.length > 40) return "Couldn't read the blocking lists' version"
        if (version == listDate.value) return "Blocking lists are up to date ($version)"
        val tmp = File(ctx.cacheDir, "filters-new").apply { deleteRecursively(); mkdirs() }
        try {
            for (name in listOf("hosts.txt", "allow.txt", "cosmetic.txt")) {
                val bytes = get(BASE + name + ".gz")
                File(tmp, name).outputStream().use { out -> GZIPInputStream(bytes.inputStream()).use { it.copyTo(out) } }
            }
            // Read them all before swapping, so a broken download never replaces working lists.
            File(tmp, "hosts.txt").bufferedReader().use { readHosts(it, "hosts") }
            File(tmp, "allow.txt").bufferedReader().use { readHosts(it, "allow") }
            File(tmp, "cosmetic.txt").bufferedReader().use { readCosmetic(it) }
            File(tmp, "version.txt").writeText(version)
            val d = dir(ctx)
            d.deleteRecursively()
            if (!tmp.renameTo(d)) { tmp.copyRecursively(d, overwrite = true); tmp.deleteRecursively() }
            loadAll(ctx)
            return "Blocking lists updated ($version)"
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 30_000
        try {
            check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }
}
