package ru.kadrograd

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.CacheControl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.BufferedSource
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Full Blender Foundation releases, matched to Zona's exact catalog IDs. */
internal object BlenderUhd {
    private const val origin = "https://upload.wikimedia.org/wikipedia/commons"
    private const val prefixSize = 65_536
    private const val maxTailSize = 1_048_576L
    private const val tailWindowPadding = 65_536L
    private val byteRange = Regex("""bytes=(\d+)-(\d*)""")
    private val widths = mapOf(1440 to 2560, 1080 to 1920, 720 to 1280, 480 to 854, 360 to 640, 240 to 426)
    private val verified = ConcurrentHashMap<String, Pair<Long, Video>>()
    val headers = mapOf("User-Agent" to "Kadrograd/1.1 (https://github.com/davdan229/kadrograd)")

    data class Film(val slug: String, val kpId: Int, val path: String, val seconds: Int, val mp4: String? = null)
    data class Edition(val film: Film, val title: String, val year: Int, val poster: String, val plot: String)
    data class CueBlock(val start: Long, val bytes: ByteArray)
    data class Video(val url: String, val variant: ZonaTracks.Variant, val quality: Int, val size: Long,
        val cues: CueBlock? = null) {
        val container get() = if (url.endsWith(".mp4")) "MP4" else "WebM"
    }
    val films = listOf(
        Film("bolshoi-bak", 420145, "c/c0/Big_Buck_Bunny_4K.webm", 635,
            "https://distribution.bbb3d.renderfarming.net/video/mp4/bbb_sunflower_2160p_30fps_normal.mp4"),
        Film("sintel", 566766, "f/f1/Sintel_movie_4K.webm", 888),
        Film("slezy-stali", 694072, "1/10/Tears_of_Steel_in_4k_-_Official_Blender_Foundation_release.webm", 734),
    )
    val editions = listOf(
        Edition(Film("charge", 0, "7/7a/Charge_-_Blender_Open_Movie-full_movie.webm", 263),
            "Заряд (Charge)", 2022,
            "https://studio.blender.org/files/public/thumbnail/34/34b00ffed48256e3a873c31c574e8f08/34b00ffed48256e3a873c31c574e8f08.jpg",
            "В мире, где не хватает энергии, пожилой мужчина пробирается на завод батарей и сталкивается с охранным роботом."),
        Edition(Film("glass-half", 0, "0/02/Glass_Half_-_Blender_Open_Movie-full_movie.webm", 193),
            "Наполовину полный (Glass Half)", 2015,
            "https://studio.blender.org/files/public/thumbnail/ca/e4/cae4b30a27c3a0fe21d494d20b4fce83_m.webp",
            "Два посетителя галереи спорят об искусстве, пока не находят картину, которая нравится обоим."),
        Edition(Film("singularity", 0, "f/f2/SINGULARITY_-_Blender_Open_Movie-full_movie.webm", 391),
            "Сингулярность (Singularity)", 2026,
            "https://studio.blender.org/files/public/thumbnail/b0/e4/b0e42f5463a4dba3adf6386d9dd0f048_m.webp",
            "Космическое событие разрушает ледяной дом маленького существа. Оно ищет убежище среди светящихся обитателей космоса."),
    )

    suspend fun uhd(film: Film): Video? = officialMp4(film) ?: verify("$origin/${film.path}", 2160, film.seconds)
        ?: transcode(film, 2160)

    fun videoInterceptor(url: String): Interceptor? =
        verified[url]?.second?.let { rangeInterceptor(it.url, it.size, it.cues) }

