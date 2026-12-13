package uk.jj.grabpro

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uk.jj.grabpro.secure.Argon2
import uk.jj.grabpro.secure.Guard
import uk.jj.grabpro.secure.Keyring
import uk.jj.grabpro.secure.SealBox
import uk.jj.grabpro.secure.SecureFiles
import uk.jj.grabpro.secure.Vault
import java.io.File
import kotlin.random.Random

/** Grab Pro stage 2: the app lock, the vault, auto-seal and the encrypted settings and history. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SecurityTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext<Application>()
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Before fun setUp() {
        Prefs.init(ctx); AppLock.init(ctx)
        Keyring.testKdf = listOf(Argon2.Params(256, 1, 1))
    }

    private fun turnOn(pin: String = "2580") { AppLock.turnOn(pin, false); SealBox.ensure(ctx) }

    private fun tidy() { try { Vault.wipe(ctx) } catch (_: Exception) { }; AppLock.turnOff(); Keyring.destroy() }

    @Test fun argon2idMatchesTheRfc9106TestVector() {
        val tag = Argon2.hash(ByteArray(32) { 1 }, ByteArray(16) { 2 }, Argon2.Params(32, 3, 4), 32, ByteArray(8) { 3 }, ByteArray(12) { 4 })
        assertEquals("0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659", hex(tag))
    }

    @Test fun theLockOpensOnlyWithTheRightPin() {
        turnOn()
        assertTrue(Prefs.lockOn.value)
        assertEquals(4, Prefs.lockLen.value)
        AppLock.lock()
        assertTrue(AppLock.locked.value)
        assertFalse(Keyring.unlocked)
        assertTrue(AppLock.tryPin("1111") is Keyring.Result.Wrong)
        assertTrue(AppLock.locked.value)
        assertTrue(AppLock.tryPin("2580") is Keyring.Result.Ok)
        assertFalse(AppLock.locked.value)
        assertTrue(Keyring.unlocked)
        // The PIN itself is never stored.
        assertFalse(String(File(ctx.filesDir, "secure/identity").readBytes(), Charsets.ISO_8859_1).contains("2580"))
        tidy()
    }

    @Test fun wrongTriesWaitLonger() {
        assertEquals(0L, Guard.waitFor(3)); assertEquals(30_000L, Guard.waitFor(4)); assertEquals(3 * 60 * 60_000L, Guard.waitFor(10))
        var clock = 1_000L
        val g = Guard(File(ctx.filesDir, "guard-test"), { clock }, { 1L })
        repeat(4) { g.failed() }
        assertEquals(30_000L, g.remaining())
        clock += 10_000
        assertEquals(20_000L, g.remaining())
        g.succeeded()
        assertEquals(0L, g.remaining())
    }

    @Test fun aFileSealedIntoTheVaultReadsBackExactlyAndThePlainCopyGoes() {
        turnOn()
        val bytes = Random(7).nextBytes(3 * 1024 * 1024 + 123)
        val f = File(ctx.cacheDir, "Holiday clip.mp4").apply { writeBytes(bytes) }
        assertNull(VaultActions.sealFile(ctx, f, "example.com"))
        assertFalse(f.exists())
        val item = Vault.list(ctx).single()
        assertEquals("Holiday clip.mp4", item.name)
        assertEquals("example.com", item.source)
        val back = ByteArray(bytes.size)
        Vault.reader(ctx, item).use { r -> var pos = 0L; while (pos < bytes.size) { val n = r.read(pos, back, pos.toInt(), (bytes.size - pos).toInt()); if (n <= 0) break; pos += n } }
        assertArrayEquals(bytes, back)
        // Nothing of the file is in the clear on disk.
        val stored = File(Vault.root(ctx), "${item.id}.data").readBytes()
        assertFalse(stored.copyOfRange(0, 64).contentEquals(bytes.copyOfRange(0, 64)))
        tidy()
    }

    @Test fun autoSealWorksWhileLockedAndAppearsAtTheNextUnlock() {
        turnOn()
        Prefs.autoSeal.value = true
        AppLock.lock()
        val f = File(ctx.cacheDir, "tmpname.part.mp4").apply { writeBytes(Random(3).nextBytes(200_000)) }
        val id = VaultActions.autoSeal(ctx, f, "Song.m4a", "music.example")
        assertNotNull(id)
        assertEquals(1, Vault.waiting(ctx))
        assertTrue(AppLock.tryPin("2580") is Keyring.Result.Ok)
        assertEquals(0, Vault.waiting(ctx))
        val item = Vault.list(ctx).single()
        assertEquals(id, item.id)
        assertEquals("Song.m4a", item.name)
        Prefs.autoSeal.value = false
        tidy()
    }

    @Test fun ffmpegCanReadAndEditAVaultFileThroughTheLocalFeed() {
        val ffmpeg = listOf("/usr/local/bin/ffmpeg", "/usr/bin/ffmpeg").firstOrNull { File(it).canExecute() }
        org.junit.Assume.assumeTrue(ffmpeg != null)
        turnOn()
        val clip = File(ctx.cacheDir, "Clip.mp4")
        val make = ProcessBuilder(ffmpeg, "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc=size=640x360:rate=25", "-f", "lavfi", "-i", "sine",
            "-t", "4", "-c:v", "libx264", "-preset", "ultrafast", "-c:a", "aac", "-shortest", clip.path).redirectErrorStream(true).start()
        assertEquals(0, make.waitFor())
        assertNull(VaultActions.sealFile(ctx, clip))
        val item = Vault.list(ctx).single()
        uk.jj.grabpro.edit.VaultFeed(ctx, listOf(item)).use { feed ->
            val out = File(ctx.cacheDir, "cut.mp4")
            val p = ProcessBuilder(ffmpeg, "-y", "-loglevel", "error", "-ss", "1", "-to", "3", "-i", feed.url(0), "-c", "copy", out.path).redirectErrorStream(true).start()
            val log = p.inputStream.bufferedReader().readText()
            assertEquals(log, 0, p.waitFor())
            assertTrue(out.length() > 1000)
            // Without the secret in the address, nothing is served.
            val bad = java.net.URL(feed.url(0).substringBeforeLast('/').substringBeforeLast('/') + "/wrong/0").openConnection() as java.net.HttpURLConnection
            assertEquals(404, bad.responseCode)
        }
        tidy()
    }

    @Test fun autoSealIsOffUnlessChosen() {
        turnOn()
        val f = File(ctx.cacheDir, "a.mp4").apply { writeBytes(ByteArray(1000)) }
        assertNull(VaultActions.autoSeal(ctx, f, "a.mp4", ""))
        assertTrue(f.exists())
        tidy()
    }

    @Test fun theLockCantBeTurnedOffWhileTheVaultHoldsFiles() {
        turnOn()
        VaultActions.sealFile(ctx, File(ctx.cacheDir, "x.jpg").apply { writeBytes(ByteArray(5000) { 1 }) })
        assertFalse(AppLock.turnOff())
        Vault.wipe(ctx)
        assertTrue(AppLock.turnOff())
        assertFalse(Prefs.lockOn.value)
    }

    @Test fun historyAndTheDownloadListAreStoredEncrypted() {
        val f = File(ctx.filesDir, "secret.json")
        SecureFiles.writeText(ctx, f, """{"history":"https://example.com/private-page"}""")
        assertFalse(String(f.readBytes(), Charsets.ISO_8859_1).contains("private-page"))
        assertEquals("""{"history":"https://example.com/private-page"}""", SecureFiles.readText(ctx, f))
    }

    @Test fun settingsAreKeptEncrypted() {
        Prefs.customFolder.value = "content://my-secret-folder"
        Thread.sleep(300)
        val file = File(ctx.filesDir, "secure/grabpro.settings")
        assertTrue(file.isFile)
        assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains("my-secret-folder"))
        Prefs.customFolder.value = ""
    }

    @Test fun theStrengthMeterRatesAPinAndAPassword() {
        val weak = uk.jj.grabpro.check.StrengthMeter.read(ctx, "1234")!!
        val strong = uk.jj.grabpro.check.StrengthMeter.read(ctx, "correct-horse-battery-staple-91!")!!
        assertTrue(weak.score <= 1)
        assertTrue(strong.score >= 3)
    }

    @Test fun aTextFileOfLinksIsNeverHandedToTheAllFormatsEngine() {
        assertTrue(uk.jj.grabpro.play.Formats.isLinkList("#EXTM3U\nhttp://x/y.ts".toByteArray()))
        assertFalse(uk.jj.grabpro.play.Formats.isLinkList(byteArrayOf(0, 0, 0, 0x18, 0x66, 0x74, 0x79, 0x70)))
    }
}
