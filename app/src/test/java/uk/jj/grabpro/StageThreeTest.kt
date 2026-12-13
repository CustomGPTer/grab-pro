package uk.jj.grabpro

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import uk.jj.grabpro.edit.Ff
import uk.jj.grabpro.edit.Format
import uk.jj.grabpro.edit.MediaInfo
import uk.jj.grabpro.edit.Op
import uk.jj.grabpro.edit.Recipes
import uk.jj.grabpro.edit.VaultFeed
import uk.jj.grabpro.secure.Argon2
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Grab Pro stage 3: subscriptions, the editor's FFmpeg recipes (run for real with a desktop FFmpeg when one is
 * installed), the vault feed's byte ranges and the encrypted backup.
 */
class StageThreeTest {

    companion object {
        private val ffmpeg = listOf("/usr/local/bin/ffmpeg", "/usr/bin/ffmpeg").firstOrNull { File(it).canExecute() }
        private val ffprobe = listOf("/usr/bin/ffprobe", "/usr/local/bin/ffprobe").firstOrNull { File(it).canExecute() }
        private lateinit var dir: File
        private lateinit var landscape: File
        private lateinit var portrait: File
        private lateinit var silent: File
        private lateinit var song: File

        private fun run(vararg args: String): String {
            val p = ProcessBuilder(*args).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            assertTrue("timed out: ${args.joinToString(" ")}", p.waitFor(120, TimeUnit.SECONDS))
            assertEquals("failed: ${args.joinToString(" ")}\n$out", 0, p.exitValue())
            return out
        }

        @BeforeClass @JvmStatic fun makeClips() {
            if (ffmpeg == null || ffprobe == null) return
            dir = Files.createTempDirectory("gp-edit").toFile()
            landscape = File(dir, "Holiday.mp4"); portrait = File(dir, "Phone clip.mp4"); silent = File(dir, "No sound.mp4"); song = File(dir, "Song.mp3")
            run(ffmpeg, "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc=size=1280x720:rate=30", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
                "-t", "6", "-c:v", "libx264", "-preset", "ultrafast", "-g", "60", "-c:a", "aac", "-shortest", landscape.path)
            run(ffmpeg, "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc2=size=360x640:rate=25", "-f", "lavfi", "-i", "sine=frequency=880:sample_rate=44100",
                "-t", "4", "-c:v", "libx264", "-preset", "ultrafast", "-c:a", "aac", "-shortest", portrait.path)
            run(ffmpeg, "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc=size=640x480:rate=24", "-t", "3", "-c:v", "libx264", "-preset", "ultrafast", silent.path)
            run(ffmpeg, "-y", "-loglevel", "error", "-f", "lavfi", "-i", "sine=frequency=300:sample_rate=44100", "-t", "5", "-c:a", "libmp3lame", song.path)
        }
    }

    private fun probe(f: File): MediaInfo = Ff.parseProbe(run(ffprobe!!, "-v", "error", "-print_format", "json", "-show_streams", "-show_format", f.path))!!

    private fun edit(op: Op, vararg inputs: File): Pair<File, MediaInfo> {
        val infos = inputs.map { probe(it) }
        val out = File(dir, "out-${System.nanoTime()}." + Recipes.outExt(op, infos[0], inputs[0].name, infos.any { it.hasVideo }))
        run(*(listOf(ffmpeg!!, "-hide_banner", "-nostdin", "-y", "-loglevel", "error") + Recipes.args(op, inputs.map { it.path }, infos, out.path)).toTypedArray())
        assertTrue(out.length() > 0)
        return out to probe(out)
    }

    // ---- subscriptions ----

    @Test fun aChannelHomePageIsPointedAtItsUploads() {
        assertEquals("https://www.youtube.com/@SomeMaker/videos", Subs.feedUrl("https://www.youtube.com/@SomeMaker"))
        assertEquals("https://www.youtube.com/channel/UC123/videos", Subs.feedUrl("https://m.youtube.com/channel/UC123"))
        assertEquals("https://www.youtube.com/@SomeMaker/shorts", Subs.feedUrl("https://www.youtube.com/@SomeMaker/shorts"))
        assertEquals("https://www.youtube.com/playlist?list=PL1", Subs.feedUrl("https://www.youtube.com/playlist?list=PL1"))
        assertEquals("https://vimeo.com/channels/staffpicks", Subs.feedUrl("https://vimeo.com/channels/staffpicks"))
    }

