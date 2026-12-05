package ru.kadrograd

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import java.net.URI

internal class UnifiedCatalogProvider(private val sources: Map<String, MainAPI>) : QualityProvider() {
    override var name = "Кадроград"
    override var mainUrl = "https://github.com/davdan229/kadrograd"
    override var lang = "ru"
    override val hasMainPage = true
    override val hasDownloadSupport get() = ClientCapabilities.adaptiveDownloads
    override val supportedTypes = sources.values.flatMap { it.supportedTypes }.toSet()
    override val mainPage get() = mainPageOf(
        "movies" to CatalogLabels.movies,
        "series" to CatalogLabels.series,
        "movies/filter?genre=multfilm" to CatalogLabels.cartoons,
        "series/filter?genre=multfilm" to CatalogLabels.animatedSeries,
        "anime-series" to CatalogLabels.animeSeries,
        "anime-movies" to CatalogLabels.animeMovies,
        "verified-4k" to CatalogLabels.uhdMovies,
    )
    private val catalog = "$mainUrl/catalog/"

    override suspend fun search(query: String): List<SearchResponse> = coroutineScope {
        val groups = sources.map { (id, api) ->
            async { available { api.search(query) }?.mapNotNull { hit(id, api, it) } }
        }.awaitAll()
        if (groups.all { it == null }) unavailable()
        val lists = groups.filterNotNull()
        val hits = (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { row -> lists.mapNotNull { it.getOrNull(row) } }
        cards(hits)
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse = coroutineScope {
        val routes = when (request.data) {
            "anime-series" -> listOf("libria" to "series", "vost" to "series", "zona" to "series/filter?genre=anime")
            "anime-movies" -> listOf("libria" to "movies", "vost" to "movies", "zona" to "movies/filter?genre=anime")
            else -> listOf("zona" to request.data)
        }
        val groups = routes.mapNotNull { (id, section) ->
            val api = sources[id] ?: return@mapNotNull null
            val item = api.mainPage.firstOrNull { it.data == section } ?: return@mapNotNull null
            async {
                available { api.getMainPage(page, MainPageRequest(item.name, item.data, item.horizontalImages)) }?.let { result ->
                    result.items.flatMap { it.list }.mapNotNull { hit(id, api, it) } to result.hasNext
                }
            }
        }.awaitAll().filterNotNull()
        if (groups.isEmpty()) unavailable()
        newHomePageResponse(request.name, cards(groups.flatMap { it.first }), hasNext = groups.any { it.second })
    }

    private data class Hit(val path: CatalogPath, val card: SearchResponse)

    private fun hit(id: String, api: MainAPI, card: SearchResponse): Hit? {
        val uri = runCatching { URI(card.url) }.getOrNull() ?: return null
        val origin = URI(api.mainUrl)
        if (uri.scheme != origin.scheme || uri.rawAuthority != origin.rawAuthority) return null
        val path = uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: "")
        return CatalogPath(id, path).takeIf {
            validPath(it.path) && (id != "mosfilm" || CatalogFilms.byPath(it) != null || it.path in MosfilmProvider.editions)
        }
            ?.let { Hit(it, card) }
    }

    private fun cards(hits: List<Hit>): List<SearchResponse> {
        return hits.groupBy { CatalogEditions.byPath(it.path)?.let { series -> "series/${series.key}" }
            ?: CatalogFilms.byPath(it.path)?.let { film -> "film/${film.key}" }
            ?: "source/${it.path.source}${it.path.path}" }.map { (key, group) ->
            val series = CatalogEditions.byPath(group.first().path)
            val film = CatalogFilms.byPath(group.first().path)
            val source = group.firstOrNull { it.path.source == "zona" && series != null }?.card ?: group.first().card
            val label = series?.title ?: film?.title ?: source.name
            val type = when {
                series != null -> TvType.Anime
                film != null -> TvType.Movie
                else -> source.type ?: TvType.Movie
            }
            val url = catalog + key
            val dub = group.mapNotNull { (it.card as? AnimeSearchResponse)?.dubStatus }.flatten().toMutableSet()
            val poster = group.firstOrNull { it.card.posterUrl != null }?.card ?: source
            val result = if (series != null || (film == null && source is AnimeSearchResponse)) {
                newAnimeSearchResponse(label, url, type, fix = false) {
                    if (dub.isNotEmpty()) dubStatus = dub
                    year = series?.editions?.first()?.year ?: (source as? AnimeSearchResponse)?.year
                }
            } else {
                newMovieSearchResponse(label, url, type, fix = false) {
                    year = film?.year ?: (source as? MovieSearchResponse)?.year
                }
            }
            result.posterUrl = poster.posterUrl
            result.posterHeaders = poster.posterHeaders
            result.quality = group.firstNotNullOfOrNull { it.card.quality }
            result.score = source.score
            result
        }
    }

    override suspend fun load(url: String): LoadResponse {
        if (!url.startsWith(catalog)) unavailable()
        val key = url.removePrefix(catalog)
        if (key.startsWith("series/")) return loadSeries(url, CatalogEditions.byKey(key.removePrefix("series/")) ?: unavailable())
        if (key.startsWith("film/")) return loadFilm(url, CatalogFilms.byKey(key.removePrefix("film/")) ?: unavailable())
        val route = key.takeIf { it.startsWith("source/") }?.removePrefix("source/") ?: unavailable()
        val source = route.substringBefore('/')
        val relative = "/" + route.substringAfter('/', "")
        val api = sources[source] ?: unavailable()
        if (!validPath(relative)) unavailable()
        val path = CatalogPath(source, relative)
        CatalogEditions.byPath(path)?.let { return loadSeries(catalog + "series/" + it.key, it) }
        CatalogFilms.byPath(path)?.let { return loadFilm(catalog + "film/" + it.key, it) }
        val title = api.load(api.mainUrl.trimEnd('/') + relative) ?: unavailable()
        val originalId = title.uniqueUrl
        return title.apply {
            apiName = this@UnifiedCatalogProvider.name
            this.url = url
            uniqueUrl = originalId
            when (this) {
                is MovieLoadResponse -> dataUrl = listOf(Playback(source, dataUrl)).toJson()
                is AnimeLoadResponse -> episodes.entries.forEach { entry ->
                    entry.setValue(entry.value.map { it.copy(data = listOf(Playback(source, it.data)).toJson()) })
                }
                is TvSeriesLoadResponse -> episodes = episodes.map { it.copy(data = listOf(Playback(source, it.data)).toJson()) }
                else -> unavailable()
            }
        }
    }

    private suspend fun loadFilm(url: String, film: CatalogFilm): MovieLoadResponse = coroutineScope {
        val releases = film.paths.mapNotNull { path ->
            val api = sources[path.source] ?: return@mapNotNull null
            async {
                val response = available { api.load(api.mainUrl.trimEnd('/') + path.path) } as? MovieLoadResponse
                    ?: return@async null
                response.takeIf { film.matches(path, it) }?.let { path to it }
            }
        }.awaitAll().filterNotNull()
        val card = releases.firstOrNull()?.second ?: unavailable()
        val originalId = sources[film.zona.source]?.let { it.mainUrl.trimEnd('/') + film.zona.path } ?: url
        val details = releases.firstOrNull { it.first == film.mosfilm }?.second
        val playback = releases.map { (path, response) -> Playback(path.source, response.dataUrl) }.toJson()
        card.apply {
            name = film.title
            apiName = this@UnifiedCatalogProvider.name
            this.url = url
            uniqueUrl = originalId
            dataUrl = playback
            if (posterUrl == null) posterUrl = details?.posterUrl
            if (plot.isNullOrBlank()) plot = details?.plot
        }
    }

    private suspend fun loadSeries(url: String, series: CatalogSeries): LoadResponse = coroutineScope {
        val releases = series.paths().mapNotNull { path ->
            val api = sources[path.source] ?: return@mapNotNull null
            async {
                val response = available { api.load(api.mainUrl.trimEnd('/') + path.path) } ?: return@async null
                val episodes = series.episodesFor(path, response).takeIf { it.isNotEmpty() } ?: return@async null
                Triple(path, response, episodes)
            }
        }.awaitAll().filterNotNull()
        val metadata = (releases.firstOrNull { (path, _, episodes) ->
            path.source == "zona" || episodes.first().season == 1
        } ?: releases.firstOrNull())?.second ?: unavailable()
        val eps = releases.flatMap { (path, _, episodes) -> episodes.map { Playback(path.source, it.data) to it } }
            .groupBy { (_, episode) -> requireNotNull(episode.season) to requireNotNull(episode.episode) }
            .entries.sortedWith(compareBy({ it.key.first }, { it.key.second })).map { (_, variants) ->
                variants.first().second.copy(data = variants.map { it.first }.distinct().toJson())
            }
        newTvSeriesLoadResponse(series.title, url, TvType.Anime, eps) {
            year = series.editions.first().year
            posterUrl = metadata.posterUrl
            posterHeaders = metadata.posterHeaders
            backgroundPosterUrl = metadata.backgroundPosterUrl
            logoUrl = metadata.logoUrl
            plot = metadata.plot
            tags = metadata.tags
            score = metadata.score
            duration = metadata.duration
            actors = releases.flatMap { it.second.actors.orEmpty() }.distinct().take(30)
            trailers = metadata.trailers
            contentRating = metadata.contentRating
        }
    }

    override fun getVideoInterceptor(extractorLink: ExtractorLink): Interceptor? =
        sources.values.firstOrNull { it.name == extractorLink.source }?.getVideoInterceptor(extractorLink)

    override suspend fun loadSourceLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit): Boolean = coroutineScope {
        val refs = tryParseJson<List<Playback>>(data)?.takeIf { it.size in 1..16 } ?: return@coroutineScope false
        val offered = refs.mapNotNull { ref ->
            val api = sources[ref.source] ?: return@mapNotNull null
            async {
                val links = java.util.concurrent.ConcurrentLinkedQueue<ExtractorLink>()
                val subs = java.util.concurrent.ConcurrentLinkedQueue<SubtitleFile>()
                available { api.loadLinks(ref.data, isCasting, subs::add, links::add) }
                links.toList() to subs.toList()
            }
        }.awaitAll()
        val links = offered.flatMap { it.first }.distinctBy { Triple(it.url, it.quality, it.extractorData) }
        if (links.isEmpty()) unavailable()
        offered.flatMap { it.second }.distinctBy { it.lang to it.url }.forEach(subtitleCallback)
        links.forEach(callback)
        true
    }

    private fun validPath(path: String): Boolean {
        if (path.length !in 2..700 || !path.startsWith('/') || path.startsWith("//")) return false
        val uri = runCatching { URI(path) }.getOrNull() ?: return false
        return uri.scheme == null && uri.rawAuthority == null && uri.rawFragment == null &&
            uri.path.split('/').none { it == "." || it == ".." || '\\' in it }
    }

    private suspend fun <T> available(block: suspend () -> T?): T? = withTimeoutOrNull(35_000) {
        try { block() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: ErrorLoadingException) { null }
        catch (_: java.io.IOException) { null }
    }

    private fun unavailable(): Nothing = throw ErrorLoadingException("Кадроград: каталог или выбранный выпуск недоступен")

    data class Playback(@JsonProperty("source") val source: String, @JsonProperty("data") val data: String)
}
