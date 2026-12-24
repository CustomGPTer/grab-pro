package uk.jj.grabpro.edit

import java.util.Locale
import uk.jj.grabpro.clipName

/** Formats Convert offers. Sound formats drop the picture. */
enum class Format(val label: String, val detail: String, val ext: String, val sound: Boolean) {
    MP4("MP4", "Video that plays everywhere", "mp4", false),
    MP3("MP3", "Sound only, plays everywhere", "mp3", true),
    M4A("M4A", "Sound only, smaller than MP3", "m4a", true),
    OPUS("Opus", "Sound only, smallest", "opus", true),
    WAV("WAV", "Sound only, uncompressed", "wav", true),
}

/** One edit. Times are milliseconds from the start of the file. */
sealed interface Op {
    /** [exact] re-encodes so the cut lands on the exact frame; otherwise it cuts at the nearest key frame, instantly. */
    data class Trim(val startMs: Long, val endMs: Long, val exact: Boolean) : Op
    data class Convert(val format: Format) : Op
    /** [level] 0 smallest, 1 balanced, 2 best quality. [side] limits the shorter side (0 = keep the size). */
    data class Compress(val level: Int, val side: Int) : Op
    data class Gif(val startMs: Long, val endMs: Long, val width: Int, val fps: Int) : Op
    /** Joins every input, in order, into one file. */
    data object Merge : Op
}

/**
 * Turns an edit into FFmpeg's instructions. Kept free of Android so it can be checked on a computer.
 * Video is written as H.264 + AAC in MP4, which every phone, computer and TV plays.
 */
object Recipes {
    val CRF = listOf(30, 26, 22)
    val AUDIO_KBPS = listOf(64, 96, 128)
    val SIDES = listOf(0, 1080, 720, 480)
    val GIF_WIDTHS = listOf(320, 480, 640)
    val GIF_FPS = listOf(10, 15, 20)
    /** Merged videos are made this size or smaller on the long side. */
    const val MERGE_MAX = 1920

    fun secs(ms: Long): String = String.format(Locale.US, "%.3f", ms.coerceAtLeast(0) / 1000.0)

    private fun ext(name: String) = name.substringAfterLast('.', "").lowercase()
    private fun base(name: String) = name.substringBeforeLast('.').ifBlank { name }

    /** The extension of what an edit writes. */
    fun outExt(op: Op, first: MediaInfo, inputName: String, anyVideo: Boolean = first.hasVideo): String = when (op) {
        is Op.Trim -> if (first.hasVideo && op.exact) "mp4" else ext(inputName).ifBlank { if (first.hasVideo) "mp4" else "m4a" }
        is Op.Convert -> op.format.ext
        is Op.Compress -> if (first.hasVideo) "mp4" else "m4a"
        is Op.Gif -> "gif"
        Op.Merge -> if (anyVideo) "mp4" else "m4a"
    }

    /** "Holiday.mp4" trimmed -> "Holiday (trimmed).mp4". */
    fun outName(op: Op, first: MediaInfo, inputName: String, anyVideo: Boolean = first.hasVideo): String {
        val tag = when (op) {
            is Op.Trim -> "trimmed"
            is Op.Convert -> "converted"
            is Op.Compress -> "compressed"
            is Op.Gif -> null
            Op.Merge -> "joined"
        }
        val b = clipName(base(inputName), 100)
        return (if (tag == null) b else "$b ($tag)") + "." + outExt(op, first, inputName, anyVideo)
    }

    /** How long the result will be, for the progress bar. */
    fun outLength(op: Op, infos: List<MediaInfo>): Long = when (op) {
        is Op.Trim -> op.endMs - op.startMs
        is Op.Gif -> op.endMs - op.startMs
        Op.Merge -> infos.sumOf { it.durationMs }
        else -> infos.first().durationMs
    }

    private val H264 = listOf("-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p")
    private val FAST_START = listOf("-movflags", "+faststart")

    /** Scale filter keeping the shape, so the shorter side is at most [side] (and never made bigger). */
    fun scaleFor(info: MediaInfo, side: Int): String? {
        if (side <= 0 || !info.hasVideo) return null
        val short = minOf(info.width, info.height)
        if (short in 1..side) return null
        return if (info.portrait) "scale=$side:-2" else "scale=-2:$side"
    }

    /** H.264 needs an even width and height, which a few videos don't have: those lose a one-pixel edge. */
    private val EVEN = listOf("-vf", "crop=trunc(iw/2)*2:trunc(ih/2)*2")
    private fun even(info: MediaInfo) = if (info.width % 2 != 0 || info.height % 2 != 0) EVEN else emptyList()

    /** Room needed to make and save a result, for inputs of [bytes]. [copies] is 2 when saving makes a second copy. */
    fun roomFor(op: Op, bytes: Long, infos: List<MediaInfo>, copies: Int): Long {
        val whole = infos.first().durationMs
        val size = when (op) {
            is Op.Trim -> if (whole > 0) (bytes * ((op.endMs - op.startMs).toDouble() / whole).coerceIn(0.0, 1.0)).toLong() else bytes
            is Op.Compress, is Op.Gif -> bytes / 2
            else -> bytes
        }
        return size * copies + 200L * 1024 * 1024
    }

