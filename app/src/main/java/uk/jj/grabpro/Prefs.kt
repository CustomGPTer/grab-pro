package uk.jj.grabpro

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray

/**
 * Everything the Settings screen can change, plus a few remembered values. Stored on the device only, encrypted.
 * Each setting is a flow, so screens that show it update the moment it changes.
 *
 * Defaults follow what was agreed for Grab Pro: features that are safe and useful start on; anything that
 * hides files, contacts an outside server or limits downloads starts off and is the user's choice.
 */
object Prefs {
    private var sp: SharedPreferences? = null
    private var positions: SharedPreferences? = null

    class Bool internal constructor(private val key: String, def: Boolean) {
        val flow = MutableStateFlow(def)
        var value: Boolean
            get() = flow.value
            set(v) { flow.value = v; sp?.edit()?.putBoolean(key, v)?.apply() }
        internal fun load(s: SharedPreferences) { flow.value = s.getBoolean(key, flow.value) }
    }

    class Num internal constructor(private val key: String, def: Int) {
        val flow = MutableStateFlow(def)
        var value: Int
            get() = flow.value
            set(v) { flow.value = v; sp?.edit()?.putInt(key, v)?.apply() }
        internal fun load(s: SharedPreferences) { flow.value = s.getInt(key, flow.value) }
    }

    class Str internal constructor(private val key: String, def: String) {
        val flow = MutableStateFlow(def)
        var value: String
            get() = flow.value
            set(v) { flow.value = v; sp?.edit()?.putString(key, v)?.apply() }
        internal fun load(s: SharedPreferences) { flow.value = s.getString(key, flow.value) ?: flow.value }
    }

    // ---- downloads ----
    val parallel = Num("parallel", 2)                      // downloads running at once, 1 to 3
    val wifiOnly = Bool("wifi_only", false)
    val chargingOnly = Bool("charging_only", false)
    val askQuality = Bool("ask_quality", true)             // off = always take best quality without asking
    val privateByDefault = Bool("private_default", false)  // tick "Save privately" by default
    val subtitles = Bool("subtitles", true)                // save subtitles inside the video when the site has them
    val coverArt = Bool("cover_art", true)                 // cover picture and title/artist on audio files
    val offerCopied = Bool("offer_copied", true)           // offer to download a link copied in another app
    val turbo = Num("turbo", TURBO_AUTO)                   // faster downloads: parts fetched side by side
    val speedLimit = Num("speed_limit", 0)                 // index into SPEED_LIMITS (0 = no limit)
    val windowOn = Bool("window_on", false)                // only download between two times
    val windowStart = Num("window_start", 1)               // hour of day, 0-23
    val windowEnd = Num("window_end", 7)
    val useLogin = Bool("use_login", true)                 // signed-in downloads: pass the browser's login for the site
    val nameTemplate = Num("name_template", NAME_TITLE)
    val sortBySite = Bool("sort_by_site", false)           // Movies/Grab Pro/<site>/...
    val customFolder = Str("custom_folder", "")            // a folder the user picked (content tree), or "" for the standard ones
    val duplicateWarn = Bool("duplicate_warn", true)
    val sponsorSkip = Bool("sponsor_skip", false)          // cut sponsor segments out of downloaded videos (asks an outside service)
    val sponsorWide = Bool("sponsor_wide", false)          // also cut self-promotion and "subscribe" reminders

    // ---- subscriptions ----
    val subsEvery = Num("subs_every", 1)                   // index into Subs.EVERY_HOURS (6 hours)
    val subsWifi = Bool("subs_wifi", true)                 // check and download subscriptions only on Wi-Fi
    val subsCharging = Bool("subs_charging", true)         // ... and only while charging

    // ---- library and editor ----
    val librarySort = Num("library_sort", 0)               // 0 newest, 1 oldest, 2 name, 3 biggest
    val editFast = Bool("edit_fast", true)                 // trims cut at key frames without re-encoding

    // ---- help ----
    val helpSeen = Bool("help_seen", false)                // the first-open walkthrough has been shown