    internal fun rangeInterceptor(url: String, size: Long, cues: CueBlock? = null) = Interceptor { chain ->
        val request = chain.request()
        if (request.method != "GET" || request.url.toString() != url) {
            return@Interceptor chain.proceed(request)
        }

        val header = request.header("Range")
        val bounds = header?.let(byteRange::matchEntire)
        if (header != null && bounds == null) return@Interceptor chain.proceed(request)
        val start = if (bounds == null) 0L else bounds.groupValues[1].toLongOrNull()
            ?: return@Interceptor chain.proceed(request)
        val end = bounds?.groupValues?.get(2)?.takeIf(String::isNotEmpty)?.let {
            it.toLongOrNull() ?: return@Interceptor chain.proceed(request)
        }?.coerceAtMost(size - 1) ?: (size - 1)
        if (start > end) return@Interceptor chain.proceed(request)

        // A short cached response at a valid offset can look like EOF to the WebM extractor.
        val builder = request.newBuilder().header("Accept-Encoding", "identity")
        if (header != null) builder.header("Range", "bytes=$start-$end")
        val range = builder.build()
        val expected = "bytes $start-$end/$size"
        val length = end - start + 1
        if (cues != null && start == cues.start && cues.bytes.size.toLong() == length) {
            return@Interceptor Response.Builder().request(range).protocol(Protocol.HTTP_1_1)
                .code(206).message("Partial Content")
                .header("Content-Range", expected).header("Content-Length", length.toString())
                .body(cues.bytes.toResponseBody("video/webm".toMediaType())).build()
        }
        fun Response.matches(from: Long = start): Boolean {
            val declared = body.contentLength()
            if (declared != -1L && declared != end - from + 1) return false
            return when (code) {
                200 -> from == 0L && end + 1 == size && header("Content-Range") == null
                206 -> header("Content-Range") == "bytes $from-$end/$size"
                else -> false
            }
        }
        val response = chain.proceed(range)
        if (response.matches() || (!response.isSuccessful && response.code != 416)) {
            return@Interceptor response
        }
        response.close()
        val retryRequest = range.newBuilder().cacheControl(CacheControl.FORCE_NETWORK)
        val isShortTail = start > 0L && end == size - 1 && length <= maxTailSize
        val isWikimedia = request.url.host == "upload.wikimedia.org"
        if (isShortTail) {
            // Some caches return the whole object for the WebM cue index request.
            retryRequest.header("Range", "bytes=-$length")
            if (isWikimedia) {
                retryRequest.url(request.url.newBuilder().setQueryParameter("download", "1").build())
            }
        }
        val retry = chain.proceed(retryRequest.build())
        if (retry.matches() || (!retry.isSuccessful && retry.code != 416)) {
            return@Interceptor retry.newBuilder().request(range).build()
        }
        var received = retry.header("Content-Range") ?: "HTTP ${retry.code}"
        retry.close()
        if (isShortTail && isWikimedia && start > tailWindowPadding) {
            val earlier = start - tailWindowPadding
            val window = chain.proceed(range.newBuilder().cacheControl(CacheControl.FORCE_NETWORK)
                .header("Range", "bytes=$earlier-$end").build())
            if (window.matches(earlier)) {
                // Present only the requested bytes to Media3 after discarding the bounded prefix.
                val body = window.body
                val source = body.source()
                try { source.skip(tailWindowPadding) }
                catch (error: IOException) { window.close(); throw error }
                return@Interceptor window.newBuilder().request(range)
                    .header("Content-Range", expected).header("Content-Length", length.toString())
                    .body(object : ResponseBody() {
                        override fun contentType() = body.contentType()
                        override fun contentLength() = length
                        override fun source(): BufferedSource = source
                    }).build()
            }
            received = window.header("Content-Range") ?: "HTTP ${window.code}"
            window.close()
        }
        throw IOException("Unexpected media byte range: requested $expected, received $received")
    }

    private suspend fun transcode(film: Film, quality: Int): Video? {
        val file = film.path.substringAfterLast('/')
        return verify("$origin/transcoded/${film.path}/$file.${quality}p.vp9.webm", quality, film.seconds)
    }

