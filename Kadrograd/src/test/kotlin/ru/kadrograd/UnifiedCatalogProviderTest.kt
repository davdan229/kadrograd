package ru.kadrograd

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addMalId
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import org.junit.Assert.*
import org.junit.Test

class UnifiedCatalogProviderTest {
    @Test fun oneCardOffersVerifiedSeasonsWhileKeepingSeparateFilms() = runBlocking {
        val zona = Fixture("zona")
        val libria = Fixture("libria")
        val vost = Fixture("vost")
        val catalog = UnifiedCatalogProvider(linkedMapOf("zona" to zona, "libria" to libria, "vost" to vost))
        val results = catalog.search("Психопаспорт")
        assertEquals(2, results.size)
        val series = results.single { it.type == TvType.Anime }
        val movie = results.single { it.type == TvType.AnimeMovie }
        val details = catalog.load(series.url) as TvSeriesLoadResponse
        assertEquals(41, details.episodes.size)
        assertEquals(mapOf(1 to 22, 2 to 11, 3 to 8), details.episodes.groupingBy { it.season }.eachCount())
        assertEquals(catalog.name, details.apiName)
        assertEquals(series.url, details.uniqueUrl)

        val links = mutableListOf<ExtractorLink>()
        val subtitles = mutableListOf<SubtitleFile>()
        val episode = details.episodes.first { it.season == 2 && it.episode == 1 }
        assertTrue(catalog.loadLinks(episode.data, false, subtitles::add, links::add))
        assertEquals(listOf(1080, 720, 480), links.map { it.quality })
        assertEquals(setOf(zona.name, libria.name, vost.name), links.map { it.source }.toSet())
        assertEquals(listOf("Русские"), subtitles.map { it.lang })
        assertSame(zona.interceptor, catalog.getVideoInterceptor(links.single { it.source == zona.name }))

        val spinoff = catalog.load(movie.url) as MovieLoadResponse
        links.clear()
        assertTrue(catalog.loadLinks(spinoff.dataUrl, false, {}, links::add))
        assertEquals(listOf(zona.name), links.map { it.source })
    }

    @Test fun remainingSourcesKeepTheCardStableWhenZonaIsUnavailable() = runBlocking {
        val catalog = UnifiedCatalogProvider(linkedMapOf(
            "zona" to Fixture("zona", unavailable = true), "libria" to Fixture("libria"), "vost" to Fixture("vost"),
        ))
        val found = catalog.search("Психопаспорт").single()
        assertTrue(found.url.endsWith("/series/kp-707090"))
        val details = catalog.load(found.url) as TvSeriesLoadResponse
        assertEquals(41, details.episodes.size)
    }

    @Test fun rejectsWrongEditionAndDoesNotMergeTheSeriesWithAnAdaptation() = runBlocking {
        val sameTitle = CatalogEditions.byPath(CatalogPath("zona", "/tvseries/psihopasport"))
        assertNotNull(sameTitle)
        assertNull(CatalogEditions.byPath(CatalogPath("zona", "/movies/psihopasport")))
        val path = CatalogPath("libria", "/api/v1/anime/releases/9527")
        val mismatch = Fixture("libria", mismatchedMal = true).load("https://libria.example${path.path}")
        assertTrue(sameTitle!!.episodesFor(path, mismatch).isEmpty())
    }

    @Test fun studioFilmKeepsOneCardAndOffersBothSources() = runBlocking {
        val official = FilmFixture("mosfilm")
        val zona = FilmFixture("zona")
        val catalog = UnifiedCatalogProvider(linkedMapOf("zona" to zona, "mosfilm" to official))
        val card = catalog.search("Владивосток").single()
        assertTrue(card.url.endsWith("/film/kp-4456630"))
        val opened = catalog.load(card.url) as MovieLoadResponse
        val previous = catalog.load("${catalog.mainUrl}/catalog/source/zona/movies/vladivostok-2021") as MovieLoadResponse
        assertEquals(opened.uniqueUrl, previous.uniqueUrl)
        val links = mutableListOf<ExtractorLink>()
        assertTrue(catalog.loadLinks(opened.dataUrl, false, {}, links::add))
        assertEquals(listOf(1080, 720), links.map { it.quality })
        assertEquals(setOf(official.name, zona.name), links.map { it.source }.toSet())

        zona.available = false
        val fallback = catalog.load(card.url) as MovieLoadResponse
        assertEquals(opened.uniqueUrl, fallback.uniqueUrl)
        links.clear()
        assertTrue(catalog.loadLinks(fallback.dataUrl, false, {}, links::add))
        assertEquals(listOf(official.name), links.map { it.source })

        zona.available = true
        official.wrongRelease = true
        links.clear()
        val original = catalog.load(card.url) as MovieLoadResponse
        assertTrue(catalog.loadLinks(original.dataUrl, false, {}, links::add))
        assertEquals(listOf(zona.name), links.map { it.source })
    }

