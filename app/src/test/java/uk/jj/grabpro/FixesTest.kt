package uk.jj.grabpro

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import uk.jj.grabpro.edit.Ff
import uk.jj.grabpro.edit.Format
import uk.jj.grabpro.edit.Op
import uk.jj.grabpro.edit.Recipes
import uk.jj.grabpro.secure.Argon2
import uk.jj.grabpro.secure.Keyring
import uk.jj.grabpro.secure.SealBox
import uk.jj.grabpro.secure.Vault
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** A tiny web server for the download tests: [answer] writes the reply to each request. */
class TestServer(private val answer: (Request, OutputStream) -> Unit) : AutoCloseable {
    class Request(val line: String, val headers: Map<String, String>) {
        val path get() = line.split(' ')[1]
        val range get() = headers["range"]
    }
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val seen = CopyOnWriteArrayList<Request>()
    val port get() = server.localPort
    val url get() = "http://127.0.0.1:$port"

    init {
        thread(isDaemon = true) {
            while (true) {
                val s = try { server.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) { serve(s) }
            }
        }
    }

    private fun serve(s: Socket) = s.use {
        try {
            val r = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val line = r.readLine() ?: return
            val headers = HashMap<String, String>()
            while (true) { val h = r.readLine() ?: break; if (h.isEmpty()) break; headers[h.substringBefore(':').lowercase()] = h.substringAfter(':').trim() }
            val q = Request(line, headers); seen += q
            answer(q, it.getOutputStream()); it.getOutputStream().flush()
        } catch (_: Exception) { }
    }

    override fun close() { server.close() }

    companion object {
        /** An ordinary server that knows the size and can send parts. */
        fun file(bytes: ByteArray, q: Request, out: OutputStream, chunk: Int = 65536, delayMs: Long = 0, type: String = "application/zip") {
            val m = Regex("""bytes=(\d+)-(\d*)""").find(q.range ?: "")
            val from = m?.groupValues?.get(1)?.toInt() ?: 0
            val to = m?.groupValues?.get(2)?.toIntOrNull() ?: (bytes.size - 1)
            val head = if (m != null) "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $from-$to/${bytes.size}\r\n" else "HTTP/1.1 200 OK\r\n"
            out.write((head + "Content-Type: $type\r\nContent-Length: ${to - from + 1}\r\nConnection: close\r\n\r\n").toByteArray())
            var at = from
            while (at <= to) { val n = minOf(chunk, to - at + 1); out.write(bytes, at, n); out.flush(); at += n; if (delayMs > 0) Thread.sleep(delayMs) }
        }
    }
}

