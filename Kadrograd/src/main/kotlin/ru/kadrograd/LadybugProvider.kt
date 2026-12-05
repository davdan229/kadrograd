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
import kotlin.time.TimeSource

internal class LadybugProvider(
    baseUrl: String = "https://ledybag.website",
    private val catalogMirror: String = if (baseUrl == "https://ledybag.website") "https://ladyblog.click" else baseUrl,
    private val playlistArchive: String? = "https://miraculous.cfd".takeIf { baseUrl == "https://ledybag.website" },
) : QualityProvider() {
    override var mainUrl = baseUrl
    override var name = "Кадроград · Леди Баг"
    override var lang = "ru"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Cartoon, TvType.TvSeries)
    internal var searchThroughZona = false

    private val seriesTitle = "Леди Баг и Супер-Кот"
    private val normalizedTitle = TitleSearch.normalize(seriesTitle)
    private val seriesAliases = setOf(
        normalizedTitle, "ледибаг и супер кот", "леди баг и кот нуар", "ледибаг и кот нуар",
        "miraculous", "ladybug", "miraculous ladybug", "ladybug and cat noir", "ladybug cat noir",
        "miraculous tales of ladybug cat noir", "miraculous tales of ladybug and cat noir",
        "miraculous les aventures de ladybug et chat noir",
    )
    private val seriesPrefix = Regex("^(?:мультсериал|сериал|cartoon|series) ")
    private val seriesSuffix = Regex(" (?:мультсериал|сериал|cartoon|series|2015|[1-9]\\d? сезон|season [1-9]\\d?)$")
    private val seriesUrl get() = "$mainUrl/ep/"
    private val seriesPoster = "https://miraculous.quest/img/posters/s1.jpg"
    private val episodePath = Regex("""/ep/s([1-9]\d?)/e([1-9]\d?)/""")
    private val placeholder = Regex("""S\d+E\d+_Название""", RegexOption.IGNORE_CASE)
    private val voiceFile = Regex("""\{([^{}\r\n]{1,100})\}\s*(https?://[^;\s]+)""")
    private val resolution = Regex("""RESOLUTION=(\d{2,5})x(\d{2,5})(?:,|$)""")
    private val mediaHosts = setOf("miraculous.cfd", "kinescope.io", "s3.ru1.storage.beget.cloud", "1a-1791.com")
    private val userAgent = mapOf("User-Agent" to "Mozilla/5.0 (Android 13; Mobile) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
    private val studio = LadybugStudio().takeIf { baseUrl == "https://ledybag.website" }
    @Volatile private var episodeTitles: Map<String, String> = emptyMap()

    private data class EpisodeInfo(val season: Int, val episode: Int, val url: String, val title: String, val poster: String?) {
        val playlistId get() = season * 100 + episode
    }
    private data class Voice(val name: String, val url: String) {
        val isMp4 get() = URI(url).path.endsWith(".mp4", ignoreCase = true)
    }
    private data class Rendition(val url: String, val format: ExtractorLinkType, val dimensions: ZonaTracks.Variant)
    private data class LocatedRendition(val voice: Voice, val rendition: Rendition, val referer: String)
    private data class Player(@JsonProperty("file") val file: String? = null, @JsonProperty("subtitle") val subtitle: String? = null)
    private data class Playlist(val referer: String, val players: List<Player>, val voices: List<Voice>)

    override suspend fun search(query: String): List<SearchResponse> =
        if (searchThroughZona) emptyList() else findSeries(query)

    internal fun findSeries(query: String): List<TvSeriesSearchResponse> {
        val input = seriesSuffix.replace(seriesPrefix.replace(TitleSearch.normalize(query), ""), "")
        if (input.length < 4 || (!normalizedTitle.startsWith("$input ") && seriesAliases.none {
                it == input || TitleSearch.distance(input, it) != null
            })) return emptyList()
        return listOf(newTvSeriesSearchResponse(seriesTitle, seriesUrl, TvType.Cartoon) {
            year = 2015
            posterUrl = seriesPoster
        })
    }

    override suspend fun load(url: String): LoadResponse = coroutineScope {
        if (url != seriesUrl) unavailable("неверный адрес мультсериала")
        val episodes = listOf(mainUrl, catalogMirror).firstNotNullOfOrNull { origin ->
            val catalogUrl = "$origin/ep/"
            val html = readText(catalogUrl, referer = catalogUrl, limit = 1_000_000) ?: return@firstNotNullOfOrNull null
            Jsoup.parse(html, catalogUrl).select("a[href]").mapNotNull { anchor ->
                val link = anchor.absUrl("href")
                val episodeUrl = if (link.startsWith("$catalogMirror/")) mainUrl + link.removePrefix(catalogMirror) else link
                val title = anchor.selectFirst("h2")?.text()?.takeUnless(placeholder::matches) ?: return@mapNotNull null
                episodeInfo(episodeUrl, title, anchor.selectFirst("img[src]")?.absUrl("src"))
            }.distinctBy { it.season to it.episode }.takeIf(List<EpisodeInfo>::isNotEmpty)
        } ?: unavailable("каталог не ответил")
        // The current season is listed before all episodes have been published. Its empty slots can contain trailers.
        val limit = Semaphore(4)
        val lastSeason = episodes.maxOfOrNull { it.season } ?: unavailable("нет опубликованных серий")
        val published = episodes.filter { it.season < lastSeason } + episodes.filter { it.season == lastSeason }.map { episode ->
            async { limit.withPermit { episode.takeIf { hasPublishedMedia(episode) } } }
        }.awaitAll().filterNotNull()
        episodeTitles = published.associate { it.url to it.title }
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
        val started = TimeSource.Monotonic.markNow()
        val episode = episodeInfo(data) ?: return@coroutineScope false
        val studioLinks = studio?.let { provider ->
            async {
                withTimeoutOrNull(24_000) {
                    val title = episodeTitles[data] ?: readText(data, referer = data, limit = 1_000_000, timeoutSeconds = 4)
                        ?.let { Jsoup.parse(it, data).selectFirst("h1")?.text() }
                    title?.let { provider.load(episode.season, episode.episode, it, name) }
                }
            }
        }
        val playlists = playlists(episode)
        val candidates = voiceReferers(playlists)
        val limit = Semaphore(6)
        val found = java.util.concurrent.ConcurrentLinkedQueue<LocatedRendition>()
        val remaining = (32_000 - started.elapsedNow().inWholeMilliseconds).coerceAtMost(27_000)
        withTimeoutOrNull(remaining) {
            coroutineScope {
                for ((voice, referers) in candidates.entries.sortedByDescending { it.key.isMp4 }) launch {
                    if (voice.isMp4) {
                        for (referer in referers) {
                            val rendition = limit.withPermit { mp4(voice.url, referer) } ?: continue
                            found.add(LocatedRendition(voice, rendition, referer))
                            break
                        }
                    } else {
                        val variants = limit.withPermit {
                            referers.firstNotNullOfOrNull { referer -> hlsVariants(voice.url, referer).takeIf(List<Rendition>::isNotEmpty) }
                        }.orEmpty()
                        for (rendition in variants) launch {
                            val referer = limit.withPermit { referers.firstOrNull { fullHls(rendition.url, it) } }
                            if (referer != null) found.add(LocatedRendition(voice, rendition, referer))
                        }
                    }
                }
            }
        }
        val studioResult = studioLinks?.await()
        if (found.isEmpty() && studioResult == null) unavailable("не удалось подтвердить полную серию")
        val priority = candidates.keys.withIndex().associate { it.value to it.index }
        found.sortedWith(compareBy({ priority.getValue(it.voice) }, { -it.rendition.dimensions.playbackQuality }))
            .distinctBy { (voice, rendition) -> Triple(voice.name, rendition.dimensions, rendition.format) }
            .forEach { (voice, rendition, referer) ->
                val format = if (rendition.format == ExtractorLinkType.VIDEO) "MP4" else "HLS"
                val label = voiceLabel(voice.name, episode.season)
                callback(newExtractorLink(name, "$label · ${rendition.dimensions.dimensions} · $format", rendition.url, rendition.format) {
                    quality = rendition.dimensions.playbackQuality
                    this.referer = referer
                    headers = userAgent
                    // Existing batch downloads match the playlist voice name.
                    extractorData = mapOf("kind" to "ladybug-rendition-v1", "width" to rendition.dimensions.width,
                        "height" to rendition.dimensions.height, "voices" to mapOf("0" to voice.name)).toJson()
                })
            }
        playlists.flatMap { (referer, players) ->
            players.flatMap { StreamTools.labeledUrls(it.subtitle.orEmpty()) }.map { it to referer }
        }.distinctBy { it.first }.filter { mediaUrl(it.first.url) != null }
            .forEach { (subtitle, referer) ->
                subtitleCallback(newSubtitleFile(subtitle.label, subtitle.url) {
                    headers = userAgent + ("Referer" to referer)
                })
            }
        studioResult?.first?.forEach(callback)
        studioResult?.second?.forEach(subtitleCallback)
        true
    }

    override fun getVideoInterceptor(extractorLink: ExtractorLink) = studio?.interceptor(extractorLink)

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

    private suspend fun playlists(episode: EpisodeInfo): List<Playlist> = coroutineScope {
        val path = URI(episode.url).rawPath
        val live = listOf(mainUrl, catalogMirror).distinct().map { origin ->
            val referer = "$origin$path"
            async { readPlaylist("$origin/php/get-playlists.php?ep=${episode.playlistId}", referer) }
        }
        val archive = playlistArchive?.let { origin ->
            async { readPlaylist("$origin/ep/playlists/${episode.playlistId}.txt", episode.url) }
        }
        (live + listOfNotNull(archive)).awaitAll().filterNotNull()
    }

    private fun voiceReferers(playlists: List<Playlist>): Map<Voice, List<String>> =
        playlists.flatMap { playlist -> playlist.voices.map { it to playlist.referer } }.distinct()
            .groupBy({ it.first }, { it.second })

    private fun voiceLabel(voice: String, season: Int): String = when {
        voice == "Дисней" && season in 1..4 -> "Кириллица (Дисней)"
        voice == "ТВ-3" && season in 5..6 -> "Zone Vision (ТВ-3)"
        voice == "ТВ-3 ЦЕНЗУРА" && season in 5..6 -> "Zone Vision (ТВ-3, версия с цензурой)"
        voice == "Английская" -> "Английский дубляж"
        voice == "Французская" -> "Французский оригинал"
        else -> voice
    }

    private suspend fun readPlaylist(url: String, referer: String): Playlist? {
        val players = readText(url, referer, timeoutSeconds = 4)?.let {
            tryParseJson<List<Player>>(it)?.take(4)
        } ?: return null
        return voices(players).takeIf(List<Voice>::isNotEmpty)?.let { Playlist(referer, players, it) }
    }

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

    private suspend fun hasPublishedMedia(episode: EpisodeInfo): Boolean = withTimeoutOrNull(18_000) {
        val (files, streams) = voiceReferers(playlists(episode)).entries.partition { it.key.isMp4 }
        files.any { (voice, referers) -> referers.any { mp4(voice.url, it) != null } } ||
            streams.any { (voice, referers) ->
                referers.any { referer -> hlsVariants(voice.url, referer).any { fullHls(it.url, referer) } }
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

    private suspend fun readText(url: String, referer: String = seriesUrl, limit: Long = 512_000,
        timeoutSeconds: Long = 7): String? = try {
        SourceHttp.readEndpoint(url, userAgent + ("Referer" to referer), timeoutSeconds) { raw ->
            val source = raw.body.source()
            if (source.request(limit + 1)) throw IOException("Media catalog response exceeds $limit bytes")
            source.readUtf8().trimStart('\uFEFF')
        }
    } catch (_: IOException) { null }

    private fun unavailable(detail: String): Nothing = throw ErrorLoadingException("Леди Баг: $detail")
}
