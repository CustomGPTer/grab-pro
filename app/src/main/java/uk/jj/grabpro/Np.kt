package uk.jj.grabpro

import android.content.Context
import android.util.Log
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import uk.jj.grabpro.edit.Ff
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The YouTube engine: NewPipe Extractor, which reads YouTube in Java on the phone itself. It is tried first for
 * a single YouTube video; yt-dlp ([Yt]) is the backup if it fails. Playlists, channels and every other site
 * stay with yt-dlp.
 *
 * The files are fetched with [FileFetcher] (several parts at once, pause and resume) and joined with FFmpeg.
 */
object Np {
    const val VERSION = "0.27.1"

    /** YouTube refuses requests in pieces much larger than this, so each request asks for at most 10 MB. */
    private const val CHUNK = 10L * 1024 * 1024
    private const val BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    @Volatile private var started = false

    private fun ensure() {
        if (started) return
        synchronized(this) {
            if (!started) {
                NewPipe.init(HttpDownloader, Localization("en", "GB"), ContentCountry("GB"))
                started = true
            }
        }
    }

    // ---- which addresses it takes ----

    private val HOSTS = setOf("youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be", "youtube-nocookie.com")

    /** Any YouTube address (used to leave out advice that cannot work on YouTube). */
    fun isYouTube(url: String?): Boolean = host(url)?.let { it in HOSTS } == true

    /** A link to one YouTube video: a watch page, a short, a live replay or an embed. Not a playlist or channel. */
    fun handles(url: String?): Boolean {
        val u = try { URI(url) } catch (_: Exception) { return false }
        val host = host(url) ?: return false
        if (host !in HOSTS) return false
        val path = u.path.orEmpty()
        return when {
            host == "youtu.be" -> path.length > 1
            path == "/watch" -> u.rawQuery.orEmpty().split('&').any { it.startsWith("v=") && it.length > 2 }
            else -> listOf("/shorts/", "/live/", "/embed/", "/v/").any { path.startsWith(it) && path.length > it.length }
        }
    }

    private fun host(url: String?): String? = try { URI(url).host?.lowercase()?.removePrefix("www.") } catch (_: Exception) { null }

    // ---- what a video offers, reduced to what decides the choice ----

    /** One video format. [res] is the shorter side, so a portrait short is "1080p" like a landscape video. */
    internal data class V(
        val res: Int, val fps: Int, val h264: Boolean, val bitrate: Int, val size: Long, val muxed: Boolean,
        val url: String, val ext: String,
    )

    /** One sound track. [original] is false for dubbed or described tracks. */
    internal data class A(val m4a: Boolean, val original: Boolean, val bitrate: Int, val size: Long, val url: String, val ext: String)

    private fun resOf(s: VideoStream): Int {
        val fromSize = listOf(s.height, s.width).filter { it > 0 }.minOrNull()
        if (fromSize != null) return fromSize
        return Regex("""(\d{3,4})p""").find(s.getResolution().orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: 0
    }

    private fun fpsOf(s: VideoStream): Int =
        s.fps.takeIf { it > 0 } ?: Regex("""p(\d{2,3})""").find(s.getResolution().orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: 30

    private fun sizeOf(len: Long?): Long = if (len != null && len > 0) len else 0

    internal fun videos(info: StreamInfo): List<V> =
        (info.videoOnlyStreams.orEmpty() + info.videoStreams.orEmpty())
            .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.isUrl && it.content.startsWith("http") }
            .mapNotNull { s ->
                val res = resOf(s).takeIf { it > 0 } ?: return@mapNotNull null
                V(
                    res = res, fps = fpsOf(s), h264 = s.codec.orEmpty().startsWith("avc"),
                    bitrate = s.bitrate, size = sizeOf(s.itagItem?.contentLength), muxed = !s.isVideoOnly(),
                    url = s.content, ext = s.format?.suffix ?: "mp4",
                )
            }

    internal fun audios(info: StreamInfo): List<A> =
        info.audioStreams.orEmpty()
            .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.isUrl && it.content.startsWith("http") }
            .map { s: AudioStream ->
                A(
                    m4a = s.format == MediaFormat.M4A,
                    original = s.audioTrackType == null || s.audioTrackType == AudioTrackType.ORIGINAL,
                    bitrate = s.averageBitrate.takeIf { it > 0 } ?: s.bitrate,
                    size = sizeOf(s.itagItem?.contentLength), url = s.content, ext = s.format?.suffix ?: "m4a",
                )
            }