    private class FilmFixture(private val id: String) : MainAPI() {
        override var name = "Fixture $id"
        override var mainUrl = "https://$id.example"
        var available = true
        var wrongRelease = false
        private val film = requireNotNull(CatalogFilms.byKey("kp-4456630"))
        private val path = film.paths.single { it.source == id }

        override suspend fun search(query: String): List<SearchResponse> {
            if (!available) throw ErrorLoadingException("Нет соединения")
            return listOf(newMovieSearchResponse(film.title, mainUrl + path.path, TvType.Movie, fix = false))
        }

        override suspend fun load(url: String): LoadResponse {
            if (!available) throw ErrorLoadingException("Нет соединения")
            assertEquals(mainUrl + path.path, url)
            val playback = if (id == "zona") ZonaProvider.PlaybackRef(url, film.kpId).toJson()
            else MosfilmProvider.Playback(url, if (wrongRelease) "wrong" else film.rutubeId).toJson()
            return newMovieLoadResponse(film.title, url, TvType.Movie, playback) { year = film.year }
        }

        override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit,
            callback: (ExtractorLink) -> Unit): Boolean {
            callback(newExtractorLink(name, name, "$mainUrl/video.mp4", ExtractorLinkType.VIDEO) {
                quality = if (id == "mosfilm") 1080 else 720
            })
            return true
        }
    }

    private class Fixture(private val id: String, private val unavailable: Boolean = false,
        private val mismatchedMal: Boolean = false) : MainAPI() {
        override var name = "Fixture $id"
        override var mainUrl = "https://$id.example"
        override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)
        val interceptor = Interceptor { it.proceed(it.request()) }
        val series = requireNotNull(CatalogEditions.byKey("kp-707090"))

        override suspend fun search(query: String): List<SearchResponse> {
            if (unavailable) throw ErrorLoadingException("Нет соединения")
            return series.paths().filter { it.source == id }.map {
                newAnimeSearchResponse(query, mainUrl + it.path, TvType.Anime, fix = false)
            } + if (id == "zona") listOf(newMovieSearchResponse(query, "$mainUrl/movies/psihopasport", TvType.AnimeMovie)) else emptyList()
        }

        override suspend fun load(url: String): LoadResponse {
            if (unavailable) throw ErrorLoadingException("Нет соединения")
            if (url.endsWith("/movies/psihopasport")) {
                return newMovieLoadResponse("Фильм", url, TvType.AnimeMovie, "film")
            }
            if (id == "zona") {
                val episodes = series.editions.flatMap { s ->
                    (1..s.episodes).map { ep ->
                        newEpisode(ZonaProvider.PlaybackRef(url, series.kpId, s.season, ep).toJson(), {
                            season = s.season
                            episode = ep
                        }, fix = false)
                    }
                }
                return newTvSeriesLoadResponse(series.title, url, TvType.Anime, episodes)
            }
            val releaseId = url.substringAfterLast(if (id == "libria") '/' else '=').toInt()
            val edition = series.editions.single { releaseId == if (id == "libria") it.libriaId else it.vostId }
            return newAnimeLoadResponse(series.title, url, TvType.Anime) {
                year = edition.year
                addMalId(if (mismatchedMal) 99999 else edition.malId)
                addEpisodes(DubStatus.Dubbed, (1..edition.episodes).map { n ->
                    newEpisode("$releaseId/$n", { episode = n }, fix = false)
                })
            }
        }

        override fun getVideoInterceptor(extractorLink: ExtractorLink) = interceptor

        override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit,
            callback: (ExtractorLink) -> Unit): Boolean {
            val resolution = when (id) { "libria" -> 1080; "zona" -> 720; else -> 480 }
            callback(newExtractorLink(name, name, "$mainUrl/video.mp4", ExtractorLinkType.VIDEO) {
                quality = resolution
            })
            if (id != "vost") subtitleCallback(newSubtitleFile("Русские", "https://subtitles.example/ru.vtt"))
            return true
        }
    }
}