    // ---- privacy and network ----
    val vpnWarn = Bool("vpn_warn", true)
    val vpnPause = Bool("vpn_pause", false)                // pause downloads if the VPN drops
    val strict = Bool("strict", true)                      // master switch for the strict browser protections
    val httpsOnly = Bool("https_only", true)
    val blockThirdPartyCookies = Bool("block_3p_cookies", true)
    val fingerprint = Bool("fingerprint", true)            // trims what a page can learn about the phone

    // ---- browser ----
    val startPage = Num("start_page", START_HOME)
    val searchEngine = Num("search_engine", 0)             // index into Browser.ENGINES
    val adBlock = Bool("ad_block", true)
    val cosmetic = Bool("cosmetic", true)                  // hide the empty boxes adverts leave behind
    val filtersAuto = Bool("filters_auto", true)           // refresh the blocking lists from GitHub once a day
    val skipYouTubeAds = Bool("skip_youtube_ads", true)
    val pruneYouTubeAds = Bool("prune_youtube_ads", true)  // stop adverts being lined up at all; off = only skip them

    // ---- download engine ----
    val engineAuto = Bool("engine_auto", true)
    val engineChannel = Num("engine_channel", CHANNEL_STABLE)

    // ---- app lock and vault ----
    val lockOn = Bool("lock_on", false)
    val lockType = Str("lock_type", "pin")                 // "pin" or "password"
    val lockLen = Num("lock_len", 4)                       // digits in the PIN, so the pad knows when to try it
    val lockBio = Bool("lock_bio", false)                  // fingerprint unlock
    val lockAfter = Num("lock_after", 1)                   // index into LOCK_AFTER
    val autoSeal = Bool("auto_seal", false)                // seal finished downloads into the vault (optional, off)
    val hideRecents = Bool("hide_recents", true)           // with the lock on: no screenshots, blank in recent apps
    val lockOffered = Bool("lock_offered", false)          // the "protect Grab Pro?" card has been shown

    // ---- player ----
    val subtitleSize = Num("subtitle_size", 1)             // small, normal, large, huge
    val subtitleBox = Bool("subtitle_box", true)           // dark box behind subtitles
    val bgAudio = Bool("bg_audio", false)                  // keep playing the sound when the player is left

    // ---- look ----
    val theme = Num("theme", THEME_FOLLOW)
    val buttonColour = Num("button_colour", BUTTON_RED)
    /** Bumped when the Download button's saved position is reset, so the button moves back at once. */
    val buttonReset = MutableStateFlow(0)

    const val START_HOME = 0
    const val START_GOOGLE = 1
    const val START_LAST = 2
    const val THEME_FOLLOW = 0
    const val THEME_DARK = 1
    const val THEME_LIGHT = 2
    const val BUTTON_RED = 0
    const val BUTTON_GREEN = 1
    const val BUTTON_GOLD = 2
    const val TURBO_AUTO = 0
    const val TURBO_MAX = 1
    const val TURBO_OFF = 2
    const val NAME_TITLE = 0
    const val NAME_TITLE_SITE = 1
    const val NAME_DATE_TITLE = 2
    const val NAME_SITE_TITLE = 3
    const val CHANNEL_STABLE = 0
    const val CHANNEL_NIGHTLY = 1

    /** How long Grab Pro stays unlocked after you leave it, in seconds. */
    val LOCK_AFTER = listOf(0, 30, 60, 300)

    /** Speed limits offered, in MB a second. 0 = no limit. */
    val SPEED_LIMITS = listOf(0, 1, 2, 5, 10, 20)