    /** Within one resolution, the format that is saved: highest frame rate, then H.264 (plays anywhere), then bitrate. */
    private val VIDEO_ORDER = compareBy<V>({ it.fps }, { it.h264 }, { it.bitrate })

    /** The sound that goes with a video or is saved alone: the original language, then M4A (AAC), then bitrate. */
    internal fun bestAudio(list: List<A>): A? = list.maxWithOrNull(compareBy<A>({ it.original }, { it.m4a }, { it.bitrate }))

    /** The format for a chosen resolution: that one if offered, else the nearest below, else the nearest above. 0 = best. */
    internal fun pick(list: List<V>, res: Int): V? {
        if (list.isEmpty()) return null
        val target = when {
            res <= 0 -> list.maxOf { it.res }
            list.any { it.res <= res } -> list.filter { it.res <= res }.maxOf { it.res }
            else -> list.minOf { it.res }
        }
        return list.filter { it.res == target }.maxWithOrNull(VIDEO_ORDER)
    }

    /**
     * One tile per resolution the video really has, highest first, then the two audio-only options. Each tile
     * carries the exact size YouTube states for what will be saved (picture plus sound); unknown means no size.
     */
    internal fun choices(vs: List<V>, aus: List<A>): List<Choice> {
        val sound = bestAudio(aus)
        val out = ArrayList<Choice>()
        for (res in vs.map { it.res }.distinct().sortedDescending()) {
            val v = pick(vs, res) ?: continue
            val total = when {
                v.size <= 0 -> 0
                v.muxed -> v.size
                sound != null && sound.size > 0 -> v.size + sound.size
                else -> 0
            }
            out += Choice("${res}p", if (v.fps > 30) "${v.fps}fps" else "", res, null, total)
        }
        // No picture formats (a live stream, or a page NewPipe can't fully read): let yt-dlp have it.
        if (out.isEmpty()) throw EngineException("YouTube offered no formats Grab Pro can save.", "newpipe: no progressive video formats")
        out += Choice("M4A", "Audio", 0, "m4a", if (sound != null && sound.m4a) sound.size else 0)
        out += Choice("MP3", "Audio", 0, "mp3")
        return out
    }

    // ---- looking a video up ----

    private fun info(url: String): StreamInfo {
        ensure()
        return try {
            StreamInfo.getInfo(ServiceList.YouTube, url)
        } catch (e: Exception) {
            throw failure(e)
        }
    }

    /** The video's title and the qualities it really has. Blocking: call off the main thread. */
    fun lookup(url: String): Lookup.Video {
        val i = info(url)
        return Lookup.Video(i.name?.ifBlank { null } ?: "Video", choices(videos(i), audios(i)))
    }

    // ---- downloading ----

    /** Headers YouTube expects for a file address, which depend on the kind of player that address was made for. */
    internal fun headers(url: String): FileFetcher.Headers = when {
        YoutubeParsingHelper.isVisionOsStreamingUrl(url) ->
            FileFetcher.Headers(YoutubeParsingHelper.getVisionOsUserAgent(NewPipe.getPreferredLocalization()), null, null)
        else -> FileFetcher.Headers(BROWSER_UA, "https://www.youtube.com/", null)
    }

