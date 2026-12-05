package ru.kadrograd

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.Jsoup
import java.io.IOException
import java.net.URI

internal class LadybugProvider(baseUrl: String = "https://ledybag.website") : QualityProvider() {
    override var mainUrl = baseUrl
    override var name = "Кадроград · Леди Баг"
    override var lang = "ru"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Cartoon)

    private val seriesTitle = "Леди Баг и Супер-Кот"
    private val seriesUrl get() = "$mainUrl/ep/"
    private val seriesPoster = "https://miraculous.quest/img/posters/s1.jpg"
    private val episodePath = Regex("""/ep/s([1-9]\d?)/e([1-9]\d?)/""")
    private val placeholder = Regex("""S\d+E\d+_Название""", RegexOption.IGNORE_CASE)
    private val voiceFile = Regex("""\{([^{}\r\n]{1,100})\}\s*(https?://[^;\s]+)""")
    private val resolution = Regex("""RESOLUTION=(\d{2,5})x(\d{2,5})(?:,|$)""")
    private val mediaHosts = setOf("miraculous.cfd", "kinescope.io", "s3.ru1.storage.beget.cloud", "1a-1791.com")
    private val userAgent = mapOf("User-Agent" to "Mozilla/5.0 (Android 13; Mobile) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")

    private data class EpisodeInfo(val season: Int, val episode: Int, val url: String, val title: String, val poster: String?) {
        val playlistId get() = season * 100 + episode
    }
    private data class Voice(val name: String, val url: String) {
        val isMp4 get() = URI(url).path.endsWith(".mp4", ignoreCase = true)
    }
    private data class Rendition(val url: String, val format: ExtractorLinkType, val dimensions: ZonaTracks.Variant)
    private data class Player(@JsonProperty("file") val file: String? = null, @JsonProperty("subtitle") val subtitle: String? = null)

    override suspend fun search(query: String): List<SearchResponse> {
        val title = TitleSearch.normalize(seriesTitle)
        val input = TitleSearch.normalize(query)
        val aliases = setOf("miraculous", "ladybug", "miraculous tales of ladybug cat noir", "леди баг и кот нуар")
        if (input.length < 4 || (input != title && !title.startsWith("$input ") && input !in aliases &&
                TitleSearch.distance(input, title) == null && !input.matches(Regex("$title \\d+ сезон")))) return emptyList()
        return listOf(newMovieSearchResponse(seriesTitle, seriesUrl, TvType.Cartoon) {
            year = 2015
            posterUrl = seriesPoster
        })
    }

    override suspend fun load(url: String): LoadResponse = coroutineScope {
        if (url != seriesUrl) unavailable("неверный адрес мультсериала")
        val html = readText(seriesUrl, limit = 1_000_000)
            ?: readText(seriesUrl, limit = 1_000_000)
            ?: unavailable("каталог не ответил")
        val episodes = Jsoup.parse(html, seriesUrl).select("a[href]").mapNotNull { anchor ->
            val link = anchor.absUrl("href")
            val title = anchor.selectFirst("h2")?.text()?.takeUnless(placeholder::matches) ?: return@mapNotNull null
            episodeInfo(link, title, anchor.selectFirst("img[src]")?.absUrl("src"))
        }.distinctBy { it.season to it.episode }
        // The current season is listed before all episodes have been published. Its empty slots can contain trailers.
        val limit = Semaphore(4)
        val lastSeason = episodes.maxOfOrNull { it.season } ?: unavailable("нет опубликованных серий")
        val published = episodes.filter { it.season < lastSeason } + episodes.filter { it.season == lastSeason }.map { episode ->
            async { limit.withPermit { episode.takeIf { hasPublishedMedia(episode) } } }
        }.awaitAll().filterNotNull()
        val result = published.sortedWith(compareBy({ it.season }, { it.episode })).map { episode ->
            newEpisode(episode.url, {
                this.name = episode.title
                this.season = episode.season
                this.episode = episode.episode
                this.posterUrl = episode.poster
            }, fix = false)
        }
        if (result.isEmpty()) unavailable("нет опубликованных серий")
        newTvSeriesLoadResponse(seriesTitle, seriesUrl, TvType.Cartoon, result) {
            year = 2015
            posterUrl = seriesPoster
        }
    }

    override suspend fun loadSourceLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit): Boolean = coroutineScope {
        val episode = episodeInfo(data) ?: return@coroutineScope false
        val players = playlist(episode)
        val limit = Semaphore(6)
        val candidates = voices(players)
        val found = java.util.concurrent.ConcurrentLinkedQueue<Pair<Voice, Rendition>>()
        withTimeoutOrNull(27_000) {
            coroutineScope {
                for (voice in candidates.sortedByDescending(Voice::isMp4)) launch {
                    if (voice.isMp4) {
                        limit.withPermit { mp4(voice.url, episode.url) }?.let { found.add(voice to it) }
                    } else {
                        val variants = limit.withPermit { hlsVariants(voice.url, episode.url) }
                        for (rendition in variants) launch {
                            if (limit.withPermit { fullHls(rendition.url, episode.url) }) found.add(voice to rendition)
                        }
                    }
                }
            }
        }
        if (found.isEmpty()) unavailable("не удалось подтвердить полную серию")
        val ordered = found.sortedBy { candidates.indexOf(it.first) }.map { (voice, rendition) -> voice.name to rendition }
        ordered.distinctBy { (voice, rendition) -> Triple(voice, rendition.dimensions, rendition.format) }.forEach { (voice, rendition) ->
            val format = if (rendition.format == ExtractorLinkType.VIDEO) "MP4" else "HLS"
            callback(newExtractorLink(name, "$voice · ${rendition.dimensions.dimensions} · $format", rendition.url, rendition.format) {
                quality = rendition.dimensions.playbackQuality
                referer = episode.url
                headers = userAgent
                extractorData = mapOf("kind" to "ladybug-rendition-v1", "width" to rendition.dimensions.width,
                    "height" to rendition.dimensions.height, "voices" to mapOf("0" to voice)).toJson()
            })
        }
        players.flatMap { StreamTools.labeledUrls(it.subtitle.orEmpty()) }.distinct().filter { mediaUrl(it.url) != null }
            .forEach { subtitle ->
                subtitleCallback(newSubtitleFile(subtitle.label, subtitle.url) {
                    headers = userAgent + ("Referer" to episode.url)
                })
            }
        true
    }

    private fun episodeInfo(url: String, title: String = "", poster: String? = null): EpisodeInfo? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val path = episodePath.matchEntire(uri.path.orEmpty()) ?: return null
        if (url != mainUrl + uri.path || title.length > 200) return null
        return EpisodeInfo(path.groupValues[1].toInt(), path.groupValues[2].toInt(), url, title,
            poster?.takeIf(StreamTools::isHttp))
    }

    private fun mediaUrl(url: String): URI? {
        if (!StreamTools.isHttp(url)) return null
        val uri = URI(url)
        return uri.takeIf { it.host in mediaHosts || it.host.endsWith(".cdn.rumble.cloud") || it.host == URI(mainUrl).host }
    }

    private suspend fun playlist(episode: EpisodeInfo): List<Player> =
        readText("$mainUrl/php/get-playlists.php?ep=${episode.playlistId}", episode.url)?.let {
            tryParseJson<List<Player>>(it)?.take(4)
        }.orEmpty()

    private fun voices(players: List<Player>): List<Voice> = players.flatMap { player ->
        voiceFile.findAll(player.file.orEmpty()).mapNotNull { match ->
            val (name, url) = match.destructured
            val voice = name.trim().takeIf(String::isNotBlank) ?: return@mapNotNull null
            val path = mediaUrl(url)?.path ?: return@mapNotNull null
            if (!path.endsWith(".m3u8", true) && !path.endsWith(".mp4", true)) return@mapNotNull null
            Voice(when {
                voice.equals("TheDoctor Team", ignoreCase = true) -> "TheDoctor Team"
                voice.equals("Английский", ignoreCase = true) -> "Английская"
                voice.equals("Французский", ignoreCase = true) -> "Французская"
                else -> voice
            }, url)
        }.take(18).toList()
    }.distinct()

    private suspend fun hasPublishedMedia(episode: EpisodeInfo): Boolean = withTimeoutOrNull(12_000) {
        val (files, streams) = voices(playlist(episode)).partition(Voice::isMp4)
        files.take(3).any { mp4(it.url, episode.url) != null } ||
            streams.take(3).any { voice ->
                hlsVariants(voice.url, episode.url).take(2).any { fullHls(it.url, episode.url) }
            }
    } == true

    private suspend fun mp4(url: String, referer: String): Rendition? {
        val file = SourceHttp.probeMp4(url, referer, userAgent, timeoutSeconds = 6, metadataLimit = 2 * 1024 * 1024) ?: return null
        val variant = file.variant ?: return null
        if (!file.hasAudio || file.durationSeconds?.let { it in 900.0..2100.0 } != true) return null
        return Rendition(url, ExtractorLinkType.VIDEO, variant)
    }

    private suspend fun hlsVariants(url: String, referer: String): List<Rendition> {
        val playlist = readText(url, referer)?.lineSequence()?.map(String::trim)?.filter(String::isNotEmpty)?.toList()
            ?: return emptyList()
        if (playlist.firstOrNull() != "#EXTM3U") return emptyList()
        return playlist.zipWithNext().mapNotNull { (spec, address) ->
            if (!spec.startsWith("#EXT-X-STREAM-INF:") || spec.contains(",AUDIO=") || address.startsWith('#')) return@mapNotNull null
            val (width, height) = resolution.find(spec)?.destructured ?: return@mapNotNull null
            val target = resolveMedia(url, address) ?: return@mapNotNull null
            Rendition(target, ExtractorLinkType.M3U8, ZonaTracks.Variant(width.toInt(), height.toInt()))
        }.distinctBy { it.url }.take(8)
    }

    private suspend fun fullHls(url: String, referer: String): Boolean {
        val playlist = readText(url, referer)?.lineSequence()?.map(String::trim)?.filter(String::isNotEmpty)?.toList()
            ?: return false
        if (playlist.firstOrNull() != "#EXTM3U" || "#EXT-X-ENDLIST" !in playlist ||
            playlist.any { it.startsWith("#EXT-X-KEY:") && !it.contains("METHOD=NONE") }) return false
        val duration = playlist.filter { it.startsWith("#EXTINF:") }.sumOf {
            it.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0
        }
        if (duration !in 900.0..2100.0) return false
        val segments = playlist.filterNot { it.startsWith('#') }
        if (segments.isEmpty()) return false
        return try {
            for (relative in listOf(segments.first(), segments.last()).distinct()) {
                val segment = resolveMedia(url, relative) ?: return false
                val available = SourceHttp.readEndpoint(segment, userAgent + mapOf("Referer" to referer, "Range" to "bytes=0-63"), 4) {
                    val prefix = it.body.source().readByteArray(12)
                    prefix[0] == 0x47.toByte() || String(prefix, 4, 4, Charsets.US_ASCII) in setOf("ftyp", "styp", "moof")
                }
                if (!available) return false
            }
            true
        } catch (_: IOException) { false }
    }

    private fun resolveMedia(base: String, relative: String): String? = runCatching { URI(base).resolve(relative).toString() }
        .getOrNull()?.takeIf { mediaUrl(it) != null }

    private suspend fun readText(url: String, referer: String = seriesUrl, limit: Long = 512_000): String? = try {
        SourceHttp.readEndpoint(url, userAgent + ("Referer" to referer), 7) { raw ->
            val source = raw.body.source()
            if (source.request(limit + 1)) throw IOException("Media catalog response exceeds $limit bytes")
            source.readUtf8().trimStart('\uFEFF')
        }
    } catch (_: IOException) { null }

    private fun unavailable(detail: String): Nothing = throw ErrorLoadingException("Леди Баг: $detail")
}