    suspend fun choices(film: Film): List<Video> = coroutineScope {
        val primary = listOf(async { officialMp4(film) }, async { verify("$origin/${film.path}", 2160, film.seconds) },
            async { transcode(film, 2160) }, async { transcode(film, 1080) }, async { transcode(film, 720) })
            .awaitAll()
        val smaller = listOf(1440, 480, 360, 240).chunked(2).flatMap { batch ->
            batch.map { quality -> async { transcode(film, quality) } }.awaitAll()
        }
        (primary + smaller).filterNotNull().sortedByDescending { it.quality }
    }

    private fun recent(url: String): Video? = verified[url]?.takeIf { (seen, _) ->
        System.nanoTime() - seen in 0..TimeUnit.MINUTES.toNanos(5)
    }?.second

    internal suspend fun officialMp4(film: Film): Video? {
        val url = film.mp4 ?: return null
        recent(url)?.let { return it }
        val file = SourceHttp.probeMp4(url, "https://bbb3d.renderfarming.net/", headers,
            windowSize = 256 * 1024, timeoutSeconds = 7) ?: return null
        val variant = file.variant?.takeIf { it.isFourK } ?: return null
        val duration = file.durationSeconds ?: return null
        val size = file.totalBytes?.takeIf { it > 256 * 1024 } ?: return null
        if (!file.hasAudio || duration !in film.seconds - 5.0..film.seconds + 5.0) return null
        val tail = size - 4096
        val seekable = try {
            SourceHttp.readEndpoint(url, headers + ("Range" to "bytes=$tail-${size - 1}"), 5) { response ->
                response.code == 206 && response.header("Content-Range") == "bytes $tail-${size - 1}/$size" &&
                    response.body.source().request(4096)
            }
        } catch (_: IOException) { false }
        if (!seekable) return null
        return Video(url, variant, 2160, size).also { verified[url] = System.nanoTime() to it }
    }

    private suspend fun verify(url: String, quality: Int, duration: Int): Video? {
        recent(url)?.let { return it }
        return try {
            val (video, cueStart) = SourceHttp.readEndpoint(url, headers + ("Range" to "bytes=0-${prefixSize - 1}"), 4) { response ->
                val bytes = response.body.source()
                val prefix = "bytes 0-${prefixSize - 1}/"
                val size = response.header("Content-Range")?.takeIf { it.startsWith(prefix) }
                    ?.removePrefix(prefix)?.toLongOrNull()?.takeIf { it >= prefixSize }
                if (response.code != 206 || size == null ||
                    response.header("Content-Type")?.substringBefore(';') != "video/webm") {
                    throw IOException("Expected a WebM byte range")
                }
                val metadata = WebmPrefix(bytes.readByteArray(prefixSize.toLong()))
                val variant = metadata.video(duration)
                    ?: throw IOException("Expected full film with supported audio and video tracks")
                val correctSize = if (quality == 2160) variant.isFourK else variant.width == widths[quality]
                if (!correctSize) throw IOException("Unexpected WebM resolution")
                Video(url, variant, quality, size) to if (quality == 2160) metadata.cueStart() else null
            }
            val playable = if (quality == 2160) {
                val cues = readCues(url, cueStart ?: return null, video.size) ?: return null
                video.copy(cues = cues)
            } else video
            playable.also { verified[url] = System.nanoTime() to it }
        } catch (_: IOException) { null }
    }

    private suspend fun readCues(url: String, start: Long, size: Long): CueBlock? {
        val length = size - start
        if (start <= 0 || length !in 4L..maxTailSize) return null
        val end = size - 1
        return SourceHttp.readEndpoint(url, headers + mapOf(
            "Range" to "bytes=$start-$end", "Accept-Encoding" to "identity"), 4) { response ->
            if (response.code != 206 || response.header("Content-Range") != "bytes $start-$end/$size") {
                throw IOException("Expected the WebM cue index")
            }
            val bytes = response.body.source().readByteArray(length)
            if (!bytes.copyOf(4).contentEquals(byteArrayOf(0x1c, 0x53, 0xbb.toByte(), 0x6b))) {
                throw IOException("Invalid WebM cue index")
            }
            CueBlock(start, bytes)
        }
    }