    /**
     * Saves [task] into [tmp] and returns the finished file (MP4, M4A or MP3). [progress] gets
     * (phase, bytes saved, total or -1, bytes a second). Throws [FileFetcher.Stopped] when paused or cancelled;
     * the parts fetched so far are kept in [tmp] so a resume carries on.
     */
    fun download(
        ctx: Context, task: Task, tmp: File, stopped: () -> Boolean,
        progress: (String, Long, Long, Long) -> Unit,
    ): File {
        progress("Reading video", 0, -1, 0)
        var i = info(task.url)
        val vs = videos(i)
        val aus = audios(i)
        val name = safeFileName(task.fixedName ?: task.title).ifBlank { "video" }
        val audioOnly = task.audioFormat != null

        val video = if (audioOnly) null else pick(vs, task.res)
        val sound = if (video?.muxed == true) null else bestAudio(aus)
        if (video == null && sound == null) throw EngineException("YouTube offered no formats Grab Pro can save.", "newpipe: nothing to fetch")
        if (!audioOnly && video == null) throw EngineException("YouTube offered no picture for this video.", "newpipe: no video formats")

        // The two files are fetched one after the other; progress counts across both.
        val total = listOfNotNull(video?.size, sound?.size).let { s -> if (s.all { it > 0 }) s.sum() else -1L }
        var before = 0L
        /**
         * Fetches one file. Now and then YouTube hands out an address that refuses every request (403); it is not
         * worth retrying, so the video is read again for fresh addresses (up to three times), keeping what was saved.
         */
        fun fetch(first: String, dir: String, again: (StreamInfo) -> String?): File {
            var url = first
            var refreshes = 0
            while (true) {
                // A pause between the files is noticed here.
                if (stopped()) throw FileFetcher.Stopped()
                try {
                    val (f, p) = FileFetcher.fetch(task.id, url, File(tmp, dir), headers(url), Yt.connections(), Yt.limitBytes(), CHUNK, retryForbidden = false) { done, _, speed ->
                        progress("Downloading", before + done, total, speed)
                    }
                    before += if (p.size > 0) p.size else f.length()
                    return f
                } catch (e: FileFetcher.Forbidden) {
                    if (++refreshes > 3) throw EngineException("YouTube kept refusing the download. Wait a minute and tap Retry.", "newpipe: 403 after $refreshes fresh addresses")
                    progress("Reconnecting", before, total, 0)
                    Thread.sleep(1500L * refreshes)
                    i = info(task.url)
                    url = again(i) ?: throw EngineException("YouTube no longer offers this quality.", "newpipe: format gone after refresh")
                }
            }
        }
        val vFile = video?.let { fetch(it.url, "np-video") { s -> pick(videos(s), task.res)?.url } }
        val aFile = sound?.let { fetch(it.url, "np-audio") { s -> bestAudio(audios(s))?.url } }
        if (stopped()) throw FileFetcher.Stopped()

        // What is made from the parts goes in a folder of its own, apart from the parts and from anything of yt-dlp's.
        val made = File(tmp, "np-out").apply { mkdirs() }
        val meta = listOf("-metadata", "title=${i.name.orEmpty()}", "-metadata", "artist=${i.uploaderName.orEmpty()}")
        val cover = if (audioOnly && Prefs.coverArt.value) thumbnail(i, made) else null
        val subs = if (!audioOnly && Prefs.subtitles.value) subtitles(i, made) else null
        val cut = task.section?.split('-')?.takeIf { it.size == 2 }?.let { listOf("-ss", it[0], "-to", it[1]) }.orEmpty()
        val length = (i.duration * 1000).coerceAtLeast(1)

        fun ff(args: List<String>, out: File, phase: String): Boolean {
            out.delete()
            val cancel = AtomicBoolean(false)
            val watch = thread(isDaemon = true) { try { while (!cancel.get()) { if (stopped()) cancel.set(true); Thread.sleep(300) } } catch (_: InterruptedException) { } }
            val r = try {
                Ff.run(ctx, args + out.absolutePath, length, cancel) { f -> progress(phase, (f * 100).toLong(), 100, 0) }
            } finally { watch.interrupt() }
            if (r.cancelled || stopped()) throw FileFetcher.Stopped()
            if (!r.ok) Log.w(App.TAG, "ffmpeg ($phase): ${r.log.takeLast(800)}")
            return r.ok && out.length() > 0
        }

        if (audioOnly) {
            val a = aFile ?: throw EngineException("YouTube offered no sound for this video.", "newpipe: no audio")
            val mp3 = task.audioFormat == "mp3"
            val out = File(made, "$name.${if (mp3) "mp3" else "m4a"}")
            val codec = when {
                mp3 -> listOf("-c:a", "libmp3lame", "-q:a", "0", "-id3v2_version", "3")
                sound?.m4a == true -> listOf("-c:a", "copy")
                else -> listOf("-c:a", "aac", "-b:a", "192k")
            }
            fun args(withCover: Boolean) = buildList {
                addAll(cut); add("-i"); add(a.absolutePath)          // one input, so cutting it here is exact
                if (withCover && cover != null) { add("-i"); add(cover.absolutePath) }
                addAll(listOf("-map", "0:a:0"))
                if (withCover && cover != null) addAll(listOf("-map", "1:v:0", "-c:v", "mjpeg", "-disposition:v:0", "attached_pic"))
                addAll(codec); addAll(meta)
            }
            if (cover != null && ff(args(true), out, if (mp3) "Converting audio" else "Finishing")) return out
            if (ff(args(false), out, if (mp3) "Converting audio" else "Finishing")) return out
            throw EngineException("The sound was saved but couldn't be turned into ${if (mp3) "MP3" else "M4A"}.", "ffmpeg audio failed")
        }

        val v = vFile!!
        val out = File(made, "$name.mp4")
        // Just a part: join the whole video first, then cut that single file, so picture, sound and subtitles
        // are cut together and stay in step (cutting the separate inputs could leave the sound out of sync).
        val joined = if (cut.isEmpty()) out else File(made, "joined.mp4")
        fun args(withSubs: Boolean) = buildList {
            add("-i"); add(v.absolutePath)
            if (aFile != null) { add("-i"); add(aFile.absolutePath) }
            val subIndex = if (aFile != null) 2 else 1
            if (withSubs && subs != null) { add("-i"); add(subs.first.absolutePath) }
            addAll(listOf("-map", "0:v:0"))
            addAll(listOf("-map", if (aFile != null) "1:a:0" else "0:a:0?"))
            if (withSubs && subs != null) addAll(listOf("-map", "$subIndex:0", "-c:s", "mov_text", "-metadata:s:s:0", "language=${subs.second}"))
            addAll(listOf("-c:v", "copy", "-c:a", "copy", "-movflags", "+faststart"))
            addAll(meta)
        }
        val ok = (subs != null && ff(args(true), joined, "Finishing")) || ff(args(false), joined, "Finishing")
        if (!ok) throw EngineException("The video was downloaded but its picture and sound couldn't be joined.", "ffmpeg merge failed")
        if (cut.isEmpty()) return out
        if (ff(cut + listOf("-i", joined.absolutePath, "-map", "0", "-c", "copy", "-avoid_negative_ts", "make_zero", "-movflags", "+faststart"), out, "Cutting")) {
            joined.delete()
            return out
        }
        throw EngineException("The video was downloaded but the part you chose couldn't be cut out.", "ffmpeg cut failed")
    }

