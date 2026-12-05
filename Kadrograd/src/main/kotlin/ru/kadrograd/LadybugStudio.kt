package ru.kadrograd

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URI
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.minutes

/** The studio publishes separate named audio tracks and fixed-resolution DASH representations. */
internal class LadybugStudio {
    private val site = "https://thedoctor.team"
    private val mediaHost = "s3.thedoctor.team"
    private val series = "miraculous-tales-of-ladybug-and-cat-noir"
    private val slugPattern = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")
    private val mediaPath = Regex("/releases/$series/season-[1-9]\\d?/[a-z0-9-]+/manifest\\.mpd")
    private val range = Regex("bytes 0-(\\d+)/(\\d+)")
    private val headers = mapOf("User-Agent" to "Kadrograd (https://github.com/davdan229/kadrograd)")
    private val seasons = ConcurrentHashMap<Int, Pair<TimeSource.Monotonic.ValueTimeMark, List<Episode>>>()
    // Both catalogs use the same episode order, with these different Russian titles.
    private val alternateTitles = mapOf(
        105 to ("злой купидон" to "злобный купидон"),
        111 to ("роджер коп" to "роджер полицейский"),
        120 to ("злодей гитарист" to "злой гитарист"),
        122 to ("каменное сердце часть 1" to "начало часть 1"),
        316 to ("игрок 2 0" to "игрок версия 2"),
        408 to ("леди банана" to "леди банан"),
        414 to ("сенсопузырь" to "сентибабблер"),
        421 to ("дорогая семья" to "дорогое семейство"),
        509 to ("восторг" to "усиление"),
        520 to ("откровение" to "раскрытие"),
        606 to ("спящая сирена" to "принцесса сирена"),
        612 to ("исцелитель" to "психогонщица"),
        613 to ("якши годзен" to "якши годзэн"),
        615 to ("властитель" to "управитель"),
        617 to ("фея добрых снов" to "фея сладких снов"),
        620 to ("сердцеправ" to "целитель сердец"),
        624 to ("королева страха" to "королева страхвиля"),
        701 to ("повтор" to "доктор флешбэк подходящий момент часть 1"),
        703 to ("нелюбовь" to "вор любви"),
        705 to ("маринетт дюпен ченг" to "маринетт дюпэн чен"),
        706 to ("лединатор гласиатор" to "гласиатор экстрим"),
    )

    private data class Episode(val number: Int, val slug: String, val studioTitle: String, val videoId: Int)
    private data class Track(val id: String, val label: String, val variant: ZonaTracks.Variant?, val element: Element)
    private data class Selection(val kind: String = "", val width: Int = 0, val height: Int = 0,
        val videoId: String = "", val voices: Map<String, String> = emptyMap())

