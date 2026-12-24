package uk.jj.grabpro

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import org.json.JSONArray

/**
 * The browser's tabs. Each tab is its own [Browser] with its own page history. Private tabs share one
 * separate, throwaway store of cookies and logins, wiped as soon as the last private tab is closed.
 * Normal tabs are remembered between visits; a remembered tab only loads its page when it is first shown.
 */
class Tabs(private val activity: ComponentActivity) {
    val list = mutableStateListOf<Browser>()
    var index by mutableIntStateOf(0)
        private set

    /** Pages waiting to be loaded the first time their tab is shown. */
    private val pending = HashMap<Browser, String>()

    val current: Browser get() = list[index.coerceIn(0, list.lastIndex)]
    val privateCount: Int get() = list.count { it.isPrivate }

    /**
     * Brings back the remembered tabs when [remembered] is true and there are some; otherwise opens one tab
     * on [start] (null = Grab Pro's home page).
     */
    fun restore(remembered: Boolean, start: String?) {
        val saved = try { JSONArray(Prefs.savedTabs) } catch (_: Exception) { JSONArray() }
        val urls = if (!remembered) emptyList() else (0 until saved.length()).map { saved.optString(it) }.filter { it.startsWith("http") }.take(MAX)
        if (urls.isEmpty()) {
            list += make(start, false)
        } else {
            for (u in urls) {
                val b = make(null, false)
                b.url.value = u
                pending[b] = u
                list += b
            }
            index = Prefs.savedTabIndex.coerceIn(0, list.lastIndex)
            showPending()
        }
    }

    private fun showPending() {
        val b = current
        pending.remove(b)?.let { b.load(it) }
    }

    /** Grab Pro is in front again: the current tab carries on, or loads if its page was lost meanwhile. */
    fun wake() {
        showPending()
        current.resume()
    }

    private var lastGone = 0L

    /**
     * A tab's web page ended without warning. Its web view can't be used again, so the tab gets a new one on the same
     * page: at once if it is being looked at, otherwise when it next is. A page that does it again straight away is
     * left on the home page rather than tried for ever.
     */
    private fun replace(old: Browser) {
        val i = list.indexOf(old)
        if (i < 0) { old.destroy(); return }
        val page = pending.remove(old) ?: old.url.value
        val home = old.home.value
        val fresh = try { make(null, old.isPrivate) } catch (_: Throwable) { null }
        if (fresh == null) { old.destroy(); return }
        if (old.isPrivate) Cookies.privateJar = fresh.cookieJar
        list[i] = fresh
        old.destroy()
        if (home || !page.startsWith("http")) return
        fresh.url.value = page
        // Android ends the pages of every tab together: only the one on screen is opened again now.
        if (fresh !== current) { pending[fresh] = page; return }
        val now = android.os.SystemClock.elapsedRealtime()
        val again = lastGone > 0 && now - lastGone < 15_000
        lastGone = now
        when {
            again -> AppLock.notes.value = "That page keeps stopping, so it was closed"
            !activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) -> pending[fresh] = page
            else -> { fresh.load(page); AppLock.notes.value = "That page stopped working, so it was opened again" }
        }
    }

    private fun make(url: String?, private: Boolean): Browser =
        Browser(activity, url, if (private) Browser.PRIVATE_PROFILE else null).also { b -> b.onGone = { replace(b) } }

    /** Opens a new tab and switches to it. Returns null if the tab limit is reached. */
    fun open(url: String?, private: Boolean = false): Browser? {
        if (list.size >= MAX) return null
        if (private && !Browser.privateModeSupported()) return null
        val b = try {
            make(url, private)
        } catch (e: Throwable) {
            return null
        }
        if (private) Cookies.privateJar = b.cookieJar
        current.pause()
        list += b
        index = list.lastIndex
        save()
        return b
    }

    fun select(i: Int) {
        if (i !in list.indices || i == index) return
        current.pause()
        index = i
        showPending()
        current.resume()
        save()
    }

    fun close(i: Int) {
        if (i !in list.indices) return
        val b = list[i]
        pending.remove(b)
        val wasPrivate = b.isPrivate
        if (list.size == 1) {
            // Never leave the browser without a tab: the last one goes back to the home page instead.
            if (wasPrivate) {
                list[0] = make(null, false)
                b.destroy()
                afterPrivateClosed()
            } else b.goHome()
            index = 0
            save()
            return
        }
        list.removeAt(i)
        b.destroy()
        if (index >= list.size) index = list.lastIndex else if (i < index) index--
        showPending()
        current.resume()
        if (wasPrivate) afterPrivateClosed()
        save()
    }

    /** Closes every private tab (and wipes their cookies). */
    fun closePrivate() {
        for (i in list.indices.reversed()) if (list[i].isPrivate) close(i)
    }

    private fun afterPrivateClosed() {
        if (list.none { it.isPrivate }) {
            Cookies.privateJar = null
            // Its data can only be deleted once its web views have fully gone, so try now and again shortly after.
            for (delay in longArrayOf(0, 400, 2000)) activity.window.decorView.postDelayed({
                if (list.none { it.isPrivate }) Browser.wipePrivateData()
            }, delay)
        } else Cookies.privateJar = list.first { it.isPrivate }.cookieJar
    }

    /** Remembers the normal tabs' pages (never private ones), and which was showing among those remembered. */
    fun save() {
        val normal = list.filter { !it.isPrivate && it.url.value.startsWith("http") }
        Prefs.savedTabs = JSONArray(normal.map { it.url.value }).toString()
        Prefs.savedTabIndex = normal.indexOf(current).coerceAtLeast(0)
    }

    /** Clears what the browser holds, including the pages of remembered tabs that haven't been opened yet. */
    fun clearData() {
        pending.clear()
        list.forEach { it.clearData() }
        save()
    }

    fun pauseAll() = list.forEach { it.pause() }

    fun destroyAll() {
        list.forEach { it.destroy() }
        list.clear()
        Cookies.privateJar = null
        Browser.wipePrivateData()
    }

    companion object {
        const val MAX = 12
    }
}
