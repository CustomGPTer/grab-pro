package uk.jj.grabpro

import org.json.JSONObject

/**
 * Spots a YouTube page whose video YouTube is refusing to play, and puts it in plain words.
 *
 * YouTube refuses some connections (most often a VPN's shared address) unless the viewer is signed in.
 * The page still loads, with its title and comments, but the player shows only "Sign in to confirm
 * you're not a bot" or a bare "Video unavailable". Grab cannot change that answer; what it can do is say
 * what is going on and what usually gets round it, in a bar above the page.
 */
object Playback {

    enum class Kind { SIGN_IN, REFUSED }

    data class Notice(val kind: Kind, val vpn: Boolean) {
        val text: String
            get() = when {
                kind == Kind.SIGN_IN && vpn ->
                    "YouTube wants a sign-in before it will play this video. That usually happens on a VPN. " +
                        "Try another VPN location, or turn the VPN off for this video."
                kind == Kind.SIGN_IN ->
                    "YouTube wants a sign-in before it will play videos on this connection. " +
                        "Try again later, or on another connection."
                else ->
                    "YouTube won't play this video on this connection. A VPN is on, and YouTube often refuses " +
                        "VPN addresses. Try another VPN location, or turn the VPN off for this video."
            }
    }

    /** What the page check found: YouTube's own status word and reason, and the words on the player. */
    data class Seen(val status: String, val reason: String, val text: String, val ageGate: Boolean, val hasTitle: Boolean)

    /** Reads the page check's answer. Null when the page has nothing wrong to report. */
    fun parse(raw: String?): Seen? {
        if (raw.isNullOrBlank()) return null
        return try {
            val o = JSONObject(raw)
            Seen(o.optString("s"), o.optString("r"), o.optString("t"), o.optBoolean("a"), o.optBoolean("n"))
        } catch (_: Exception) { null }
    }

    // Refusals that have nothing to do with the connection. YouTube's own message already says what is needed.
    private val OWN_REASON_STATUS = setOf("AGE_VERIFICATION_REQUIRED", "AGE_CHECK_REQUIRED", "CONTENT_CHECK_REQUIRED", "LIVE_STREAM_OFFLINE")
    private val OWN_REASON_WORDS = Regex(
        "confirm your age|age[- ]restricted|inappropriate for some users|\\bprivate\\b|\\bmembers\\b|join this channel|" +
            "\\bpremium\\b|\\bpurchase\\b|\\brent\\b|\\bpremieres?\\b|live event|will begin|has been removed|" +
            "been terminated|no longer available|copyright|violat"
    )
    private val BOT_WORDS = listOf("not a bot", "not a robot")

    /**
     * Decides whether to say anything, and what.
     *
     * - A sign-in wall ("confirm you're not a bot", or YouTube's LOGIN_REQUIRED answer) is always explained.
     * - Any other refusal is explained only while a VPN is on and the video plainly exists (the page has its
     *   title): that is the case where a different address is likely to play it. A removed or private video
     *   is left to YouTube's own message.
     */
    fun classify(seen: Seen?, vpn: Boolean): Notice? {
        if (seen == null) return null
        val status = seen.status.uppercase()
        val words = (seen.reason + " " + seen.text).lowercase().replace('’', '\'')
        val bot = BOT_WORDS.any { it in words }
        if (!bot) {
            if (seen.ageGate || status in OWN_REASON_STATUS) return null
            if (OWN_REASON_WORDS.containsMatchIn(words)) return null
        }
        if (bot || status == "LOGIN_REQUIRED") return Notice(Kind.SIGN_IN, vpn)
        val refused = status == "UNPLAYABLE" || status == "ERROR" || (status.isEmpty() && seen.text.isNotBlank())
        return if (vpn && seen.hasTitle && refused) Notice(Kind.REFUSED, true) else null
    }

    /**
     * The page check. Runs only on YouTube. Answers "" when a video is loaded or nothing is wrong; otherwise
     * a small JSON object: s = YouTube's status word, r = its reason, t = the words on the player's error
     * screen, a = an age check, n = the page has a video title. It reads the page and changes nothing.
     */
    const val PROBE = "(function(){try{" +
        "if(!/(^|\\.)youtube(-nocookie)?\\.com$/.test(location.hostname))return '';" +
        "if(!/^\\/(watch|shorts\\/|embed\\/|live\\/)/.test(location.pathname))return '';" +
        "var v=document.querySelectorAll('video');" +
        "for(var i=0;i<v.length;i++){if((v[i].currentSrc||v[i].src)&&v[i].readyState>0)return ''}" +
        "var st='',rs='',age=false;" +
        "try{var p=document.getElementById('movie_player'),r=p&&p.getPlayerResponse&&p.getPlayerResponse(),s=r&&r.playabilityStatus;" +
        "if(s){st=String(s.status||'');rs=String(s.reason||'');age=!!s.desktopLegacyAgeGateReason}}catch(e){}" +
        "var el=null,l=document.querySelectorAll('.player-error-overlay,.error-screen-interstitial,ytm-player-error-message-renderer," +
        "yt-player-error-message-renderer,.ytp-error,.playability-error');" +
        "for(var j=0;j<l.length;j++){var b=l[j].getBoundingClientRect();if(b.width>=120&&b.height>=40){el=l[j];break}}" +
        "if(!el&&(!st||st==='OK'))return '';" +
        "var t=String(document.title||'').replace(/\\s*-\\s*YouTube\\s*$/,'').trim();" +
        "return JSON.stringify({s:st,r:rs.slice(0,160),t:(el?String(el.innerText||''):'').replace(/\\s+/g,' ').trim().slice(0,200)," +
        "a:age,n:!!t&&t!=='YouTube'})" +
        "}catch(e){return ''}})()"
}