    suspend fun load(season: Int, number: Int, title: String, provider: String): Pair<List<ExtractorLink>, List<SubtitleFile>>? {
        val seasonPath = "/releases/$series/season-$season"
        val episodes = seasons[season]?.takeIf { it.first.elapsedNow() < 5.minutes }?.second
            ?: seasonEpisodes(season, "$site$seasonPath")?.also { seasons[season] = TimeSource.Monotonic.markNow() to it }
            ?: return null
        val match = episodes.singleOrNull { it.number == number && matchesTitle(title, it.studioTitle, season, number) }
            ?: return null
        val referer = "$site$seasonPath/${match.slug}"
        val page = data(referer) ?: return null
        val asset = page.nodes.singleOrNull {
            it.has("root_directory") && page.value(it, "id")?.asInt() == match.videoId &&
                page.text(it, "root_directory") == "/$series/season-$season/${match.slug}/"
        } ?: return null
        if (!page.available(asset)) return null
        val manifest = page.text(asset, "manifest")?.takeIf(::isManifest) ?: return null
        val body = read(manifest, referer, 256_000) ?: return null
        val document = checkedManifest(body) ?: return null
        val verified = coroutineScope {
            tracks(document).map { track ->
                async { track.takeIf { checkTrack(it.element, manifest, referer) } }
            }.awaitAll().filterNotNull()
        }
        val video = verified.filter { it.variant != null }
        val audio = verified.filter { it.variant == null }
        if (video.isEmpty() || audio.isEmpty()) return null
        val links = video.flatMap { rendition ->
            val variant = requireNotNull(rendition.variant)
            audio.map { voice ->
                val selection = Selection("ladybug-rendition-v1", variant.width, variant.height, rendition.id,
                    mapOf(voice.id to voice.label))
                newExtractorLink(provider, "${displayVoice(voice.label)} · ${variant.dimensions} · DASH",
                    "$manifest#kg-${rendition.id}-${voice.id}", ExtractorLinkType.DASH) {
                    quality = variant.playbackQuality
                    this.referer = referer
                    headers = this@LadybugStudio.headers
                    extractorData = selection.toJson()
                }
            }
        }
        val subtitles = page.value(asset, "subtitle_tracks")?.mapNotNull { ref ->
            val sub = page.resolve(ref) ?: return@mapNotNull null
            if (page.value(sub, "enabled")?.asBoolean() != true || page.value(sub, "found")?.asBoolean() != true) return@mapNotNull null
            val file = page.text(sub, "file")?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]+\\.(ass|vtt|srt)")) }
                ?: return@mapNotNull null
            val language = page.value(sub, "subtitle")?.let { page.text(it, "name") }
                ?: when {
                    file.startsWith("ru_") -> "Русские (TheDoctor Team)"
                    file.startsWith("english") -> "Английские"
                    else -> return@mapNotNull null
                }
            val url = URI(manifest).resolve("subtitles/$file").toString()
            newSubtitleFile(language, url) { headers = this@LadybugStudio.headers + ("Referer" to referer) }
        }.orEmpty()
        return links to subtitles
    }

    fun interceptor(link: ExtractorLink): Interceptor? {
        if (link.type != ExtractorLinkType.DASH) return null
        val url = link.url.substringBefore('#')
        if (!isManifest(url)) return null
        val selection = tryParseJson<Selection>(link.extractorData)?.takeIf {
            it.kind == "ladybug-rendition-v1" && it.voices.size == 1 && it.width > 0 && it.height > 0
        } ?: return null
        val audioId = selection.voices.keys.single()
        return Interceptor { chain ->
            val request = chain.request()
            val response = SourceHttp.proceed(chain, request)
            if (request.url.toString().substringBefore('#') != url || !response.isSuccessful) return@Interceptor response
            response.use { raw ->
                val source = raw.body.source()
                if (source.request(256_001)) throw IOException("TheDoctor Team: манифест слишком большой")
                val document = checkedManifest(source.readUtf8()) ?: throw IOException("TheDoctor Team: манифест недоступен")
                val available = tracks(document)
                val video = available.singleOrNull {
                    it.id == selection.videoId && it.variant == ZonaTracks.Variant(selection.width, selection.height)
                } ?: throw IOException("TheDoctor Team: выбранное разрешение недоступно")
                val audio = available.singleOrNull { it.id == audioId && it.variant == null && it.label == selection.voices[audioId] }
                    ?: throw IOException("TheDoctor Team: выбранная озвучка недоступна")
                // Disable unselected representations before playback or downloading.
                document.getElementsByTag("AdaptationSet").filter { it != video.element.parent() && it != audio.element.parent() }
                    .forEach(Element::remove)
                video.element.parent()?.getElementsByTag("Representation")?.filter { it != video.element }?.forEach(Element::remove)
                audio.element.parent()?.getElementsByTag("Representation")?.filter { it != audio.element }?.forEach(Element::remove)
                val text = document.outputSettings(document.outputSettings().prettyPrint(false)).outerHtml()
                val body = text.toResponseBody("application/dash+xml".toMediaType())
                raw.newBuilder().header("Content-Type", "application/dash+xml")
                    .header("Content-Length", body.contentLength().toString()).body(body).build()
            }
        }
    }

    private suspend fun seasonEpisodes(season: Int, url: String): List<Episode>? {
        val page = data(url) ?: return null
        val seasonNode = page.nodes.singleOrNull {
            it.has("series_id") && it.has("episodes") && page.text(it, "slug") == "season-$season"
        }?.takeIf(page::available) ?: return null
        val items = page.value(seasonNode, "episodes")?.takeIf { it.isArray && it.size() <= 60 } ?: return null
        return items.mapNotNull { ref ->
            val episode = page.resolve(ref) ?: return@mapNotNull null
            if (page.value(episode, "is_hidden")?.asBoolean(true) != false || !page.available(episode)) return@mapNotNull null
            val number = page.value(episode, "sequence")?.asInt()?.takeIf { it in 1..60 } ?: return@mapNotNull null
            val slug = page.text(episode, "slug")?.takeIf(slugPattern::matches) ?: return@mapNotNull null
            val title = page.text(episode, "secondary_title") ?: return@mapNotNull null
            val videoId = page.value(episode, "video_id")?.asInt()?.takeIf { it > 0 } ?: return@mapNotNull null
            Episode(number, slug, title, videoId)
        }.takeIf(List<Episode>::isNotEmpty)
    }

    private fun matchesTitle(title: String, alternate: String, season: Int, number: Int): Boolean {
        val name = TitleSearch.normalize(title)
        val studio = TitleSearch.normalize(alternate)
        if (name.length >= 5 && (name == studio || studio.startsWith("$name "))) return true
        val studioWithoutPart = studio.replace(" часть ", " ")
        return name == studioWithoutPart || alternateTitles[season * 100 + number] == (name to studio)
    }

    private fun checkedManifest(text: String) = runCatching { ZonaTracks.manifest(text) }.getOrNull()?.takeIf { document ->
        val root = document.getElementsByTag("MPD").singleOrNull() ?: return@takeIf false
        val duration = runCatching { Duration.parse(root.attr("mediaPresentationDuration")).seconds }.getOrNull()
        root.attr("type") == "static" && duration in 900L..2100L && root.children().count { it.tagName() == "Period" } == 1
    }

    private fun tracks(document: Element): List<Track> = document.getElementsByTag("AdaptationSet").flatMap { group ->
        val type = group.attr("contentType")
        if (type !in setOf("video", "audio")) return@flatMap emptyList()
        val label = group.children().firstOrNull { it.tagName() == "Label" }?.text().orEmpty()
        group.children().filter { it.tagName() == "Representation" }.mapNotNull { rep ->
            val id = rep.attr("id").takeIf { it.matches(Regex("[0-9]{1,6}")) } ?: return@mapNotNull null
            if (type == "audio") {
                if (label.isBlank() || rep.attr("mimeType") != "audio/webm") return@mapNotNull null
                val voice = when (label) {
                    "Английский" -> "Английская"
                    "Французский", "Французкий" -> "Французская"
                    else -> label
                }
                Track(id, voice, null, rep)
            } else {
                val width = rep.attr("width").toIntOrNull()?.takeIf { it in 320..7680 } ?: return@mapNotNull null
                val height = rep.attr("height").toIntOrNull()?.takeIf { it in 240..4320 } ?: return@mapNotNull null
                if (rep.attr("mimeType") != "video/webm") return@mapNotNull null
                Track(id, "", ZonaTracks.Variant(width, height), rep)
            }
        }
    }.take(18)

    private fun displayVoice(voice: String): String = when (voice) {
        "Английская" -> "Английский дубляж"
        "Французская" -> "Французский оригинал"
        "Русский" -> "Русский дубляж (студия не указана)"
        else -> voice
    }

    private suspend fun checkTrack(track: Element, manifest: String, referer: String): Boolean {
        val file = track.children().singleOrNull { it.tagName() == "BaseURL" }?.text()
            ?.takeIf { it.matches(Regex("(audio|video)/[a-zA-Z0-9_-]+\\.webm")) } ?: return false
        val lastByte = track.children().singleOrNull { it.tagName() == "SegmentBase" }?.attr("indexRange")
            ?.substringAfter('-')?.toIntOrNull()?.takeIf { it in 64..65_535 } ?: return false
        val url = URI(manifest).resolve(file).toString()
        repeat(2) {
            try {
                return SourceHttp.readEndpoint(url, headers + mapOf("Referer" to referer, "Range" to "bytes=0-$lastByte"), 4) { raw ->
                    val parts = range.matchEntire(raw.header("Content-Range").orEmpty())?.groupValues
                    val payload = raw.body.source()
                    raw.code == 206 && parts?.get(1)?.toIntOrNull() == lastByte &&
                        (parts[2].toLongOrNull() ?: 0) > 1024 * 1024 && payload.request(lastByte + 1L) &&
                        payload.readInt() == 0x1a45dfa3
                }
            } catch (failure: IOException) {
                if (failure.message.orEmpty().startsWith("HTTP 4")) return false
            }
        }
        return false
    }

    private fun isManifest(url: String): Boolean = runCatching { URI(url) }.getOrNull()?.let {
        it.scheme == "https" && it.rawAuthority == mediaHost && mediaPath.matches(it.rawPath) && it.rawFragment == null
    } == true

    private suspend fun read(url: String, referer: String, max: Long): String? = try {
        SourceHttp.readEndpoint(url, headers + ("Referer" to referer), 5) { raw ->
            val source = raw.body.source()
            if (source.request(max + 1)) throw IOException("TheDoctor Team: ответ слишком большой")
            source.readUtf8()
        }
    } catch (_: IOException) { null }

    private suspend fun data(url: String): Page? {
        val html = read(url, "$site/", 1_000_000) ?: return null
        val json = Jsoup.parse(html).selectFirst("script#__NUXT_DATA__[type=application/json]")?.data() ?: return null
        return tryParseJson<JsonNode>(json)?.takeIf { it.isArray && it.size() <= 10_000 }?.let(::Page)
    }

    private class Page(val nodes: JsonNode) {
        fun resolve(ref: JsonNode?): JsonNode? = ref?.takeIf { it.isInt && it.asInt() in 0 until nodes.size() }?.let { nodes[it.asInt()] }
        fun value(node: JsonNode, key: String): JsonNode? = resolve(node.get(key))
        fun text(node: JsonNode, key: String): String? = value(node, key)?.takeIf { it.isTextual }?.asText()
        fun available(node: JsonNode): Boolean = value(node, "availability")?.let { value(it, "is_available")?.asBoolean() } == true
    }
}
