package ru.kadrograd

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.ErrorLoadingException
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue

/** Opt-in inventory and link checks. Full transfer and decoding use the Android checks. */
class CatalogBatchCheck {
    @Test fun verifiesStableCardReferences() {
        assertEquals("/index.php?newsid=1904", cardReference("vost", "/tip/tv/1904-first.html"))
        assertEquals("/index.php?newsid=1904", cardReference("vost", "/index.php?id=1904"))
        assertEquals("/index.php?newsid=2816", cardReference("vost", "/index.php?newsid=2816"))
        assertEquals("/movies/sample-film", cardReference("zona", "/movies/sample-film"))
        assertEquals("/api/v1/anime/releases/4578", cardReference("libria", "/api/v1/anime/releases/4578"))
        assertNull(cardReference("vost", "/index.php?newsid=1904&token=value"))
        assertNull(cardReference("vost", "/index.php?newsid=0"))
        assertNull(cardReference("vost", "//example.org/index.php?newsid=1904"))
        assertNull(cardReference("zona", "/movies/sample-film?token=value"))
        assertNull(cardReference("libria", "/api/v1/anime/releases/4578#fragment"))
    }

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
        val pages = input("PAGES", 1, 1..100)
        val inventoryOnly = System.getenv("KADROGRAD_AUDIT_INVENTORY_ONLY") == "true"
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
        val exactCards = System.getenv("KADROGRAD_AUDIT_CARD").orEmpty().lineSequence()
            .map(String::trim).filter(String::isNotEmpty).distinct().toList()
        require(exactCards.size <= 10) { "Select up to ten public card references, one per line" }
        require(pages == 1 || inventoryOnly) { "Select inventory-only mode to list multiple pages" }
        require(!inventoryOnly || exactCards.isEmpty()) { "Inventory mode lists catalog pages" }
        val origin = URI(provider.mainUrl)
        suspend fun catalogPage(number: Int): Pair<List<Pair<String, String>>, Boolean> {
            val pageRequest = MainPageRequest(request.name, request.data, request.horizontalImages)
            val response = withTimeout(45_000) {
                // AnimeVost's API and site use different page sizes and ordering.
                if (inventoryOnly && provider is VostProvider) provider.apiMainPage(number, pageRequest)
                else provider.getMainPage(number, pageRequest)
            } ?: error("No catalog response")
            val entries = response.items.flatMap { it.list }.map { card ->
                val uri = URI(card.url)
                require(uri.scheme == origin.scheme && uri.rawAuthority == origin.rawAuthority) {
                    "Catalog card belongs to another origin"
                }
                val ref = requireNotNull(cardReference(source, uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: ""))) {
                    "Unexpected card reference format in $source"
                }
                ref to card.url
            }.distinctBy { it.first }
            report("stage" to "catalog", "section" to section, "page" to number, "cards" to entries.size,
                "nextPage" to response.hasNext, "nextRow" to (row + count).takeIf { !inventoryOnly && it < entries.size })
            entries.forEachIndexed { index, (ref, _) ->
                report("stage" to "inventory", "section" to section, "page" to number, "row" to index, "card" to ref)
            }
            return entries to response.hasNext
        }
        if (inventoryOnly) {
            val seen = mutableSetOf<String>()
            var pagesChecked = 0
            var duplicateRows = 0
            var endReached = false
            for (number in page until minOf(page + pages, 10_001)) {
                val (entries, hasNext) = catalogPage(number)
                pagesChecked++
                duplicateRows += entries.count { !seen.add(it.first) }
                if (!hasNext) {
                    endReached = true
                    break
                }
            }
            report("stage" to "inventory_summary", "section" to section, "firstPage" to page,
                "pagesChecked" to pagesChecked, "uniqueCards" to seen.size, "duplicateRows" to duplicateRows,
                "endReached" to endReached)
            return@runBlocking
        }
        val cards = if (exactCards.isNotEmpty()) {
            exactCards.map { exactCard ->
                val ref = requireNotNull(cardReference(source, exactCard)) { "Expected a public card reference for $source" }
                ref to (provider.mainUrl.trimEnd('/') + exactCard)
            }.distinctBy { it.first }.withIndex().toList()
        } else {
            val (catalog, _) = catalogPage(page)
            require(row in catalog.indices || (row == 0 && catalog.isEmpty())) { "Catalog row is not available on this page" }
            catalog.withIndex().drop(row).take(count)
        }
        for ((index, card) in cards) {
            val (cardId, url) = card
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
                    "durationMinutes" to title.duration,
                    "type" to title.type.name, "posterResponded" to poster, "episodes" to episodes.size,
                    "malId" to (mal?.toIntOrNull()?.toString() ?: readIdFromString(mal)[SimklSyncServices.Mal]),
                    "kpId" to if (provider is ZonaProvider) episodes.firstOrNull()?.third?.let {
                        tryParseJson<ZonaProvider.PlaybackRef>(it)?.kpId
                    } else null,
                    "nextEpisodeOffset" to (episodeOffset + episodeCount).takeIf { it < episodes.size })
                for ((season, episode, data) in episodes.drop(episodeOffset).take(episodeCount)) {
                    val links = ConcurrentLinkedQueue<ExtractorLink>()
                    val subtitles = ConcurrentLinkedQueue<String>()
                    var reason: String? = null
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
                        reason = (failure as? ErrorLoadingException)?.message
                        failure.javaClass.simpleName
                    }
                    val dashTimelines = mutableMapOf<String, Map<String, Any?>>()
                    val observations = links.distinctBy { it.url }.map { link ->
                        val context = ZonaTracks.context(link)
                        val mp4 = if (link.type == ExtractorLinkType.VIDEO && !link.url.substringBefore('?').endsWith(".webm", true)) {
                            SourceHttp.probeMp4(link.url, link.referer, link.headers)
                        } else null
                        val dimensions = context?.let { ZonaTracks.Variant(it.width, it.height) } ?: mp4?.variant
                        val timeline = context?.takeIf { it.kind == "zona-dash-v1" }?.let { dash ->
                            dashTimelines.getOrPut(dash.media) { dashTimeline(dash) }
                        }
                        val verification = when {
                            context != null -> "provider_sample"
                            mp4 != null -> "mp4_sample"
                            link.type == ExtractorLinkType.M3U8 -> hlsSample(link)
                            else -> "published_link"
                        }
                        mapOf("type" to link.type.name, "quality" to link.quality, "label" to link.name,
                            "width" to dimensions?.width, "height" to dimensions?.height, "timeline" to timeline,
                            "qualityMatchesDimensions" to dimensions?.let { it.playbackQuality == link.quality },
                            "voices" to context?.voices?.values?.distinct(), "verification" to verification)
                    }
                    report("stage" to "episode", "card" to cardId, "season" to season, "episode" to episode,
                        "status" to result, "reason" to reason, "subtitles" to subtitles.distinct(), "links" to observations)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                report("stage" to "card", "card" to cardId, "row" to index, "status" to failure.javaClass.simpleName,
                    "reason" to (failure as? ErrorLoadingException)?.message)
            }
        }
    }

    private suspend fun dashTimeline(context: ZonaTracks.Context): Map<String, Any?> = try {
        SourceHttp.readEndpoint(context.transform(context.media), mapOf("User-Agent" to context.agent), 5) { response ->
            val source = response.body.source()
            require(!source.request(2_000_001)) { "DASH manifest exceeds the audit limit" }
            val document = ZonaTracks.manifest(source.readUtf8())
            val root = document.getElementsByTag("MPD").firstOrNull()
            val period = document.getElementsByTag("Period").singleOrNull()
            val declared = root?.attr("mediaPresentationDuration")?.takeIf(String::isNotBlank)
                ?: period?.attr("duration")?.takeIf(String::isNotBlank)
            val trackEnds = document.getElementsByTag("SegmentTemplate").mapNotNull { template ->
                val scale = template.attr("timescale").toLongOrNull() ?: 1L
                if (scale <= 0) return@mapNotNull null
                val segments = template.getElementsByTag("S")
                if (segments.isEmpty()) return@mapNotNull null
                var end = 0L
                for (segment in segments) {
                    val count = (segment.attr("r").toLongOrNull() ?: 0L) + 1L
                    val length = segment.attr("d").toLongOrNull() ?: return@mapNotNull null
                    if (count < 1 || length <= 0) return@mapNotNull null
                    val start = segment.attr("t").toLongOrNull() ?: end
                    end = Math.addExact(start, Math.multiplyExact(length, count))
                }
                val offset = template.attr("presentationTimeOffset").toLongOrNull() ?: 0L
                ((end.toDouble() - offset) * 1_000 / scale).toLong()
            }.distinct().sorted()
            val durationMs = declared?.let {
                val value = Regex("([.,]\\d{9})\\d+(?=S$)").replace(it, "$1")
                runCatching { Duration.parse(value).toMillis() }.getOrNull()
            }
            mapOf("declaredMs" to durationMs, "trackEndsMs" to trackEnds,
                "declared" to declared?.take(48)?.takeIf { it.matches(Regex("[0-9A-Za-z.,+ -]+")) })
        }
    } catch (failure: java.io.IOException) { mapOf("status" to failure.javaClass.simpleName) }
      catch (_: IllegalArgumentException) { mapOf("status" to "invalid_manifest") }
      catch (_: ArithmeticException) { mapOf("status" to "invalid_timeline") }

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

    private fun cardReference(source: String, ref: String): String? = when (source) {
        "zona" -> ref.takeIf { zonaCard.matches(it) }
        "libria" -> ref.takeIf { libriaCard.matches(it) }
        "vost" -> (vostQuery.matchEntire(ref) ?: vostArticle.matchEntire(ref))
            ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }?.let { "/index.php?newsid=$it" }
        else -> null
    }

    private companion object {
        val zonaCard = Regex("/(?:movies|tvseries)/[a-z0-9]+(?:-[a-z0-9]+)*")
        val libriaCard = Regex("/api/v1/anime/releases/[1-9][0-9]*")
        val vostQuery = Regex("""/index\.php\?(?:newsid|id)=(\d+)""")
        val vostArticle = Regex("""/(?:[a-zA-Z0-9_-]+/)*(\d+)-[^/?#]+\.html""")
    }
}