    /** The largest thumbnail, saved for use as album art. Null if there is none or it won't download. */
    private fun thumbnail(i: StreamInfo, tmp: File): File? = try {
        val url = i.thumbnails.orEmpty().maxByOrNull { it.height }?.url ?: return null
        small(url, File(tmp, "cover.img"))
    } catch (e: Exception) { Log.w(App.TAG, "cover: ${e.message}"); null }

    /** Real subtitles (not machine captions) in the phone's language, else English. File and 3-letter language. */
    private fun subtitles(i: StreamInfo, tmp: File): Pair<File, String>? = try {
        // Real subtitles only. YouTube lists them as TTML; its caption address hands out WebVTT when asked (fmt=vtt).
        val real = i.subtitles.orEmpty().filter { !it.isAutoGenerated && it.isUrl && it.content.startsWith("http") }
            .sortedBy { if (it.format == MediaFormat.VTT) 0 else 1 }
        val wanted = Yt.subtitleLanguages().split(',').map { it.removeSuffix(".*") }.distinct()
        val s = wanted.firstNotNullOfOrNull { lang -> real.firstOrNull { it.languageTag.orEmpty().substringBefore('-').equals(lang, true) } }
        val address = if (s == null || s.format == MediaFormat.VTT) s?.content
            else if (Regex("""[?&]fmt=""").containsMatchIn(s.content)) s.content.replace(Regex("""([?&]fmt=)[^&]*"""), "$1vtt")
            else s.content + "&fmt=vtt"
        if (s == null || address == null) null else small(address, File(tmp, "subs.vtt"))?.takeIf { it.readText().trimStart('\uFEFF').startsWith("WEBVTT") }?.let { f ->
            f to (try { s.locale?.isO3Language } catch (_: Exception) { null } ?: "und")
        }
    } catch (e: Exception) { Log.w(App.TAG, "subtitles: ${e.message}"); null }