    @Test fun onlyVideosNotSeenBeforeAreFetchedAndAtMostTenAtATime() {
        val old = listOf(Entry("https://x/1", "One", 10), Entry("https://x/2", "Two", 10))
        val seen = old.map { Subs.key(it) }
        val now = listOf(Entry("https://x/3", "Three", 10)) + old
        assertEquals(listOf("https://x/3"), Subs.fresh(seen, now).map { it.url })
        val flood = (100 downTo 80).map { Entry("https://x/$it", "V$it", 5) }
        assertEquals(Subs.PER_CHECK, Subs.fresh(emptyList(), flood).size)
        assertEquals("https://x/100", Subs.fresh(emptyList(), flood).first().url)
        // Items without their own address are known by title and length.
        assertEquals("item:Clip|42", Subs.key(Entry("", "Clip", 42, 3)))
        // Everything listed now counts as seen afterwards, newest first.
        assertEquals(listOf("https://x/3", "https://x/1", "https://x/2"), Subs.merged(seen, now))
    }

    @Test fun aChannelReadFromItsHomePageDownloadsNothingOnItsFirstCheck() {
        val s = Sub("id2", "https://www.youtube.com/@Maker", "Maker", primed = false)
        assertFalse(Sub.fromJson(JSONObject(s.toJson().toString())).primed)
        // Older saved subscriptions (no "primed" field) count as primed.
        assertTrue(Sub.fromJson(JSONObject(s.toJson().toString()).apply { remove("primed") }).primed)
    }

    @Test fun subscriptionsSurviveBeingSaved() {
        val s = Sub("id1", "https://a/list", "My list", res = 720, audio = null, private = true, seen = listOf("a", "b"), got = 3)
        val back = Sub.fromJson(JSONObject(s.toJson().toString()))
        assertEquals(s, back)
        assertEquals("720p", back.quality)
        assertEquals("MP3 sound", s.copy(audio = "mp3").quality)
    }

    @Test fun sponsorSegmentsAreOnlyCutWhenChosenAndOnlyOnSitesSponsorBlockCovers() {
        Prefs.sponsorSkip.value = false
        assertNull(Yt.sponsorCut("https://www.youtube.com/watch?v=x"))
        Prefs.sponsorSkip.value = true
        assertEquals("sponsor", Yt.sponsorCut("https://www.youtube.com/watch?v=x"))
        assertEquals("sponsor", Yt.sponsorCut("https://youtu.be/x"))
        assertNull(Yt.sponsorCut("https://vimeo.com/1"))
        Prefs.sponsorWide.value = true
        assertEquals("sponsor,selfpromo,interaction", Yt.sponsorCut("https://m.youtube.com/watch?v=x"))
        Prefs.sponsorSkip.value = false; Prefs.sponsorWide.value = false
    }

    @Test fun agoReadsNaturally() {
        val now = 10_000_000_000L
        assertEquals("never", agoText(0, now))
        assertEquals("just now", agoText(now - 10_000, now))
        assertEquals("5 min ago", agoText(now - 5 * 60_000, now))
        assertEquals("3 h ago", agoText(now - 3 * 3_600_000, now))
        assertEquals("4 days ago", agoText(now - 4 * 86_400_000L, now))
    }

    // ---- editor recipes ----

    @Test fun probeReadsLengthSizeTracksAndRotation() {
        val json = """{"streams":[{"codec_type":"video","codec_name":"h264","width":1920,"height":1080,"side_data_list":[{"rotation":-90}]},
            {"codec_type":"audio","codec_name":"aac"}],"format":{"duration":"12.5"}}"""
        val i = Ff.parseProbe(json)!!
        assertEquals(12_500, i.durationMs); assertEquals(1080, i.width); assertEquals(1920, i.height)
        assertTrue(i.portrait); assertTrue(i.hasVideo); assertTrue(i.hasAudio)
        // A sound file's cover picture is not video.
        val mp3 = Ff.parseProbe("""{"streams":[{"codec_type":"audio","codec_name":"mp3"},{"codec_type":"video","codec_name":"mjpeg","width":500,"height":500,"disposition":{"attached_pic":1}}],"format":{"duration":"3"}}""")!!
        assertFalse(mp3.hasVideo)
        assertNull(Ff.parseProbe("not json"))
        assertEquals(12_345L, Ff.outTimeMs("out_time_us=12345678"))
        assertNull(Ff.outTimeMs("out_time_us=N/A"))
        assertNull(Ff.outTimeMs("frame=12"))
    }

