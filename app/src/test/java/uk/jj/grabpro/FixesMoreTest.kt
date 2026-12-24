package uk.jj.grabpro

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import uk.jj.grabpro.edit.MediaInfo
import uk.jj.grabpro.edit.Op
import uk.jj.grabpro.edit.Recipes
import uk.jj.grabpro.edit.endAt
import uk.jj.grabpro.edit.startAt
import uk.jj.grabpro.secure.Argon2
import uk.jj.grabpro.secure.Keyring
import uk.jj.grabpro.secure.SealBox
import uk.jj.grabpro.secure.Vault
import java.io.File

/** Version 1.0.6: fixes that needed a new function, so these can't be run against 1.0.5. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FixesMoreTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext<Application>()

    @Before fun setUp() {
        Prefs.init(ctx); AppLock.init(ctx); DownloadStore.init(ctx); Downloads.init(ctx); Shelves.init(ctx)
        Keyring.testKdf = listOf(Argon2.Params(256, 1, 1))
        Prefs.turbo.value = Prefs.TURBO_OFF; Net.wifi.value = true; Net.charging.value = true
        ShadowStatFs.registerStats(tmpRoot(ctx), 100_000_000, 100_000_000, 100_000_000)
    }

    @After fun tidy() {
        DownloadStore.tasks.value.forEach { DownloadStore.remove(it.id) }
        Prefs.wifiOnly.value = false; Prefs.windowOn.value = false
        try { Vault.wipe(ctx) } catch (_: Exception) { }
        AppLock.turnOff(); Keyring.destroy(); Subs.list.value = emptyList()
    }

    private fun until(ms: Long = 15_000, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); if (ok()) return true; Thread.sleep(20) }
        return ok()
    }

    @Test fun gp06_aRunningDownloadStopsWhenWifiGoesAndCarriesOnWhenItIsBack() {
        val body = ByteArray(400_000)
        TestServer { q, out -> TestServer.file(body, q, out, 2_000, 60) }.use { s ->
            Prefs.wifiOnly.value = true
            DownloadStore.add(listOf(Task(id = "gp06", url = s.url + "/a.zip", title = "a", kind = Kind.FILE, privateFile = true)))
            Downloads.pump()
            assertTrue(until { (DownloadStore.get("gp06")?.doneBytes ?: 0) > 0 })
            Net.wifi.value = false; Downloads.rulesChanged(ctx)
            assertEquals("carried on over mobile data", Status.QUEUED, DownloadStore.get("gp06")?.status)
            until(1500) { false }
            assertEquals(Status.QUEUED, DownloadStore.get("gp06")?.status)
            Net.wifi.value = true; Downloads.rulesChanged(ctx); Downloads.pump()
            assertTrue(until { DownloadStore.get("gp06")?.status == Status.RUNNING })
            Downloads.cancel(ctx, "gp06"); until(1500) { false }
        }
    }

    @Test fun gp06_everyRuleIsWatched() {
        Downloads.watchRules(ctx); Thread.sleep(300)
        DownloadStore.add(listOf(Task(id = "gp06b", url = "https://example.com", title = "a", status = Status.RUNNING)))
        Net.wifi.value = false
        assertTrue(until(1000) { true }); assertEquals(Status.RUNNING, DownloadStore.get("gp06b")?.status)      // no rule against it
        Prefs.wifiOnly.value = true
        assertTrue("switching the rule on did nothing", until(5_000) { DownloadStore.get("gp06b")?.status == Status.QUEUED })
    }

    @Test fun gp07_startHereAndEndHereAreSafeWhereverTheHandlesAre() {
        // What 1.0.5 worked out, with both handles at the same end: it threw.
        assertNotNull(runCatching { (0.5f).coerceIn(0f, 0f - 0.001f) }.exceptionOrNull())
        assertNotNull(runCatching { (0.5f).coerceIn(1f + 0.001f, 1f) }.exceptionOrNull())
        for (r in listOf(0f..0f, 1f..1f, 0f..1f, 0.3f..0.3f, 0.2f..0.8f)) for (at in listOf(0f, 0.0005f, 0.5f, 1f, 1.2f)) for (x in listOf(startAt(r, at), endAt(r, at))) {
            assertTrue("$r at $at gave $x", x.start >= 0f && x.endInclusive <= 1f && x.start < x.endInclusive)
        }
        assertEquals(0.5f..0.8f, startAt(0.2f..0.8f, 0.5f)); assertEquals(0.2f..0.5f, endAt(0.2f..0.8f, 0.5f))
    }

    @Test fun gp09_filesAreSavedAsWhatTheyAreWhateverTheServerCallsThem() {
        val types = mapOf("jpg" to "image/jpeg", "mp4" to "video/mp4", "zip" to "application/zip", "apk" to "application/vnd.android.package-archive", "pdf" to "application/pdf", "ogg" to "application/ogg")
        fun m(name: String, shelf: Library.Shelf, said: String?) = Library.mimeFor(name, shelf, said) { types[it] }
        assertEquals("image/jpeg", m("a.jpg", Library.Shelf.IMAGE, "binary/octet-stream"))
        assertEquals("video/mp4", m("a.mp4", Library.Shelf.VIDEO, "application/x-download"))
        assertEquals("application/vnd.android.package-archive", m("a.apk", Library.Shelf.FILE, "application/zip"))
        assertEquals("application/octet-stream", m("a.srt", Library.Shelf.FILE, "text/plain; charset=utf-8"))
        assertEquals("application/pdf", m("report", Library.Shelf.FILE, "application/pdf; charset=binary"))
        assertEquals("audio/ogg", m("a.ogg", Library.Shelf.AUDIO, null))
        assertEquals("image/avif", m("a.avif", Library.Shelf.IMAGE, "text/plain"))
    }

    @Test fun gp14_aDownloadFollowsItsFileWhenItIsRenamedMovedOrSealed() {
        val f = File(Library.privateDir(ctx), "clip.mp4").apply { writeBytes(ByteArray(5000)) }
        val uri = Uri.fromFile(f).toString()
        DownloadStore.add(listOf(Task(id = "gp14", url = "https://example.com", title = "a", status = Status.DONE, outputUri = uri, outputName = "clip.mp4", privateFile = true, folder = "Private")))
        val c = Shelves.create("Trip", uri); Prefs.setPlayPosition(uri, 60_000, 120_000)
        val g = File(f.parentFile, "beach.mp4"); f.renameTo(g); val to = Uri.fromFile(g).toString()
        Library.moved(uri, to, "beach.mp4")
        DownloadStore.get("gp14")!!.let { assertEquals(to, it.outputUri); assertEquals("beach.mp4", it.outputName); assertTrue(stillThere(ctx, it.outputUri!!)) }
        assertEquals(listOf(to), Shelves.collections.value.first { it.id == c.id }.items)
        assertEquals(60_000, Prefs.playPosition(to)); assertEquals(0, Prefs.playPosition(uri))
        AppLock.turnOn("2580", false); SealBox.ensure(ctx)
        assertNull(VaultActions.sealFile(ctx, g))
        DownloadStore.get("gp14")!!.let { assertEquals("vault:" + Vault.list(ctx).single().id, it.outputUri); assertEquals("Vault", it.folder); assertTrue(stillThere(ctx, it.outputUri!!)) }
        Prefs.setPlayPosition(to, 0); Shelves.delete(c.id)
    }

    @Test fun gp15_wifiOnlyWaitsForAnyWifi() {
        val r = Downloads.wifiRequest()
        assertTrue(r.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && r.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        assertFalse(r.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
        assertFalse("a metered hotspot would never do", r.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertFalse("nor would a VPN", r.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
    }

    private fun v(n: Int) = Entry("https://x/$n", "V$n", 10)

    @Test fun gp18_moreThanTenNewVideosAllArriveOverTheNextChecks() {
        var s = Sub("s", "https://www.youtube.com/@Maker", "Maker", seen = (1..5).map { "https://x/$it" })
        val list = (30 downTo 1).map(::v)                            // 25 new ones at once
        val got = ArrayList<Entry>()
        for (i in 1..3) { val (f, after) = Subs.outcome(s, list, false, 1L * i); assertTrue(f.size <= Subs.PER_CHECK); got += f; s = after }
        assertEquals((6..30).toSet(), got.map { it.title.drop(1).toInt() }.toSet())
        assertEquals(25, got.size); assertEquals(25, s.got)
        assertTrue(Subs.outcome(s, list, false, 9).first.isEmpty())
    }

    @Test fun gp19_videosAddedToTheEndOfAPlaylistAreNoticed() {
        assertTrue(Subs.bothEnds("https://www.youtube.com/playlist?list=PL1")); assertFalse(Subs.bothEnds("https://www.youtube.com/@Maker/videos"))
        fun ends(n: Int) = (1..n).toList().let { l -> (l.take(30) + l.takeLast(30)).map(::v) }
        // A subscription from 1.0.5 knows only the start: what was already at the end is noted, not downloaded.
        val old = Sub("s", "https://www.youtube.com/playlist?list=PL1", "List", seen = (1..30).map { "https://x/$it" })
        val (first, s1) = Subs.outcome(old, ends(200), true, 1)
        assertTrue(first.isEmpty()); assertTrue(s1.wide)
        val (next, s2) = Subs.outcome(Sub.fromJson(org.json.JSONObject(s1.toJson().toString())), ends(202), true, 2)
        assertEquals(listOf("V201", "V202"), next.map { it.title })
        assertTrue(Subs.outcome(s2, ends(202), true, 3).first.isEmpty())
    }

    @Test fun gp20_aFailedCheckIsNotReportedAsNothingNew() {
        Subs.list.value = listOf(Sub("a", "https://a", "A", error = "No connection"), Sub("b", "https://b", "B"))
        assertEquals("Couldn't check A: No connection", Subs.report(0, "a", "A"))
        assertEquals("Nothing new from B", Subs.report(0, "b", "B"))
        assertEquals("Nothing new. 1 couldn't be checked", Subs.report(0))
        Subs.list.value = listOf(Sub("b", "https://b", "B"))
        assertEquals("2 new videos, downloading", Subs.report(2))
    }

    @Test fun gp25_scheduledDownloadsAreSetAgainAfterARestart() {
        val alarms = shadowOf(ctx.getSystemService(AlarmManager::class.java))
        val later = System.currentTimeMillis() + 3_600_000
        DownloadStore.add(listOf(Task(id = "gp25", url = "https://example.com", title = "a", startAt = later)))
        assertNull(alarms.peekNextScheduledAlarm())
        RestartReceiver().onReceive(ctx, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(later, alarms.peekNextScheduledAlarm()?.triggerAtMs)
        // Its time went by while the phone was off: a minute from now instead of never.
        DownloadStore.update("gp25", true) { copy(startAt = 1) }
        RestartReceiver().onReceive(ctx, Intent(Intent.ACTION_BOOT_COMPLETED))
        val at = alarms.scheduledAlarms.minOf { it.triggerAtMs }
        assertTrue(at - System.currentTimeMillis() in 1..61_000)
    }

    @Test fun gp40_linksAreTakenCleanlyOutOfText() {
        assertEquals("https://example.com/v?a=1", linkIn("see https://example.com/v?a=1."))
        assertEquals("https://example.com/a_(1)", linkIn("(https://example.com/a_(1))"))
        assertEquals("https://example.com/x", linkIn("\"HTTPS://example.com/x\", he said"))
        assertEquals("https://example.com/", linkIn("<https://example.com/>"))
        assertNull(linkIn("no link here")); assertNull(linkIn(null)); assertNull(linkIn("https://..."))
    }

    @Test fun gp41_settingsWrittenAtOnceAndLaterEndUpRight() {
        val p = uk.jj.grabpro.secure.SecurePrefs.open(ctx, "order")
        repeat(30) { i -> p.edit().putInt("n", i).apply(); p.edit().putInt("m", i).commit() }
        Thread.sleep(300)
        val again = uk.jj.grabpro.secure.SecurePrefs.open(ctx, "order")
        assertEquals(29, again.getInt("n", -1)); assertEquals(29, again.getInt("m", -1))
    }

    @Test fun gp45_plainCopiesLeftByAnInterruptedSealAreCleared() {
        val now = System.currentTimeMillis()
        val plain = File(File(ctx.filesDir, "sealing").apply { mkdirs() }, "secret.mp4").apply { writeText("x"); setLastModified(now - 60_000) }
        val dead = File(Vault.root(ctx), "one.partial").apply { writeText("x"); setLastModified(now - 60_000) }
        val done = File(Vault.root(ctx), "two.partial").apply { writeText("x"); setLastModified(now - 60_000) }
        File(Vault.root(ctx), "two.meta").writeText("record")
        val busy = File(Vault.root(ctx), "three.partial").apply { writeText("x"); setLastModified(now + 60_000) }
        VaultActions.cleanUp(ctx, now)
        assertFalse(plain.exists()); assertFalse(dead.exists()); assertFalse(done.exists())
        assertTrue("a checked copy is finished off, not thrown away", File(Vault.root(ctx), "two.data").isFile)
        assertTrue("work under way is left alone", busy.exists())
    }

    @Test fun gp52_anEditChecksThereIsRoomForTheCopySavingMakes() {
        val gb = 1024L * 1024 * 1024; val info = listOf(MediaInfo(100_000, 1920, 1080, true, true, "h264", "aac"))
        assertTrue(Recipes.roomFor(Op.Merge, 3 * gb, info, 2) > 6 * gb)
        assertTrue(Recipes.roomFor(Op.Merge, 3 * gb, info, 1) < 4 * gb)
        assertTrue(Recipes.roomFor(Op.Trim(0, 10_000, false), 3 * gb, info, 2) < gb)
    }
}
