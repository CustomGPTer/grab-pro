package uk.jj.grabpro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When Grab explains a video that YouTube will not play, and when it stays quiet. */
class PlaybackTest {

    private fun seen(status: String = "", reason: String = "", text: String = "", age: Boolean = false, title: Boolean = true) =
        Playback.Seen(status, reason, text, age, title)

    @Test fun `the page check's answer is read`() {
        val s = Playback.parse("""{"s":"LOGIN_REQUIRED","r":"Sign in to confirm you’re not a bot","t":"Sign in","a":false,"n":true}""")
        assertNotNull(s)
        assertEquals("LOGIN_REQUIRED", s!!.status)
        assertTrue(s.hasTitle)
        assertNull(Playback.parse(""))
        assertNull(Playback.parse(null))
        assertNull(Playback.parse("not json"))
    }

    @Test fun `a sign-in wall is explained, with the VPN advice only while a VPN is on`() {
        val wall = seen("LOGIN_REQUIRED", "Sign in to confirm you’re not a bot")
        val onVpn = Playback.classify(wall, vpn = true)
        assertEquals(Playback.Kind.SIGN_IN, onVpn?.kind)
        assertTrue("VPN location" in onVpn!!.text)
        val offVpn = Playback.classify(wall, vpn = false)
        assertEquals(Playback.Kind.SIGN_IN, offVpn?.kind)
        assertTrue("VPN" !in offVpn!!.text)
    }

    @Test fun `the bot wording is recognised from the words on the player alone`() {
        assertEquals(Playback.Kind.SIGN_IN, Playback.classify(seen(text = "Sign in to confirm that you're not a bot This helps protect our community"), vpn = false)?.kind)
    }

    @Test fun `a bare Video unavailable is explained only on a VPN and only when the video exists`() {
        val bare = seen("ERROR", "Video unavailable", "Video unavailable")
        assertEquals(Playback.Kind.REFUSED, Playback.classify(bare, vpn = true)?.kind)
        assertNull(Playback.classify(bare, vpn = false))
        assertNull(Playback.classify(bare.copy(hasTitle = false), vpn = true))
        // No status word from the player, only its error screen.
        assertEquals(Playback.Kind.REFUSED, Playback.classify(seen(text = "Video unavailable"), vpn = true)?.kind)
        assertEquals(Playback.Kind.REFUSED, Playback.classify(seen("UNPLAYABLE", "The uploader has not made this video available in your country"), vpn = true)?.kind)
    }

    @Test fun `refusals with their own reason are left to YouTube's message`() {
        assertNull(Playback.classify(seen("LOGIN_REQUIRED", "Sign in to confirm your age", age = true), vpn = true))
        assertNull(Playback.classify(seen("LOGIN_REQUIRED", "Sign in to confirm your age"), vpn = true))
        assertNull(Playback.classify(seen("AGE_VERIFICATION_REQUIRED"), vpn = true))
        assertNull(Playback.classify(seen("LOGIN_REQUIRED", "This video is private"), vpn = true))
        assertNull(Playback.classify(seen("UNPLAYABLE", "Join this channel to get access to members-only content"), vpn = true))
        assertNull(Playback.classify(seen("LIVE_STREAM_OFFLINE", "Premieres in 2 hours"), vpn = true))
        assertNull(Playback.classify(seen("ERROR", "This video has been removed by the uploader"), vpn = true))
        assertNull(Playback.classify(seen("UNPLAYABLE", "This video requires payment to watch", "Rent or purchase"), vpn = true))
    }

    @Test fun `ordinary words that only contain a reason word do not silence the message`() {
        assertEquals(Playback.Kind.REFUSED, Playback.classify(seen("UNPLAYABLE", "This video is currently unavailable"), vpn = true)?.kind)
        assertEquals(Playback.Kind.REFUSED, Playback.classify(seen("ERROR", "This content isn't available, try a different video"), vpn = true)?.kind)
    }

    @Test fun `nothing is said when the page has nothing wrong`() {
        assertNull(Playback.classify(null, vpn = true))
        assertNull(Playback.classify(seen("OK"), vpn = true))
        assertNull(Playback.classify(seen(""), vpn = true))
    }
}