    @Test fun namesSayWhatWasDone() {
        val v = MediaInfo(10_000, 1280, 720, true, true, "h264", "aac")
        val a = MediaInfo(10_000, 0, 0, false, true, "", "mp3")
        assertEquals("Holiday (trimmed).mp4", Recipes.outName(Op.Trim(0, 1000, false), v, "Holiday.mp4"))
        assertEquals("Holiday (trimmed).mkv", Recipes.outName(Op.Trim(0, 1000, false), v, "Holiday.mkv"))
        assertEquals("Holiday (trimmed).mp4", Recipes.outName(Op.Trim(0, 1000, true), v, "Holiday.mkv"))
        assertEquals("Holiday (converted).mp3", Recipes.outName(Op.Convert(Format.MP3), v, "Holiday.mp4"))
        assertEquals("Holiday (compressed).mp4", Recipes.outName(Op.Compress(1, 720), v, "Holiday.webm"))
        assertEquals("Song (compressed).m4a", Recipes.outName(Op.Compress(1, 0), a, "Song.mp3"))
        assertEquals("Holiday.gif", Recipes.outName(Op.Gif(0, 2000, 480, 15), v, "Holiday.mp4"))
        assertEquals("Holiday (joined).mp4", Recipes.outName(Op.Merge, v, "Holiday.mp4"))
    }

    @Test fun compressingNeverMakesThePictureBiggerAndKeepsPortraitUpright() {
        assertNull(Recipes.scaleFor(MediaInfo(1, 1280, 720, true, true, "h264", "aac"), 1080))
        assertEquals("scale=-2:720", Recipes.scaleFor(MediaInfo(1, 1920, 1080, true, true, "h264", "aac"), 720))
        assertEquals("scale=720:-2", Recipes.scaleFor(MediaInfo(1, 1080, 1920, true, true, "h264", "aac"), 720))
        assertNull(Recipes.scaleFor(MediaInfo(1, 1920, 1080, true, true, "h264", "aac"), 0))
        assertEquals(1920 to 1080, Recipes.mergeSize(listOf(MediaInfo(1, 3840, 2160, true, true, "", ""))))
        assertEquals(360 to 640, Recipes.mergeSize(listOf(MediaInfo(1, 0, 0, false, true, "", ""), MediaInfo(1, 361, 641, true, true, "", ""))))
        assertNull(Recipes.mergeSize(listOf(MediaInfo(1, 0, 0, false, true, "", ""))))
    }

    @Test fun trimFastAndExact() {
        assumeTrue(ffmpeg != null && ffprobe != null)
        val (_, fast) = edit(Op.Trim(1_000, 4_000, exact = false), landscape)
        assertTrue("fast trim ${fast.durationMs}", fast.durationMs in 2_500..5_200)
        assertEquals(1280, fast.width)
        val (_, exact) = edit(Op.Trim(1_500, 3_500, exact = true), landscape)
        assertTrue("exact trim ${exact.durationMs}", exact.durationMs in 1_900..2_150)
        assertTrue(exact.hasAudio)
        val (_, sound) = edit(Op.Trim(1_000, 3_000, exact = true), song)
        assertFalse(sound.hasVideo); assertTrue(sound.durationMs in 1_900..2_150)
    }

    @Test fun convertToEveryFormat() {
        assumeTrue(ffmpeg != null && ffprobe != null)
        for (f in Format.entries) {
            val (out, info) = edit(Op.Convert(f), portrait)
            assertEquals(f.ext, out.extension)
            assertEquals("$f picture", !f.sound, info.hasVideo)
            assertTrue(info.hasAudio)
            assertTrue("$f length ${info.durationMs}", info.durationMs in 3_800..4_300)
        }
        // Already H.264 + AAC: just repackaged, so the picture is untouched.
        assertTrue(Recipes.args(Op.Convert(Format.MP4), listOf("in"), listOf(probe(landscape)), "out.mp4").containsAll(listOf("-c", "copy")))
    }

    @Test fun compressShrinksAndKeepsShape() {
        assumeTrue(ffmpeg != null && ffprobe != null)
        val (out, info) = edit(Op.Compress(0, 480), landscape)
        assertEquals(480, info.height); assertEquals(854, info.width)
        assertTrue(out.length() < landscape.length())
        val (_, tall) = edit(Op.Compress(1, 480), portrait)
        assertEquals(360, tall.width); assertEquals(640, tall.height)      // already smaller: kept
        val (aOut, a) = edit(Op.Compress(0, 0), song)
        assertEquals("m4a", aOut.extension); assertFalse(a.hasVideo)
    }

