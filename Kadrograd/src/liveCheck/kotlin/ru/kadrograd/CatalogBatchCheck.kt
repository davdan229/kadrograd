package ru.kadrograd

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.getMalId
import com.lagradost.cloudstream3.LoadResponse.Companion.readIdFromString
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SimklSyncServices
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.URI
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue

/** Opt-in inventory and link checks. Full transfer and decoding use the Android checks. */
class CatalogBatchCheck {
    @Test fun auditCatalogBatch() = runBlocking {
        val source = System.getenv("KADROGRAD_AUDIT_SOURCE").orEmpty()
        assumeTrue("Set KADROGRAD_AUDIT_SOURCE to run the catalog audit", source.isNotBlank())
        val provider = when (source) {
            "zona" -> ZonaProvider("https://w1.zona.im")
            "vost" -> VostProvider("https://v14.vost.pw")
            "libria" -> LibriaProvider("https://anilibria.top")
            else -> error("Unknown source")
        }
        val page = input("PAGE", 1, 1..10_000)
        val row = input("ROW", 0, 0..1_000)
        val count = input("COUNT", 3, 1..10)
        val episodeOffset = input("EPISODE_OFFSET", 0, 0..10_000)
        val episodeCount = input("EPISODE_COUNT", 3, 1..15)
        val section = System.getenv("KADROGRAD_AUDIT_SECTION") ?: provider.mainPage.first().data
        val request = provider.mainPage.single { it.data == section }
        val started = Instant.now().toString()
        val network = System.getenv("KADROGRAD_AUDIT_NETWORK").orEmpty()
        fun report(vararg fields: Pair<String, Any?>) {
            println("Catalog audit: " + (mapOf("source" to source, "network" to network, "started" to started) + fields).toJson())
        }
        val exactCard = System.getenv("KADROGRAD_AUDIT_CARD")?.takeIf(String::isNotBlank)
        val cards = if (exactCard != null) {
            require(exactCard.startsWith('/') && !exactCard.startsWith("//") &&
                URI(exactCard).rawPath == exactCard) { "Expected a public card path without query or fragment" }
            listOf(IndexedValue(0, provider.mainUrl.trimEnd('/') + exactCard))
        } else {
            val response = withTimeout(45_000) {
                provider.getMainPage(page, MainPageRequest(request.name, request.data, request.horizontalImages))
            } ?: error("No catalog response")
            val catalog = response.items.flatMap { it.list }.map { it.url }.distinct()
            report("stage" to "catalog", "section" to section, "page" to page, "cards" to catalog.size,
                "nextPage" to response.hasNext, "nextRow" to (row + count).takeIf { it < catalog.size })
            require(row in catalog.indices || (row == 0 && catalog.isEmpty())) { "Catalog row is not available on this page" }
            catalog.withIndex().drop(row).take(count)
        }
        for ((index, url) in cards) {
            // Results contain the public card path and details, never the transient playback URLs.
            val cardId = url.substringBefore('#').substringBefore('?').removePrefix(provider.mainUrl)
            try {
                val title = withTimeoutOrNull(45_000) { provider.load(url) }
                    ?: error("No title response")
                val episodes = when (title) {
                    is MovieLoadResponse -> listOf(Triple<Int?, Int?, String>(null, null, title.dataUrl))
                    is TvSeriesLoadResponse -> title.episodes.map { Triple(it.season, it.episode, it.data) }
                    is AnimeLoadResponse -> title.episodes.values.flatten().distinctBy { it.data }
                        .map { Triple(it.season, it.episode, it.data) }
                    else -> emptyList()
                }
                val poster = title.posterUrl?.takeIf(StreamTools::isHttp)?.let { image ->
                    try {
                        SourceHttp.readEndpoint(image, title.posterHeaders.orEmpty() + ("Range" to "bytes=0-63"), 5) { raw ->
                            raw.header("Content-Type")?.startsWith("image/", ignoreCase = true) == true &&
                                raw.body.source().request(12)
                        }
                    } catch (_: java.io.IOException) { false }
                }
                val mal = title.getMalId()
                report("stage" to "card", "card" to cardId, "row" to index, "title" to title.name, "year" to title.year,
                    "type" to title.type.name, "posterResponded" to poster, "episodes" to episodes.size,
                    "malId" to (mal?.toIntOrNull()?.toString() ?: readIdFromString(mal)[SimklSyncServices.Mal]),
                    "kpId" to if (provider is ZonaProvider) episodes.firstOrNull()?.third?.let {
                        tryParseJson<ZonaProvider.PlaybackRef>(it)?.kpId
                    } else null,
                    "nextEpisodeOffset" to (episodeOffset + episodeCount).takeIf { it < episodes.size })
                for ((season, episode, data) in episodes.drop(episodeOffset).take(episodeCount)) {
                    val links = ConcurrentLinkedQueue<ExtractorLink>()
                    val subtitles = ConcurrentLinkedQueue<String>()
                    val result = try {
                        val reached = withTimeoutOrNull(45_000) {
                            provider.loadLinks(data, false, { subtitles.add(it.lang) }, links::add)
                        }
                        when {
                            reached == null -> "timeout"
                            links.isEmpty() -> "no_available_links"
                            else -> "published_links"
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        failure.javaClass.simpleName
                    }
                    val observations = links.distinctBy { it.url }.map { link ->
                        val context = ZonaTracks.context(link)
                        val mp4 = if (link.type == ExtractorLinkType.VIDEO && !link.url.substringBefore('?').endsWith(".webm", true)) {
                            SourceHttp.probeMp4(link.url, link.referer, link.headers)
                        } else null
                        val dimensions = context?.let { ZonaTracks.Variant(it.width, it.height) } ?: mp4?.variant
                        val verification = when {
                            context != null -> "provider_sample"
                            mp4 != null -> "mp4_sample"
                            link.type == ExtractorLinkType.M3U8 -> hlsSample(link)
                            else -> "published_link"
                        }
                        mapOf("type" to link.type.name, "quality" to link.quality, "label" to link.name,
                            "width" to dimensions?.width, "height" to dimensions?.height,
                            "qualityMatchesDimensions" to dimensions?.let { it.playbackQuality == link.quality },
                            "voices" to context?.voices?.values?.distinct(), "verification" to verification)
                    }
                    report("stage" to "episode", "card" to cardId, "season" to season, "episode" to episode,
                        "status" to result, "subtitles" to subtitles.distinct(), "links" to observations)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                report("stage" to "card", "card" to cardId, "row" to index, "status" to failure.javaClass.simpleName)
            }
        }
    }

    private suspend fun hlsSample(link: ExtractorLink): String {
        val headers = link.headers + if (link.referer.isBlank()) emptyMap() else mapOf("Referer" to link.referer)
        var target = link.url.substringBefore('#')
        return try {
            repeat(3) {
                val (responseUrl, text) = SourceHttp.readEndpoint(target, headers, 4) { response ->
                    val body = response.body.source()
                    require(!body.request(512_001)) { "Playlist exceeds the audit limit" }
                    response.request.url.toString() to body.readUtf8()
                }
                val lines = text.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
                require(lines.firstOrNull() == "#EXTM3U") { "Expected HLS playlist" }
                val next = lines.firstOrNull { !it.startsWith('#') } ?: return "empty_playlist"
                target = URI(responseUrl).resolve(next).toString()
                if (!StreamTools.isHttp(target)) return "invalid_segment_url"
                if (lines.any { it.startsWith("#EXTINF:") }) {
                    if (lines.any { it.startsWith("#EXT-X-KEY:") && !it.contains("METHOD=NONE") }) return "encrypted_playlist"
                    return SourceHttp.readEndpoint(target, headers + ("Range" to "bytes=0-31"), 4) { response ->
                        val bytes = response.body.source().readByteArray(12)
                        when {
                            bytes[0] == 0x47.toByte() || String(bytes, 0, 3, Charsets.US_ASCII) == "ID3" -> "hls_sample"
                            String(bytes, 4, 4, Charsets.US_ASCII) in setOf("ftyp", "styp", "moof") -> "hls_sample"
                            else -> "unexpected_segment_bytes"
                        }
                    }
                }
            }
            "playlist_depth_limit"
        } catch (_: java.io.IOException) { "sample_http_error" }
          catch (_: IllegalArgumentException) { "invalid_playlist" }
          catch (_: java.net.URISyntaxException) { "invalid_playlist_url" }
    }

    private fun input(name: String, default: Int, range: IntRange): Int {
        val value = System.getenv("KADROGRAD_AUDIT_$name")?.toInt() ?: default
        require(value in range) { "$name must be in $range" }
        return value
    }
}