    /** FFmpeg arguments (after the common ones) to make [out] from [inputs] (paths or local addresses). */
    fun args(op: Op, inputs: List<String>, infos: List<MediaInfo>, out: String): List<String> {
        val first = infos.first()
        val input = inputs.first()
        val outExt = ext(out)
        return when (op) {
            is Op.Trim -> {
                val cut = listOf("-ss", secs(op.startMs), "-to", secs(op.endMs), "-i", input, "-map", "0:v?", "-map", "0:a?", "-map_metadata", "0")
                if (first.hasVideo && op.exact)
                    cut + even(first) + H264 + listOf("-crf", "20", "-c:a", "aac", "-b:a", "192k") + FAST_START + out
                else
                    cut + listOf("-map", "0:s?", "-c", "copy", "-avoid_negative_ts", "make_zero") + (if (outExt == "mp4" || outExt == "m4a") FAST_START else emptyList()) + out
            }

            is Op.Convert -> {
                val f = op.format
                val head = listOf("-i", input, "-map_metadata", "0")
                when {
                    f == Format.MP4 && first.vcodec == "h264" && (first.acodec == "aac" || !first.hasAudio) ->
                        head + listOf("-map", "0:v?", "-map", "0:a?", "-c", "copy") + FAST_START + out
                    f == Format.MP4 ->
                        head + listOf("-map", "0:v?", "-map", "0:a?") + even(first) + H264 + listOf("-crf", "20", "-c:a", "aac", "-b:a", "192k") + FAST_START + out
                    f == Format.MP3 -> head + listOf("-vn", "-c:a", "libmp3lame", "-q:a", "0") + out
                    f == Format.M4A && first.acodec == "aac" -> head + listOf("-vn", "-c:a", "copy") + FAST_START + out
                    f == Format.M4A -> head + listOf("-vn", "-c:a", "aac", "-b:a", "192k") + FAST_START + out
                    f == Format.OPUS -> head + listOf("-vn", "-c:a", "libopus", "-b:a", "160k") + out
                    else -> head + listOf("-vn", "-c:a", "pcm_s16le") + out
                }
            }

            is Op.Compress -> {
                val level = op.level.coerceIn(0, 2)
                if (!first.hasVideo) listOf("-i", input, "-vn", "-map_metadata", "0", "-c:a", "aac", "-b:a", "${AUDIO_KBPS[level]}k") + FAST_START + out
                else {
                    val vf = scaleFor(first, op.side)
                    listOf("-i", input, "-map", "0:v:0", "-map", "0:a?", "-map_metadata", "0") +
                        (if (vf != null) listOf("-vf", vf) else even(first)) +
                        H264 + listOf("-crf", CRF[level].toString(), "-c:a", "aac", "-b:a", if (level == 0) "96k" else "128k") + FAST_START + out
                }
            }

            is Op.Gif -> {
                val long = if (first.portrait) "-1:${op.width}" else "${op.width}:-1"
                val graph = "[0:v]fps=${op.fps},scale=$long:flags=lanczos,split[a][b];[a]palettegen=stats_mode=diff[p];[b][p]paletteuse=dither=bayer:bayer_scale=4"
                listOf("-ss", secs(op.startMs), "-to", secs(op.endMs), "-i", input, "-filter_complex", graph, "-loop", "0", out)
            }

            Op.Merge -> merge(inputs, infos, out)
        }
    }

    /** The picture size a merge is made at: the first video's, made even and no bigger than [MERGE_MAX]. */
    fun mergeSize(infos: List<MediaInfo>): Pair<Int, Int>? {
        val v = infos.firstOrNull { it.hasVideo && it.width > 0 && it.height > 0 } ?: return null
        var w = v.width; var h = v.height
        val long = maxOf(w, h)
        if (long > MERGE_MAX) { w = w * MERGE_MAX / long; h = h * MERGE_MAX / long }
        return (w / 2 * 2).coerceAtLeast(2) to (h / 2 * 2).coerceAtLeast(2)
    }

    /**
     * Joins the inputs one after another. Each is fitted to one picture size (with black bars where the shape
     * differs) and one sound format, so clips from different sources can be joined. A clip without sound gets
     * silence; a sound file among videos gets a black picture.
     */
    private fun merge(inputs: List<String>, infos: List<MediaInfo>, out: String): List<String> {
        val size = mergeSize(infos)
        val args = ArrayList<String>()
        inputs.forEach { args += listOf("-i", it) }
        var extra = inputs.size
        val graph = StringBuilder()
        val pairs = StringBuilder()
        infos.forEachIndexed { i, info ->
            val len = secs(info.durationMs.coerceAtLeast(100))
            if (size != null) {
                val (w, h) = size
                val vIn = if (info.hasVideo) "$i:v:0" else {
                    args += listOf("-f", "lavfi", "-t", len, "-i", "color=c=black:s=${w}x$h:r=30"); "${extra++}:v"
                }
                graph.append("[$vIn]scale=$w:$h:force_original_aspect_ratio=decrease,pad=$w:$h:(ow-iw)/2:(oh-ih)/2,setsar=1,fps=30,format=yuv420p[v$i];")
            }
            val aIn = if (info.hasAudio) "$i:a:0" else {
                args += listOf("-f", "lavfi", "-t", len, "-i", "anullsrc=r=48000:cl=stereo"); "${extra++}:a"
            }
            graph.append("[$aIn]aresample=48000,aformat=sample_fmts=fltp:channel_layouts=stereo[a$i];")
            if (size != null) pairs.append("[v$i]")
            pairs.append("[a$i]")
        }
        val n = infos.size
        if (size != null) {
            graph.append("${pairs}concat=n=$n:v=1:a=1[v][a]")
            args += listOf("-filter_complex", graph.toString(), "-map", "[v]", "-map", "[a]") + H264 + listOf("-crf", "21", "-c:a", "aac", "-b:a", "160k") + FAST_START + out
        } else {
            graph.append("${pairs}concat=n=$n:v=0:a=1[a]")
            args += listOf("-filter_complex", graph.toString(), "-map", "[a]", "-c:a", "aac", "-b:a", "192k") + FAST_START + out
        }
        return args
    }
}
