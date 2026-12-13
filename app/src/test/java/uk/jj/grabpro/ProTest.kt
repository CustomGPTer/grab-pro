package uk.jj.grabpro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/** Grab Pro's own additions: faster downloads, file downloads, rules, names and blocking lists. */
class ProTest {

    private fun List<String>.arg(flag: String) = this[indexOf(flag) + 1]

    // ---- faster downloads ----

    @Test fun `faster downloads hand whole files to aria2c in 8 parts and keep streams on the native downloader`() {
        val aria = File("/data/app/lib/libaria2c.so")
        val cert = File("/data/cert.pem")
        val c = Yt.downloadRequest(Task(id = "1", url = "https://example.com/v", title = "T"), File("/tmp/x"), null, aria, cert).buildCommand()
        val downloaders = c.indices.filter { c[it] == "--downloader" }.map { c[it + 1] }
        assertEquals(listOf(aria.absolutePath, "m3u8,dash:native"), downloaders)
        val args = c.arg("--downloader-args")
        assertTrue(args.startsWith("aria2c:-x8 -s8 -k1M"))
        assertTrue("--ca-certificate=/data/cert.pem" in args)
        assertEquals("8", c.arg("--concurrent-fragments"))
        assertEquals("10", c.arg("--retries"))
    }

    @Test fun `a task that fell back to the plain downloader never uses aria2c`() {
        val c = Yt.downloadRequest(Task(id = "1", url = "https://e.com/v", title = "T", plain = true), File("/tmp/x"), null, File("/a/libaria2c.so"), null).buildCommand()
        assertFalse("--downloader" in c)
    }

    @Test fun `aria2c progress lines are read`() {
        val p = Yt.ariaProgress("[#2089b0 12MiB/40MiB(30%) CN:8 DL:5.2MiB ETA:1m5s]")!!
        assertEquals(30f, p.first)
        assertEquals((5.2 * 1048576).toLong(), p.second)
        assertEquals(65L, p.third)
        assertNull(Yt.ariaProgress("[download] Destination: x.mp4"))
        assertEquals(2048L, Yt.bytes("2KiB"))
        assertEquals(3723L, Yt.secs("1h2m3s"))
    }

    // ---- file downloads ----

    @Test fun `big files are split into parts, small ones and servers without ranges are not`() {
        val mb = 1024L * 1024
        assertEquals(1, FileFetcher.plan(3 * mb, true, 8).size)
        assertEquals(1, FileFetcher.plan(100 * mb, false, 8).size)
        val parts = FileFetcher.plan(100 * mb, true, 8)
        assertEquals(8, parts.size)
        assertEquals(0L, parts.first().first)
        assertEquals(100 * mb - 1, parts.last().second)
        for (i in 1 until parts.size) assertEquals(parts[i - 1].second + 1, parts[i].first)   // no gaps, no overlaps
        assertEquals(5, FileFetcher.plan(5 * mb, true, 16).size)                              // at least 1 MB a part
        assertEquals(listOf(0L to -2L), FileFetcher.plan(-1, false, 8))                       // size unknown: one stream
    }

    @Test fun `file names come from the server, else the address, with a matching extension`() {
        assertEquals("report 2026.pdf", FileFetcher.nameFromDisposition("attachment; filename=\"report 2026.pdf\""))
        assertEquals("naïve.zip", FileFetcher.nameFromDisposition("attachment; filename*=UTF-8''na%C3%AFve.zip"))
        assertEquals("plain.txt", FileFetcher.nameFromDisposition("inline; filename=plain.txt"))
        assertNull(FileFetcher.nameFromDisposition(null))
        assertEquals("setup.apk", FileFetcher.chooseName("https://example.com/files/setup.apk?x=1", null, null))
        assertEquals("download.pdf", FileFetcher.chooseName("https://example.com/", null, "application/pdf"))
        assertEquals("My file.zip", FileFetcher.chooseName("https://e.com/dl?id=3", "attachment; filename=\"My file.zip\"", "application/zip"))
        assertEquals("a b.PDF".let { safeFileName(it) }, "a b.pdf")
    }

    // ---- rules ----

    @Test fun `the download window works across midnight`() {
        assertTrue(Net.inWindow(1, 7, 3))
        assertFalse(Net.inWindow(1, 7, 7))
        assertTrue(Net.inWindow(22, 6, 23))
        assertTrue(Net.inWindow(22, 6, 0))
        assertFalse(Net.inWindow(22, 6, 12))
        assertTrue(Net.inWindow(5, 5, 12))
    }

    // ---- names and folders ----

    @Test fun `file name patterns`() {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.UK).parse("2026-12-13")!!
        assertEquals("Clip", Library.templateName("Clip", "bbc.co.uk", Prefs.NAME_TITLE, day))
        assertEquals("Clip - bbc.co.uk", Library.templateName("Clip", "bbc.co.uk", Prefs.NAME_TITLE_SITE, day))
        assertEquals("2026-12-13 Clip", Library.templateName("Clip", null, Prefs.NAME_DATE_TITLE, day))
        assertEquals("bbc.co.uk - Clip", Library.templateName("Clip", "bbc.co.uk", Prefs.NAME_SITE_TITLE, day))
        assertEquals("Clip", Library.templateName("Clip", null, Prefs.NAME_SITE_TITLE, day))
        assertEquals("A B", Library.templateName("A/B", null, Prefs.NAME_TITLE, day))
    }

    @Test fun `files go on the right shelf`() {
        assertEquals(Library.Shelf.VIDEO, Library.shelfFor("a.mp4", Kind.MEDIA))
        assertEquals(Library.Shelf.AUDIO, Library.shelfFor("a.m4a", Kind.MEDIA))
        assertEquals(Library.Shelf.IMAGE, Library.shelfFor("a.webp", Kind.IMAGE))
        assertEquals(Library.Shelf.FILE, Library.shelfFor("a.zip", Kind.FILE))
        assertEquals(Library.Shelf.VIDEO, Library.shelfFor("a.mkv", Kind.FILE))
    }

    @Test fun `a task with the new fields survives being written to disk and read back`() {
        val t = Task(id = "9", url = "https://e.com/a.zip", title = "A", kind = Kind.FILE, mime = "application/zip", totalBytes = 1234,
            doneBytes = 99, site = "e.com", plain = true, folder = "Download/Grab Pro")
        assertEquals(t.copy(speed = 0), Task.fromJson(org.json.JSONObject(t.toJson().toString())))
    }

    // ---- blocking lists ----

    @Test fun `the built-in lists read back whole, and hide leftover advert boxes`() {
        val hosts = File("src/main/assets/hosts.txt").bufferedReader().use { AdBlock.readHosts(it, "hosts") }
        assertTrue(hosts.size > 100_000)
        val (generic, sites) = File("src/main/assets/cosmetic.txt").bufferedReader().use { AdBlock.readCosmetic(it) }
        assertTrue(generic.contains("{display:none!important}"))
        assertTrue(sites.isNotEmpty())
    }

    @Test(expected = IllegalStateException::class) fun `a list that is cut short is refused`() {
        "#grabpro hosts 3\na.com\nb.com\n".reader().buffered().use { AdBlock.readHosts(it, "hosts") }
    }

    @Test(expected = IllegalStateException::class) fun `a list of the wrong kind is refused`() {
        "#grabpro allow 1\na.com\n".reader().buffered().use { AdBlock.readHosts(it, "hosts") }
    }
}