    private fun small(url: String, to: File): File? {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", BROWSER_UA)
            if (c.responseCode !in 200..299) return null
            c.inputStream.use { input -> to.outputStream().use { input.copyTo(it) } }
            return to.takeIf { it.length() > 0 }
        } finally { c.disconnect() }
    }

    // ---- errors ----

    /** NewPipe's reasons, in the same plain words as yt-dlp's. YouTube's bot check is marked so the VPN can be named. */
    internal fun failure(e: Throwable): EngineException {
        if (e is EngineException) return e
        val log = "Grab Pro ${BuildConfig.VERSION_NAME} · NewPipe Extractor $VERSION\n${e.javaClass.simpleName}: ${e.message}\n" +
            e.stackTraceToString().take(3000)
        return when (e) {
            is SignInConfirmNotBotException, is ReCaptchaException -> EngineException(Yt.botMessage(), log, botCheck = true)
            is AgeRestrictedContentException -> EngineException("YouTube only shows this video to signed-in adults.", log)
            is GeographicRestrictionException -> EngineException("The site says this video is not available in your region.", log)
            is PrivateContentException -> EngineException("This video is private.", log)
            is PaidContentException -> EngineException("This video is for paying members only.", log)
            is ContentNotAvailableException -> EngineException(e.message?.takeIf { it.isNotBlank() && it.length < 200 } ?: "YouTube says this video isn't available.", log)
            is IOException -> EngineException("Could not reach the site. Check your connection.", log)
            else -> EngineException("YouTube's page couldn't be read.", log)
        }
    }

    /** NewPipe's web requests, made with Android's own HTTP client. */
    private object HttpDownloader : Downloader() {
        override fun execute(request: Request): Response {
            val c = URL(request.url()).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 20_000
                c.readTimeout = 30_000
                c.instanceFollowRedirects = true
                c.requestMethod = request.httpMethod()
                c.setRequestProperty("User-Agent", BROWSER_UA)
                // Set, not added: NewPipe's own User-Agent must replace the default rather than sit beside it.
                request.headers().forEach { (k, vs) ->
                    if (k != null && vs.isNotEmpty()) {
                        c.setRequestProperty(k, vs[0])
                        vs.drop(1).forEach { c.addRequestProperty(k, it) }
                    }
                }
                request.dataToSend()?.let { body ->
                    c.doOutput = true
                    c.outputStream.use { it.write(body) }
                }
                val code = c.responseCode
                if (code == 429) throw ReCaptchaException("reCaptcha Challenge requested", request.url())
                val body = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
                val headers = c.headerFields.filterKeys { it != null }
                return Response(code, c.responseMessage, headers, body, c.url.toString())
            } finally {
                c.disconnect()
            }
        }
    }
}
