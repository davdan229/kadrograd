package ru.kadrograd

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import kotlin.math.abs

internal class MosfilmProvider(
    baseUrl: String = "https://www.mosfilm.ru",
    private val videoOrigin: String = "https://rutube.ru",
) : QualityProvider() {
    override var name = "Кадроград · Мосфильм"
    override var mainUrl = baseUrl
    override var lang = "ru"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie)

    private val filmPath = Regex("""/cinema/films/[a-z0-9-]+/""")
    private val embedPath = Regex("""/play/embed/([a-f0-9]{32})/?""")
    private val videoId = Regex("""[a-f0-9]{32}""")
    private val authorId = 25963146

    private data class Card(val title: String, val url: String, val year: Int?, val poster: String?)
    private data class Page(val doc: Document, val card: Card, val id: String)
    internal data class Playback(@JsonProperty("page") val page: String, @JsonProperty("id") val id: String)
    private data class Access(@JsonProperty("allowed") val allowed: Boolean = false)
    private data class Author(@JsonProperty("id") val id: Int = 0)
    private data class Caption(@JsonProperty("url") val url: String?, @JsonProperty("title") val title: String?,
        @JsonProperty("language") val language: String?)
    private data class Options(
        @JsonProperty("acl_access") val access: Access?,
        @JsonProperty("author") val author: Author?,
        @JsonProperty("effective_video") val video: String?,
        @JsonProperty("has_video") val hasVideo: Boolean = false,
        @JsonProperty("is_hidden") val hidden: Boolean = false,
        @JsonProperty("duration") val durationMs: Long = 0,
        @JsonProperty("drm_token") val drm: String?,
        @JsonProperty("video_balancer") val streams: Map<String, String>?,
        @JsonProperty("captions") val captions: List<Caption>?,
    )

    override suspend fun search(query: String): List<SearchResponse> = coroutineScope {
        val input = query.trim()
        if (input.length !in 3..120) return@coroutineScope emptyList()
        val address = "$mainUrl/cinema/films/?search=${URLEncoder.encode(input, "UTF-8")}"
        val index = SourceHttp.get(name, address).document
        val matches = index.select("a.catalog-list__card").mapNotNull { item ->
            val link = absolute(mainUrl, item.attr("href"))?.takeIf(::isFilm) ?: return@mapNotNull null
            val title = item.selectFirst(".card-shiny__title")?.text()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            Card(title, link, item.selectFirst(".card-shiny__bottom span")?.text()?.toIntOrNull(),
                item.selectFirst("img[data-src]")?.attr("data-src")?.let { absolute(link, it) })
        }.distinctBy { it.url }.take(12)
        val limit = Semaphore(3)
        matches.map { candidate ->
            async {
                val film = limit.withPermit {
                    try { page(candidate.url) } catch (_: ErrorLoadingException) { null }
                } ?: return@async null
                newMovieSearchResponse(film.card.title, film.card.url, TvType.Movie, fix = false) {
                    year = film.card.year ?: candidate.year
                    posterUrl = film.card.poster ?: candidate.poster
                }
            }
        }.awaitAll().filterNotNull()
    }

    override suspend fun load(url: String): LoadResponse {
        val film = page(url) ?: unavailable("киностудия не указала полную версию на RUTUBE")
        val card = film.card
        return newMovieLoadResponse(card.title, card.url, TvType.Movie, Playback(card.url, film.id).toJson()) {
            year = card.year
            posterUrl = card.poster
            plot = film.doc.selectFirst(".lead-movie__descriptions")?.text()?.takeIf(String::isNotBlank)
            score = Score.from10(film.doc.selectFirst(".lead-movie__features-rating-value")?.text()?.replace(',', '.')?.toDoubleOrNull())
            tags = film.doc.information("Жанры").firstOrNull()?.select(".lead-movie__item-list a")?.map { it.text() }
            addActors(film.doc.information("Актеры").firstOrNull()?.select(".lead-movie__item-list a")
                ?.map { Actor(it.text()) }.orEmpty())
        }
    }

    override suspend fun loadSourceLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit): Boolean = coroutineScope {
        val playback = tryParseJson<Playback>(data)?.takeIf { videoId.matches(it.id) } ?: return@coroutineScope false
        val film = page(playback.page)?.takeIf { it.id == playback.id } ?: unavailable("ссылка на полный фильм изменилась")
        val referer = "$videoOrigin/play/embed/${film.id}/"
        val endpoint = "$videoOrigin/api/play/options/${film.id}/"
        val options = read(endpoint, referer, 1_500_000)?.let { tryParseJson<Options>(it.second) }
            ?.takeIf { it.access?.allowed == true && it.author?.id == authorId && it.video == film.id &&
                it.hasVideo && !it.hidden && it.drm.isNullOrBlank() && it.durationMs >= 240_000 }
            ?: unavailable("видео недоступно через эту сеть")
        val playlistUrl = options.streams?.get("m3u8")?.takeIf(::isVideoUrl) ?: unavailable("нет публичного потока HLS")
        val (masterUrl, master) = read(playlistUrl, referer) ?: unavailable("поток HLS не ответил")
        if (hasEncryption(master)) unavailable("поток защищён")
        val variants = try {
            ZonaHls.parse(master, masterUrl).videos
        } catch (_: IllegalArgumentException) {
            unavailable("не удалось прочитать варианты HLS")
        }
        val limit = Semaphore(4)
        val playable = variants.filter { it.attributes["AUDIO"] == null && isVideoUrl(it.url) }
            .groupBy { it.variant }.values.take(12).map { candidates ->
                async { limit.withPermit {
                    candidates.take(2).firstOrNull { verify(it.url, referer, options.durationMs) }
                } }
            }.awaitAll().filterNotNull()
        if (playable.isEmpty()) unavailable("нет подтверждённых полных потоков")
        playable.forEach { variant ->
            callback(newExtractorLink(name, "Мосфильм · Оригинальная дорожка · ${variant.variant.dimensions} · HLS",
                variant.url, ExtractorLinkType.M3U8) {
                quality = variant.variant.playbackQuality
                this.referer = referer
            })
        }
        options.captions.orEmpty().forEach { caption ->
            val url = caption.url?.takeIf(::isVideoUrl) ?: return@forEach
            val title = caption.title?.takeIf(String::isNotBlank) ?: caption.language ?: return@forEach
            subtitleCallback(newSubtitleFile(title, url) { headers = mapOf("Referer" to referer) })
        }
        true
    }

    private suspend fun page(url: String): Page? {
        if (!isFilm(url)) return null
        val doc = SourceHttp.get(name, url).document
        val title = doc.selectFirst("h1.lead-movie__title")?.text()?.takeIf(String::isNotBlank) ?: return null
        // The studio's "Смотреть фильм" modal is separate from the trailer.
        val embed = doc.select(".modal-video-player__tab[data-tab-src]").mapNotNull { tab ->
            val target = absolute(url, tab.attr("data-tab-src"))
                ?.takeIf { it.startsWith("$videoOrigin/") } ?: return@mapNotNull null
            embedPath.matchEntire(URI(target).path)?.groupValues?.get(1)
        }.distinct().singleOrNull() ?: return null
        val year = doc.information("Дата выхода").firstOrNull()?.selectFirst(".lead-movie__item-value")?.text()?.toIntOrNull()
        val poster = doc.selectFirst(".lead-movie__cover img[data-src], .lead-movie__cover img[src]")?.let {
            absolute(url, it.attr(if (it.hasAttr("data-src")) "data-src" else "src"))
        }
        return Page(doc, Card(title, url, year, poster), embed)
    }

    private fun Document.information(label: String): List<Element> = select(".lead-movie__item").filter {
        it.selectFirst(".lead-movie__item-title")?.text()?.trimEnd(':') == label
    }

    private fun isFilm(url: String): Boolean = url.startsWith(mainUrl + "/") && filmPath.matches(url.removePrefix(mainUrl))

    private fun isVideoUrl(url: String): Boolean {
        if (!StreamTools.isHttp(url)) return false
        val uri = URI(url)
        return (uri.scheme == "https" && (uri.host == "rutube.ru" || uri.host.endsWith(".rutube.ru") ||
            uri.host.endsWith(".rtbcdn.ru"))) || url.startsWith("$videoOrigin/")
    }

    private fun hasEncryption(playlist: String) = playlist.lineSequence().any {
        (it.startsWith("#EXT-X-KEY:") || it.startsWith("#EXT-X-SESSION-KEY:")) && ZonaHls.attributes(it)["METHOD"] != "NONE"
    }

    private suspend fun verify(url: String, referer: String, durationMs: Long): Boolean {
        val (base, playlist) = read(url, referer) ?: return false
        val lines = playlist.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        if (lines.firstOrNull() != "#EXTM3U" || "#EXT-X-ENDLIST" !in lines || hasEncryption(playlist)) return false
        val seconds = lines.filter { it.startsWith("#EXTINF:") }.sumOf {
            it.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0
        }
        if (abs(seconds * 1000 - durationMs) > 5_000) return false
        val segments = lines.filterNot { it.startsWith('#') }
        if (segments.isEmpty()) return false
        return listOf(segments.first(), segments.last()).distinct().all { path ->
            val segment = absolute(base, path)?.takeIf(::isVideoUrl) ?: return@all false
            try {
                SourceHttp.readEndpoint(segment, mapOf("Referer" to referer, "Range" to "bytes=0-63"), 5) { raw ->
                    val prefix = raw.body.source().readByteArray(12)
                    prefix[0] == 0x47.toByte() || String(prefix, 4, 4, Charsets.US_ASCII) in setOf("ftyp", "styp", "moof")
                }
            } catch (_: IOException) { false }
        }
    }

    private suspend fun read(url: String, referer: String, limit: Long = 900_000): Pair<String, String>? = try {
        SourceHttp.readEndpoint(url, mapOf("Referer" to referer), 7) { raw ->
            val source = raw.body.source()
            if (source.request(limit + 1)) throw IOException("Oversized RUTUBE response")
            raw.request.url.toString() to source.readUtf8().trimStart('\uFEFF')
        }
    } catch (_: IOException) { null }

    private fun absolute(base: String, value: String): String? = value.takeIf(String::isNotBlank)?.let {
        runCatching { URI(base).resolve(it).toString() }.getOrNull()?.takeIf(StreamTools::isHttp)
    }

    private fun unavailable(detail: String): Nothing = throw ErrorLoadingException("Мосфильм: $detail")
}