    private val bools = listOf(
        wifiOnly, chargingOnly, askQuality, privateByDefault, subtitles, coverArt, offerCopied, windowOn, useLogin, sortBySite,
        duplicateWarn, vpnWarn, vpnPause, strict, httpsOnly, blockThirdPartyCookies, fingerprint, adBlock, cosmetic, filtersAuto,
        skipYouTubeAds, pruneYouTubeAds, engineAuto, lockOn, lockBio, autoSeal, hideRecents, lockOffered, subtitleBox, bgAudio,
        sponsorSkip, sponsorWide, subsWifi, subsCharging, editFast, helpSeen,
    )
    private val nums = listOf(parallel, turbo, speedLimit, windowStart, windowEnd, nameTemplate, startPage, searchEngine, engineChannel, theme, buttonColour, lockLen, lockAfter, subtitleSize, subsEvery, librarySort)
    private val strs = listOf(customFolder, lockType)

    fun init(ctx: Context) {
        // Settings and play positions are kept encrypted (see SecurePrefs), with a key sealed by the phone's security chip.
        val s = uk.jj.grabpro.secure.SecurePrefs.open(ctx, "grabpro")
        sp = s
        positions = uk.jj.grabpro.secure.SecurePrefs.open(ctx, "positions")
        bools.forEach { it.load(s) }
        nums.forEach { it.load(s) }
        strs.forEach { it.load(s) }
    }

    // ---- remembered values (not shown as settings) ----

    private fun long(key: String) = sp?.getLong(key, 0L) ?: 0L
    private fun putLong(key: String, v: Long) { sp?.edit()?.putLong(key, v)?.apply() }

    /** When the download engine last checked for an update (epoch millis). */
    var lastEngineCheck: Long
        get() = long("engine_check")
        set(v) = putLong("engine_check", v)

    /** When Grab Pro last asked for newer YouTube advert rules (epoch millis). */
    var lastRulesCheck: Long
        get() = long("rules_check")
        set(v) = putLong("rules_check", v)

    /** When the blocking lists were last refreshed (epoch millis). */
    var lastFiltersCheck: Long
        get() = long("filters_check")
        set(v) = putLong("filters_check", v)

    /** Version of the engine kept back for "Go back to the previous engine", or "" if there is none. */
    var engineBackup: String
        get() = sp?.getString("engine_backup", "") ?: ""
        set(v) { sp?.edit()?.putString("engine_backup", v)?.apply() }

    private fun set(key: String): Set<String> = sp?.getStringSet(key, emptySet())?.toSet() ?: emptySet()
    private fun putSet(key: String, v: Set<String>) { sp?.edit()?.putStringSet(key, v)?.apply() }

    /** Sites (base domains) where the user switched ad and pop-up blocking off. */
    var adblockOff: Set<String>
        get() = set("adblock_off")
        set(v) = putSet("adblock_off", v)

    /** First-use tips already dismissed with "Got it". */
    var tipsSeen: Set<String>
        get() = set("tips_seen")
        set(v) = putSet("tips_seen", v)

    /** Sites where the strict protections are relaxed (third-party cookies, HTTPS-only, fingerprint guard). */
    var relaxedSites: Set<String>
        get() = set("relaxed_sites")
        set(v) = putSet("relaxed_sites", v)

    /** Sites always opened as the desktop version. */
    var desktopSites: Set<String>
        get() = set("desktop_sites")
        set(v) = putSet("desktop_sites", v)

    /** The normal tabs' pages (a JSON list) and which one was showing, so tabs come back next time. */
    var savedTabs: String
        get() = sp?.getString("tabs", "[]") ?: "[]"
        set(v) { sp?.edit()?.putString("tabs", v)?.apply() }
    var savedTabIndex: Int
        get() = sp?.getInt("tab_index", 0) ?: 0
        set(v) { sp?.edit()?.putInt("tab_index", v)?.apply() }

    /** The page that was open last, for "open on the last page". */
    var lastUrl: String
        get() = sp?.getString("last_url", "") ?: ""
        set(v) { sp?.edit()?.putString("last_url", v)?.apply() }

    /** The quality picked last time, highlighted on the next sheet: a resolution (0 = highest) or an audio format. */
    var lastRes: Int
        get() = sp?.getInt("last_res", 0) ?: 0
        set(v) { sp?.edit()?.putInt("last_res", v)?.apply() }
    var lastAudio: String
        get() = sp?.getString("last_audio", "") ?: ""
        set(v) { sp?.edit()?.putString("last_audio", v)?.apply() }