    private class WebmPrefix(private val data: ByteArray) {
        private data class Element(val id: Int, val start: Int, val end: Int)

        private fun number(offset: Int, limit: Int, isId: Boolean): Pair<Long, Int>? {
            if (offset >= limit) return null
            val first = data[offset].toInt() and 255
            if (first == 0) return null
            val length = Integer.numberOfLeadingZeros(first) - 23
            if (offset + length > limit || (isId && length > 4)) return null
            var result = (if (isId) first else first and (255 shr length)).toLong()
            for (index in offset + 1 until offset + length) result = (result shl 8) or (data[index].toLong() and 255)
            return result to (offset + length)
        }

        private fun children(start: Int, end: Int): Sequence<Element> = sequence {
            var cursor = start
            while (cursor < end) {
                val (id, sizeOffset) = number(cursor, end, true) ?: break
                val (size, body) = number(sizeOffset, end, false) ?: break
                val stop = (body + size).coerceAtMost(end.toLong()).toInt()
                yield(Element(id.toInt(), body, stop))
                cursor = stop
            }
        }

        private fun Element.children() = children(start, end)
        private fun Element.child(id: Int) = children().firstOrNull { it.id == id }
        private fun Element.unsigned(): Long? {
            if (end - start !in 1..8) return null
            var value = 0L
            for (index in start until end) value = (value shl 8) or (data[index].toLong() and 255)
            return value
        }

        private fun Element.decimal(): Double? {
            val bits = unsigned() ?: return null
            return when (end - start) {
                4 -> Float.fromBits(bits.toInt()).toDouble()
                8 -> Double.fromBits(bits)
                else -> null
            }
        }

        private fun Element.codec(): String? = child(0x86)?.let {
            String(data, it.start, it.end - it.start, Charsets.US_ASCII)
        }

        private fun segment(): Element? = children(0, data.size).take(2).toList().let { elements ->
            if (elements.firstOrNull()?.id == 0x1a45dfa3) elements.getOrNull(1)?.takeIf { it.id == 0x18538067 } else null
        }

        fun cueStart(): Long? {
            val segment = segment() ?: return null
            return segment.child(0x114d9b74)?.children()?.firstNotNullOfOrNull { seek ->
                if (seek.id == 0x4dbb && seek.child(0x53ab)?.unsigned() == 0x1c53bb6bL) {
                    seek.child(0x53ac)?.unsigned()?.let { segment.start + it }
                } else null
            }
        }

        fun video(expectedSeconds: Int): ZonaTracks.Variant? {
            val segment = segment() ?: return null
            val info = segment.child(0x1549a966) ?: return null
            val timeScale = info.child(0x2ad7b1)?.unsigned() ?: 1_000_000L
            val duration = (info.child(0x4489)?.decimal() ?: return null) * timeScale / 1_000_000_000
            if (duration !in expectedSeconds - 5.0..expectedSeconds + 5.0) return null
            val cluster = segment.child(0x1f43b675) ?: return null
            if (cluster.end - cluster.start < 32) return null
            val tracks = segment.child(0x1654ae6b)?.children()?.filter { it.id == 0xae }?.toList() ?: return null
            if (tracks.none { it.child(0x83)?.unsigned() == 2L && it.codec() in setOf("A_VORBIS", "A_OPUS") }) return null
            val video = tracks.firstOrNull { it.child(0x83)?.unsigned() == 1L && it.codec() in setOf("V_VP8", "V_VP9", "V_AV1") }
                ?.child(0xe0) ?: return null
            val width = video.child(0xb0)?.unsigned()?.takeIf { it in 1..8192 }?.toInt() ?: return null
            val height = video.child(0xba)?.unsigned()?.takeIf { it in 1..8192 }?.toInt() ?: return null
            return ZonaTracks.Variant(width, height)
        }
    }
}