/** Version 1.0.6: each fault found in the full check, as a test that fails on 1.0.5 and passes now. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FixesTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext<Application>()
    private val none = FileFetcher.Headers(null, null, null)
    private fun dir(name: String) = File(ctx.cacheDir, name).apply { deleteRecursively(); mkdirs() }

    @Before fun setUp() {
        Prefs.init(ctx); AppLock.init(ctx); DownloadStore.init(ctx); Downloads.init(ctx)
        Keyring.testKdf = listOf(Argon2.Params(256, 1, 1))
        Prefs.turbo.value = Prefs.TURBO_OFF
        Net.wifi.value = true; Net.charging.value = true
        org.robolectric.shadows.ShadowStatFs.registerStats(tmpRoot(ctx), 100_000_000, 100_000_000, 100_000_000)      // plenty of room
    }

    @After fun tidy() {
        DownloadStore.tasks.value.forEach { DownloadStore.remove(it.id) }
        try { Vault.wipe(ctx) } catch (_: Exception) { }
        AppLock.turnOff(); Keyring.destroy(); Prefs.autoSeal.value = false; Prefs.wifiOnly.value = false
        Cookies.privateJar = null
    }

    private fun until(ms: Long = 15_000, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); if (ok()) return true; Thread.sleep(20) }
        return ok()
    }

    // ---- GP-01 ----
    /** 1.0.8: a server that says "here is that part" and sends nothing is asked again after a wait, not as fast as it can answer. */
    @Test fun gpS07_aServerThatSendsNothingIsNotAskedForEver() {
        val bytes = ByteArray(200_000) { it.toByte() }; val n = java.util.concurrent.atomic.AtomicInteger()
        TestServer { q, out ->
            if (n.getAndIncrement() == 0) TestServer.file(bytes, q, out)
            else out.write("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 0-99/200000\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        }.use { s ->
            val t = kotlin.concurrent.thread { try { FileFetcher.fetch("gps07", s.url + "/a.zip", dir("gps07"), none, 1, 0) { _, _, _ -> } } catch (_: Exception) { } }
            Thread.sleep(2500); FileFetcher.stop("gps07"); t.join(5000)
            assertTrue("asked ${s.seen.size} times in 2.5 seconds", s.seen.size in 2..8)
        }
    }

    @Test fun gp01_aFileWhoseSizeTheServerDoesNotSayArrivesWhole() {
        val body = ByteArray(300_000) { (it % 251).toByte() }
        TestServer { _, out ->
            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n".toByteArray())
            var at = 0
            while (at < body.size) { val n = minOf(20_000, body.size - at); out.write("${n.toString(16)}\r\n".toByteArray()); out.write(body, at, n); out.write("\r\n".toByteArray()); at += n }
            out.write("0\r\n\r\n".toByteArray())
        }.use { s ->
            val (f, _) = FileFetcher.fetch("gp01", s.url + "/made-on-the-fly.zip", dir("gp01"), none, 8, 0) { _, _, _ -> }
            assertArrayEquals(body, f.readBytes())
        }
    }

    // ---- GP-02 ----
    @Test fun gp02_theLockShutsAfterItsDelayEvenIfThePhoneSlept() {
        AppLock.turnOn("2580", false)
        Prefs.lockAfter.value = 1                                   // 30 seconds
        val life = ProcessLifecycleOwner.get().lifecycle as LifecycleRegistry
        life.handleLifecycleEvent(Lifecycle.Event.ON_START); shadowOf(Looper.getMainLooper()).idle()
        life.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        // Hours pass with the phone asleep: its clock moves on but no timer runs.
        ShadowSystemClock.advanceBy(Duration.ofHours(5))
        life.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertTrue("opened without the PIN five hours later", AppLock.locked.value)
        // A quick look away doesn't lock it.
        assertTrue(AppLock.tryPin("2580") is Keyring.Result.Ok)
        life.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        life.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertFalse(AppLock.locked.value)
    }

    // ---- GP-03 ----
    @Test fun gp03_theLockStaysOnWhenTheSettingsFileCannotBeRead() {
        AppLock.turnOn("2580", false); SealBox.ensure(ctx)
        val f = File(ctx.cacheDir, "keep.mp4").apply { writeBytes(ByteArray(5000) { 7 }) }
        assertNull(VaultActions.sealFile(ctx, f))
        Thread.sleep(300)
        Keyring.lockNow()
        File(ctx.filesDir, "secure/grabpro.settings").writeBytes(ByteArray(200) { 1 })
        // Grab Pro starts again.
        Prefs.lockOn.value.let { }; Prefs.lockOn.flow.value = false
        AppLock::class.java.getDeclaredField("watching").apply { isAccessible = true }.set(AppLock, false)
        Prefs.init(ctx); AppLock.init(ctx)
        assertTrue("the lock came off by itself", Prefs.lockOn.value && AppLock.locked.value)
        assertTrue("the PIN pad can't be trusted to know the PIN's length", AppLock.isPassword)
        assertTrue(AppLock.tryPin("2580") is Keyring.Result.Ok)
        assertEquals("keep.mp4", Vault.list(ctx).single().name)
    }

    // ---- GP-04 ----
    @Test fun gp04_aPrivateTabsDownloadNeverUsesTheNormalTabsLogin() {
        android.webkit.CookieManager.getInstance().setCookie("https://members.example.com", "session=normal-login")
        Cookies.privateJar = null                                    // the private tabs have been closed
        assertTrue(Cookies.has(false, "https://members.example.com"))
        assertFalse(Cookies.has(true, "https://members.example.com"))
        assertNull(Cookies.write(ctx, "gp04", listOf("https://members.example.com"), true))
    }

    // ---- GP-10 (the picture of it is in FixesUiTest) ----

    // ---- GP-11 ----
    @Test fun gp11_aDownloadThatCannotBeSealedIsLeftWhereItWas() {
        AppLock.turnOn("2580", false)
        Prefs.autoSeal.value = true
        AppLock.lock(); SealBox.wipe(ctx)                            // locked, and the vault can't take files yet
        val f = File(ctx.cacheDir, "tmpname.part.mp4").apply { writeBytes(ByteArray(1000)) }
        assertNull(VaultActions.autoSeal(ctx, f, "Song.m4a", ""))
        assertTrue("the finished download was moved away from where its caller looks for it", f.exists())
    }

    @Test fun gp11_lockingWhileAFileIsBeingSealedDoesNotStopIt() {
        AppLock.turnOn("2580", false)
        val f = File(ctx.cacheDir, "big.mp4").apply { writeBytes(ByteArray(12 * Vault.BLOCK + 5)) }
        var on = true; var started = false
        // Grab Pro locks while the sealed copy is being checked against the original.
        val t = thread { while (on) { if (started) Keyring.lockNow(); Thread.sleep(1) } }
        try {
            val item = Vault.add(ctx, f) { started = true }
            assertTrue(Vault.exists(ctx, item.id))
        } finally { on = false; t.join() }
    }

    // ---- GP-12 ----
    @Test fun gp12_pausingAndResumingAtOnceNeverRunsADownloadTwice() {
        val body = ByteArray(400_000)
        // A slow server: after a pause, the download notices only when the next piece arrives, up to 3 seconds later.
        TestServer { q, out -> if (q.range == "bytes=0-0") TestServer.file(body, q, out) else TestServer.file(body, q, out, 2_000, 3_000) }.use { s ->
            fun fetches() = s.seen.count { it.range != "bytes=0-0" }
            DownloadStore.add(listOf(Task(id = "gp12", url = s.url + "/a.zip", title = "a", kind = Kind.FILE, privateFile = true)))
            Downloads.pump()
            assertTrue(until { fetches() == 1 && (DownloadStore.get("gp12")?.doneBytes ?: 0) > 0 })
            Downloads.pause(ctx, "gp12"); Downloads.resume(ctx, "gp12"); Downloads.pump()
            until(900) { fetches() > 1 }
            assertEquals("a second run started while the first still had the file open", 1, fetches())
            assertTrue("it never carried on", until { fetches() == 2 })
            Downloads.cancel(ctx, "gp12"); until(4_000) { false }
        }
    }

    @Test fun gp12_aStopThatArrivesTooLateNeverLeavesADownloadStuck() {
        val body = ByteArray(200_000) { 9 }
        TestServer { q, out -> TestServer.file(body, q, out) }.use { s ->
            DownloadStore.add(listOf(Task(id = "gp12b", url = s.url + "/c.zip", title = "c", kind = Kind.FILE, privateFile = true)))
            FileFetcher.stop("gp12b")               // meant for a run that had already ended
            Downloads.pump()
            assertTrue("left at ${DownloadStore.get("gp12b")?.status}", until { DownloadStore.get("gp12b")?.status == Status.DONE })
            assertArrayEquals(body, File(ctx.filesDir, "private/c.zip").readBytes())
        }
    }

    // ---- GP-13 ----
    @Test fun gp13_aFailedSaveIsTriedAgainWithoutDownloadingAgain() {
        val body = ByteArray(200_000) { 3 }
        TestServer { q, out -> TestServer.file(body, q, out) }.use { s ->
            val blocked = File(ctx.filesDir, "private").apply { deleteRecursively(); writeText("in the way") }
            DownloadStore.add(listOf(Task(id = "gp13", url = s.url + "/b.zip", title = "b", kind = Kind.FILE, privateFile = true)))
            Downloads.pump()
            assertTrue(until { DownloadStore.get("gp13")?.status == Status.FAILED })
            blocked.delete()
            val before = s.seen.count { it.range != "bytes=0-0" }
            DownloadStore.requeue("gp13"); assertTrue(until { true }); Downloads.pump()
            assertTrue(until { DownloadStore.get("gp13")?.status == Status.DONE })
            assertEquals("the whole file was downloaded again", before, s.seen.count { it.range != "bytes=0-0" })
            assertArrayEquals(body, File(ctx.filesDir, "private/b.zip").readBytes())
        }
    }

    @Test fun gp13_aPartThatAlreadyArrivedIsNotFetchedAgainOnResume() {
        val body = ByteArray(200_000) { 5 }
        TestServer { q, out -> TestServer.file(body, q, out) }.use { s ->
            val d = dir("gp13b")
            repeat(2) { FileFetcher.fetch("gp13b", s.url + "/picture.mp4", d, none, 1, 0) { _, _, _ -> } }
            assertEquals(1, s.seen.count { it.range != "bytes=0-0" })
        }
    }

    // ---- GP-21 ----
    @Test fun gp21_longNamesInAnyAlphabetFitWhatThePhoneAllows() {
        val name = safeFileName("\u5b57".repeat(200) + ".mp4")
        assertTrue("${name.toByteArray().size} bytes", name.toByteArray().size <= 200)
        assertTrue(name.endsWith(".mp4"))
        assertTrue(File(dir("gp21"), name).createNewFile())
        // An emoji at the cut is dropped whole, never halved.
        val cut = safeName("a".repeat(119) + "\uD83D\uDE00 more")!!
        assertFalse(cut.last().isHighSurrogate())
        val long = Recipes.outName(Op.Compress(1, 720), Ff.parseProbe("""{"streams":[{"codec_type":"video","width":10,"height":10}],"format":{"duration":"1"}}""")!!, "\u5b57".repeat(80) + ".mp4")
        assertTrue(long.toByteArray().size <= 230)
    }

    // ---- GP-22 ----
    @Test fun gp22_aLoginIsNotHandedToAnotherSiteByARedirect() {
        val body = ByteArray(1000)
        TestServer { q, out -> TestServer.file(body, q, out) }.use { other ->
            TestServer { _, out -> out.write("HTTP/1.1 302 Found\r\nLocation: http://localhost:${other.port}/c.zip\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()) }.use { s ->
                FileFetcher.probe(s.url + "/go", FileFetcher.Headers(null, null, "session=secret"))
                assertTrue(other.seen.isNotEmpty())
                assertTrue("the login went to another site", other.seen.none { "cookie" in it.headers })
            }
        }
    }

    @Test fun gp22_anHttpLinkThatMovesToHttpsIsFollowed() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { secure ->
            thread(isDaemon = true) { try { while (true) secure.accept().close() } catch (_: Exception) { } }
            TestServer { _, out -> out.write("HTTP/1.1 301 Moved\r\nLocation: https://127.0.0.1:${secure.localPort}/d.zip\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()) }.use { s ->
                try { FileFetcher.probe(s.url + "/d.zip", none); fail() } catch (e: java.io.IOException) {
                    // The test's "secure" server is a dead end; what matters is that it was tried.
                    assertFalse("stopped at the redirect: ${e.message}", e.message.orEmpty().contains("301"))
                }
            }
        }
    }

    // ---- GP-23 ----
    @Test fun gp23_theEnginesReasonsAreReadCorrectly() {
        val age = Yt.failure(ctx, "ERROR: [youtube] abc: Sign in to confirm your age. This video may be inappropriate for some users.")
        assertFalse("an age check was called a VPN block", age.botCheck)
        assertFalse(Yt.failure(ctx, "ERROR: [generic] Unable to open drmartens-advert.mp4: HTTP Error 404: Not Found").message!!.contains("DRM"))
        assertTrue(Yt.failure(ctx, "ERROR: [generic] george.mp4: HTTP Error 404: Not Found").message!!.contains("404"))
        assertTrue(Yt.failure(ctx, "ERROR: [x] 1: This video is DRM protected").message!!.contains("DRM"))
        assertTrue(Yt.failure(ctx, "ERROR: [bbc] 1: This video is geo restricted").message!!.contains("region"))
        assertTrue(Yt.isBotCheck("Sign in to confirm you\u2019re not a bot"))
        assertTrue(Yt.isBotCheck("Sign in to confirm that you're not a bot"))
    }

    // ---- GP-27 ----
    @Test fun gp27_videosWithAnOddWidthCanBeEdited() {
        val ffmpeg = listOf("/usr/local/bin/ffmpeg", "/usr/bin/ffmpeg").firstOrNull { File(it).canExecute() }
        val ffprobe = listOf("/usr/bin/ffprobe", "/usr/local/bin/ffprobe").firstOrNull { File(it).canExecute() }
        org.junit.Assume.assumeTrue(ffmpeg != null && ffprobe != null)
        fun run(vararg a: String): Pair<Int, String> { val p = ProcessBuilder(*a).redirectErrorStream(true).start(); val o = p.inputStream.bufferedReader().readText(); p.waitFor(120, TimeUnit.SECONDS); return p.exitValue() to o }
        val d = dir("gp27"); val odd = File(d, "odd.webm")
        assertEquals(0, run(ffmpeg!!, "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc=size=303x539:rate=25", "-t", "2", "-c:v", "libvpx-vp9", "-pix_fmt", "yuv444p", "-deadline", "realtime", "-cpu-used", "8", odd.path).first)
        val info = Ff.parseProbe(run(ffprobe!!, "-v", "error", "-print_format", "json", "-show_streams", "-show_format", odd.path).second)!!
        assertEquals(303, info.width)
        for (op in listOf(Op.Trim(200, 1500, true), Op.Convert(Format.MP4), Op.Compress(1, 0), Op.Compress(1, 720))) {
            val out = File(d, "out-${op.javaClass.simpleName}.mp4")
            val (code, log) = run(*(listOf(ffmpeg, "-hide_banner", "-nostdin", "-y", "-loglevel", "error") + Recipes.args(op, listOf(odd.path), listOf(info), out.path)).toTypedArray())
            assertEquals("$op: $log", 0, code)
            assertTrue(out.length() > 0)
        }
    }

    // ---- GP-40 ----
    @Test fun gp40_namesKeepTheirPlusAndPercentSigns() {
        assertEquals("c++ guide.pdf", FileFetcher.chooseName("https://example.com/c++%20guide.pdf", null, null))
        assertEquals("50% off.pdf", FileFetcher.chooseName("https://example.com/50% off.pdf", null, null))
    }

    @Test fun gp40_aDownloadCalledStateJsonIsKept() {
        val body = """{"a":1}""".toByteArray()
        TestServer { q, out -> TestServer.file(body, q, out, type = "application/json") }.use { s ->
            val (f, _) = FileFetcher.fetch("gp40", s.url + "/state.json", dir("gp40"), none, 1, 0) { _, _, _ -> }
            assertTrue(f.exists()); assertArrayEquals(body, f.readBytes())
        }
    }

    // ---- GP-44 ----
    @Test fun gp44_aFaultInThePhonesSecurityChipIsNotAWrongPin() {
        AppLock.turnOn("2580", false); AppLock.lock()
        val chip = File(ctx.filesDir, "secure/test-grabpro-lock-v1.key"); val good = chip.readBytes()
        chip.writeBytes(ByteArray(32) { 9 })                         // the chip can't open the record just now
        repeat(5) { AppLock.tryPin("2580") }
        assertEquals("wrong tries were counted against the right PIN", 0, Keyring.guard.failures)
        chip.writeBytes(good)
        assertTrue(AppLock.tryPin("2580") is Keyring.Result.Ok)
    }

    // ---- GP-49 ----
    @Test fun gp49_numberAddressesAreWholeSites() {
        assertEquals("192.168.1.5", baseDomain("192.168.1.5"))
        assertFalse(sameSite("192.168.1.5", "10.0.1.5"))
        assertEquals("bbc.co.uk", baseDomain("www.bbc.co.uk"))
    }

    // ---- GP-26 ----
    @Test fun gp26_aPrivateFileOfAnUnknownTypeIsNotCalledAVideo() {
        File(Library.privateDir(ctx), "notes.xyzq").writeText("x")
        assertFalse(queryPrivate(ctx).single { it.name == "notes.xyzq" }.isVideo)
        File(Library.privateDir(ctx), "notes.xyzq").delete()
    }

    // ---- GP-34 ----
    @Test fun gp34_openingAFinishedDownloadWhileLockedShowsTheLockScreen() {
        AppLock.turnOn("2580", false); AppLock.lock()
        val i = uk.jj.grabpro.play.PlayerActivity.intent(ctx, Uri.fromFile(File(ctx.cacheDir, "x.mp4")), "x.mp4")
        val a = org.robolectric.Robolectric.buildActivity(uk.jj.grabpro.play.PlayerActivity::class.java, i).create().get()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(MainActivity::class.java.name, shadowOf(a).nextStartedActivity?.component?.className)
        assertTrue(a.isFinishing)
    }

    // ---- GP-05 ----
    @Test fun gp05_downloadsWaitOnceAndroidHasStoppedThem() {
        val body = ByteArray(400_000)
        TestServer { q, out -> TestServer.file(body, q, out, 2_000, 100) }.use { s ->
            val service = org.robolectric.Robolectric.buildService(DownloadService::class.java).create()
            DownloadStore.add(listOf(Task(id = "gp05", url = s.url + "/a.zip", title = "a", kind = Kind.FILE, privateFile = true)))
            service.startCommand(0, 1)
            assertTrue(until { (DownloadStore.get("gp05")?.doneBytes ?: 0) > 0 })
            service.get().onTimeout(1, 0)                            // Android's daily limit: the service has to end
            var again = false
            until(2_500) { again = again || DownloadStore.get("gp05")?.status == Status.RUNNING; false }
            assertFalse("carried on with nothing keeping it alive, after saying it was paused", again)
            assertEquals(Status.QUEUED, DownloadStore.get("gp05")?.status)
            val nm = shadowOf(ctx.getSystemService(android.app.NotificationManager::class.java))
            assertNull("a progress notice was left behind", nm.getNotification(Downloads.NOTIF_ID))
            // Opening Grab Pro starts it again from where it was.
            Downloads.kick(ctx); Downloads.pump()
            assertTrue(until { DownloadStore.get("gp05")?.status == Status.RUNNING })
            Downloads.cancel(ctx, "gp05"); until(3_000) { false }
        }
    }
}