    @Test fun gifIsMadeFromThePart() {
        assumeTrue(ffmpeg != null && ffprobe != null)
        val (out, info) = edit(Op.Gif(500, 2_500, 320, 10), landscape)
        assertEquals("gif", out.extension)
        assertEquals(320, info.width); assertEquals(180, info.height)
        val (_, tall) = edit(Op.Gif(0, 1_000, 320, 10), portrait)
        assertEquals(320, tall.height)
    }

    @Test fun joinMixesShapesSilentClipsAndSound() {
        assumeTrue(ffmpeg != null && ffprobe != null)
        val (_, j) = edit(Op.Merge, landscape, portrait, silent, song)
        assertEquals(1280, j.width); assertEquals(720, j.height)
        assertTrue(j.hasAudio)
        assertTrue("joined length ${j.durationMs}", j.durationMs in 17_500..18_600)    // 6 + 4 + 3 + 5
        // Sound first, then a video: the result is still a video.
        val (vOut, mixed) = edit(Op.Merge, song, portrait)
        assertEquals("mp4", vOut.extension); assertTrue(mixed.hasVideo); assertEquals(360, mixed.width)
        val (aOut, sound) = edit(Op.Merge, song, song)
        assertEquals("m4a", aOut.extension); assertFalse(sound.hasVideo)
        assertTrue(sound.durationMs in 9_800..10_300)
    }

    // ---- vault feed ----

    @Test fun byteRangesAreReadTheWayFFmpegAsks() {
        assertEquals(0L to 999L, VaultFeed.range(null, 1000))
        assertEquals(100L to 999L, VaultFeed.range("bytes=100-", 1000))
        assertEquals(100L to 199L, VaultFeed.range("bytes=100-199", 1000))
        assertEquals(900L to 999L, VaultFeed.range("bytes=-100", 1000))
        assertEquals(990L to 999L, VaultFeed.range("bytes=990-5000", 1000))
        assertNull(VaultFeed.range("bytes=1000-", 1000))
        assertNull(VaultFeed.range("bytes=500-100", 1000))
        assertNull(VaultFeed.range("bytes=x-", 1000))
    }

    // ---- encrypted backup ----

    @Test fun backupOpensOnlyWithItsPasswordAndHidesItsContents() {
        Backup.params = Argon2.Params(256, 1, 1)
        val data = JSONObject().put("settings", JSONObject().put("theme", "dark")).put("places", JSONObject().put("note", "secret-bookmark"))
        val sealed = Backup.seal(data, "correct horse")
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("secret-bookmark"))
        assertEquals("secret-bookmark", Backup.open(sealed, "correct horse").getJSONObject("places").getString("note"))
        try { Backup.open(sealed, "wrong horse"); throw AssertionError("opened with the wrong password") } catch (_: Backup.WrongPassword) { }
        // A changed byte anywhere is caught.
        val bent = sealed.clone().also { it[it.size - 5] = (it[it.size - 5].toInt() xor 1).toByte() }
        try { Backup.open(bent, "correct horse"); throw AssertionError("opened a damaged file") } catch (_: Backup.WrongPassword) { }
        try { Backup.open("hello".toByteArray(), "x"); throw AssertionError() } catch (_: Backup.NotABackup) { }
        // A file asking for absurd memory is refused before any work.
        val greedy = sealed.clone().also { java.nio.ByteBuffer.wrap(it).putInt(24, 9_999_999) }
        try { Backup.open(greedy, "correct horse"); throw AssertionError() } catch (_: Backup.NotABackup) { }
        assertTrue(Backup.fileName(0).startsWith("Grab Pro backup 1970-01-01"))
        assertTrue(Backup.fileName().endsWith(".grabpro"))
        assertNotNull(Backup.params)
        Backup.params = Argon2.Params(65536, 3, 1)
    }

    @Test fun clockReadsNaturally() {
        assertEquals("0:00", uk.jj.grabpro.edit.clockOf(0))
        assertEquals("1:15", uk.jj.grabpro.edit.clockOf(75_000))
        assertEquals("1:02:05", uk.jj.grabpro.edit.clockOf(3_725_000))
    }
}