    /** Timestamp of the clipboard entry Grab Pro last looked at, so the same copied link is offered only once. */
    var lastClipStamp: Long
        get() = long("clip_stamp")
        set(v) = putLong("clip_stamp", v)

    /** Where the Download button was left, as a fraction of the page area (below 0 = not moved yet). */
    var buttonX: Float
        get() = sp?.getFloat("button_x", -1f) ?: -1f
        set(v) { sp?.edit()?.putFloat("button_x", v)?.apply() }
    var buttonY: Float
        get() = sp?.getFloat("button_y", -1f) ?: -1f
        set(v) { sp?.edit()?.putFloat("button_y", v)?.apply() }

    fun resetButton() {
        buttonX = -1f
        buttonY = -1f
        buttonReset.value++
    }

    /** Where playback of a file stopped, so the built-in player can carry on from there. */
    fun playPosition(file: String): Long = positions?.getLong(file, 0L) ?: 0L

    fun setPlayPosition(file: String, ms: Long, duration: Long = 0) {
        val e = positions?.edit() ?: return
        if (ms > 0) e.putLong(file, ms) else e.remove(file)
        if (ms > 0 && duration > 0) e.putLong("d:$file", duration) else if (ms <= 0) e.remove("d:$file")
        if (ms > 0) e.putLong("t:$file", System.currentTimeMillis()) else e.remove("t:$file")
        e.apply()
    }

    /** Length of a file the player has seen, or 0. */
    fun playDuration(file: String): Long = positions?.getLong("d:$file", 0L) ?: 0L

    /** Files part-watched, most recently watched first: address to (position, length). */
    fun partWatched(): List<Pair<String, Pair<Long, Long>>> {
        val all = positions?.all ?: return emptyList()
        return all.keys.filter { !it.startsWith("d:") && !it.startsWith("t:") }.mapNotNull { k ->
            val pos = all[k] as? Long ?: return@mapNotNull null
            Triple(k, pos to ((all["d:$k"] as? Long) ?: 0L), (all["t:$k"] as? Long) ?: 0L)
        }.sortedByDescending { it.third }.map { it.first to it.second }
    }

    /** Every setting, for the encrypted backup. Remembered positions, tabs and keys are left out. */
    fun export(): org.json.JSONObject = org.json.JSONObject().apply {
        val s = sp ?: return@apply
        val skip = setOf("lock_on", "lock_bio", "lock_type", "lock_len", "lock_offered", "auto_seal", "engine_check", "rules_check",
            "filters_check", "engine_backup", "tabs", "tab_index", "last_url", "clip_stamp", "button_x", "button_y", "custom_folder")
        for ((k, v) in s.all) {
            if (k in skip) continue
            when (v) {
                is Boolean, is Int, is Long, is Float, is String -> put(k, JSONArray().put(v::class.simpleName).put(v))
                is Set<*> -> put(k, JSONArray().put("Set").put(JSONArray(v.map { it.toString() })))
            }
        }
    }

    /** Puts settings from a backup back. Unknown or wrongly typed entries are ignored. */
    fun import(o: org.json.JSONObject) {
        val s = sp ?: return
        val e = s.edit()
        for (k in o.keys()) {
            val a = o.optJSONArray(k) ?: continue
            when (a.optString(0)) {
                "Boolean" -> e.putBoolean(k, a.optBoolean(1))
                "Int" -> e.putInt(k, a.optInt(1))
                "Long" -> e.putLong(k, a.optLong(1))
                "Float" -> e.putFloat(k, a.optDouble(1).toFloat())
                "String" -> e.putString(k, a.optString(1))
                "Set" -> a.optJSONArray(1)?.let { arr -> e.putStringSet(k, (0 until arr.length()).map { arr.optString(it) }.toSet()) }
            }
        }
        e.commit()
        bools.forEach { it.load(s) }
        nums.forEach { it.load(s) }
        strs.forEach { it.load(s) }
    }
}
