package uk.jj.grabpro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The YouTube engine (NewPipe): which links it takes, the quality list it builds, and how YouTube's refusals read. */
class YouTubeEngineTest {

    private fun v(res: Int, fps: Int = 30, h264: Boolean = true, bitrate: Int = 1000, size: Long = 0, muxed: Boolean = false) =
        Np.V(res, fps, h264, bitrate, size, muxed, "https://x/$res-$fps-$h264", "mp4")

    private fun a(m4a: Boolean = true, original: Boolean = true, bitrate: Int = 128, size: Long = 0) =
        Np.A(m4a, original, bitrate, size, "https://x/a-$m4a-$original-$bitrate", if (m4a) "m4a" else "webm")

    @Test fun `takes single YouTube videos only`() {
        listOf(
            "https://m.youtube.com/watch?v=itewFUwFPSo",
            "https://www.youtube.com/watch?v=1JYuPm-eVOw&pp=iggCQAE%3D",
            "https://youtu.be/itewFUwFPSo",
            "https://www.youtube.com/shorts/abcdefghijk",
            "https://music.youtube.com/watch?v=abcdefghijk",
        ).forEach { assertTrue(it, Np.handles(it)) }
        listOf(
            "https://www.youtube.com/playlist?list=PL123",
            "https://www.youtube.com/@IGN",
            "https://www.youtube.com/",
            "https://www.reddit.com/r/needforspeed/comments/154sauz/",
            "https://notyoutube.com/watch?v=abc",
        ).forEach { assertFalse(it, Np.handles(it)) }
        assertTrue(Np.isYouTube("https://www.youtube.com/@IGN"))
    }

    @Test fun `quality list shows only what the video has, highest first, with exact sizes`() {
        // A 3DS game upscaled to 4K: YouTube really holds 2160p60, so it is offered, with its size.
        val vs = listOf(
            v(2160, 60, h264 = false, size = 400_000_000), v(1440, 60, h264 = false, size = 200_000_000),
            v(1080, 60, size = 90_000_000), v(1080, 60, h264 = false, size = 80_000_000),
            v(720, 60, size = 40_000_000), v(360, 30, size = 20_000_000, muxed = true), v(144, size = 2_000_000),
        )
        val c = Np.choices(vs, listOf(a(size = 16_000_000), a(m4a = false, bitrate = 160, size = 18_000_000)))
        assertEquals(listOf("2160p", "1440p", "1080p", "720p", "360p", "144p", "M4A", "MP3"), c.map { it.label })
        assertEquals("60fps", c[0].detail)
        assertEquals(416_000_000L, c[0].size)                     // picture plus the sound that goes with it
        assertEquals(106_000_000L, c[2].size)                     // 1080p: the H.264 one is the one saved
        assertEquals(20_000_000L, c[4].size)                      // 360p comes with its own sound
        assertEquals(16_000_000L, c[6].size)                      // M4A: the AAC track
    }

    @Test fun `unknown sizes are left blank, never guessed`() {
        val c = Np.choices(listOf(v(720, size = 0)), listOf(a(size = 5_000_000)))
        assertEquals(0L, c[0].size)
    }

    @Test fun `picks the chosen resolution, else the nearest below, else the nearest above`() {
        val vs = listOf(v(1080), v(720, 60), v(720, 30), v(480))
        assertEquals(1080, Np.pick(vs, 0)!!.res)
        assertEquals(720, Np.pick(vs, 720)!!.res)
        assertEquals(60, Np.pick(vs, 720)!!.fps)                  // the smoother one at the same size
        assertEquals(1080, Np.pick(vs, 2160)!!.res)
        assertEquals(480, Np.pick(vs, 240)!!.res)
    }

    @Test fun `sound is the original language, AAC first`() {
        val best = Np.bestAudio(listOf(a(m4a = false, bitrate = 160), a(bitrate = 128), a(original = false, bitrate = 256)))!!
        assertTrue(best.m4a && best.original)
    }

    @Test fun `YouTube's bot check is recognised from either engine`() {
        assertTrue(Yt.isBotCheck("ERROR: [youtube] itewFUwFPSo: Sign in to confirm you’re not a bot. Use --cookies-from-browser"))
        assertFalse(Yt.isBotCheck("ERROR: [youtube] abc: Private video. Sign in if you've been granted access"))
        val e = Np.failure(org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException("Sign in to confirm that you're not a bot"))
        assertTrue(e.botCheck)
    }

    @Test fun `the message names the VPN when one is on`() {
        Net.vpn.value = true
        assertEquals("YouTube is blocking your VPN. Turn it off and tap Retry.", Yt.botMessage())
        Net.vpn.value = false
        assertFalse(Yt.botMessage().contains("VPN"))
    }
}
