package ru.kadrograd

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.runBlocking
import mockwebserver3.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.Collections

class ZonaContractTest {
    private lateinit var server: MockWebServer
    private lateinit var provider: ZonaProvider
    private val requests = Collections.synchronizedList(mutableListOf<RecordedRequest>())
    private var reply: (RecordedRequest) -> Pair<Int, String> = { 404 to "" }
    private var headerDelay: (RecordedRequest) -> Long = { 0 }
    private var base = ""
    @Before fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val (code, body) = reply(request)
                return MockResponse.Builder().code(code).body(body).addHeader("Date", "Sun, 18 Oct 2026 04:19:18 GMT")
                    .apply { if (request.method == "POST") addHeader("Content-Type","text/x-component") }
                    .apply {
                        if (request.url.encodedPath.startsWith("/poster-primary/")) addHeader("Content-Type","text/html")
                        if (request.url.encodedPath.startsWith("/poster-fallback/")) {
                            addHeader("Content-Type","image/png")
                            body(okio.Buffer().write(java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/h9sAAAAASUVORK5CYII=")))
                        }
                    }
                    .headersDelay(headerDelay(request),java.util.concurrent.TimeUnit.MILLISECONDS).build()
            }
        }
        server.start(); base = server.url("/").toString().trimEnd('/')
        provider = ZonaProvider(base).apply {
            videoApiOrigins = listOf(base); streamApiOrigins = listOf(base); posterOrigins = emptyList()
        }
    }
    @After fun stop() { server.close() }
    @Test fun missingPosterUsesTheMatchingReleaseImageAndRejectsHtml() = runBlocking {
        provider.posterOrigins = listOf("$base/poster-primary", "$base/poster-fallback")
        reply = { request -> when {
            request.url.encodedPath.startsWith("/poster-primary/") -> 200 to "<html>Image unavailable</html>"
            request.url.encodedPath.startsWith("/poster-fallback/") -> 200 to "JPEG".repeat(32)
            else -> 200 to """{"data":{"slug":"film","title":"Фильм","kp_id":123}}"""
        } }
        val loaded = provider.load("$base/movies/film")
        assertEquals("$base/poster-fallback/123.jpg", loaded.posterUrl)
        assertTrue(requests.filter { it.url.encodedPath.startsWith("/poster-") }.all { it.method == "GET" })
    }
    private fun details(season: Int = 1, kp: Int = 412344) = """{"data":{"slug":"mentalist-2008","title":"Менталист","kp_id":$kp,"year":2008,"cover_url":"$base/poster.jpg",
        "rating":8.1,"age_limit":18,"backdrop_url":"https://cdn.example/backdrop.jpg",
        "meta":{"actors":[{"name":"Саймон Бейкер","role":"Патрик Джейн"}]},
        "seasons":[{"part":1,"episode_count":2},{"part":7,"episode_count":1}],
        "episodes":[{"part":${if (season == 7) 13 else 1},"title":"$season серия"}${if (season == 1) ",{\"part\":2,\"title\":null}" else ""}]}}"""
    private fun stored(ep: Int = 1) = ZonaProvider.PlaybackRef("$base/tvseries/mentalist-2008", 412344, 1, ep).toJson()
    private fun encoded(body: String) = ZonaTransport.encode(body, 31, ByteArray(12) { (it + 1).toByte() })
    private fun setup(mediaCode: Int = 206, streamBody: String? = null) {
        reply = { req -> when (req.url.encodedPath) {
            "/api/series/mentalist-2008" -> 200 to details(if (req.url.queryParameter("season") == "7") 7 else 1)
            "/getTime" -> 200 to ""
            "/getVideoSources" -> 200 to encoded("""{"data":[{"video_source_type_id":3,"kinopoisk_id":412344,"episode_key":"S01E01","download_link_key":"7179-title"}]}""")
            "/getStreams/" -> 200 to encoded(streamBody ?: """[{"url":"$base/720.mp4?signature=fresh","resolution":"720p","translation":"Дубляж","subtitles":[{"name":"Русские","source":{"url":"$base/sub.vtt"}}]}]""")
            "/720.mp4" -> mediaCode to "\u0000\u0000\u0000 ftypisom"
            else -> 404 to ""
        } }
    }
    @Test fun catalogPagingKeepsOldTitlesAndExcludesTrailers() = runBlocking {
        reply = { 200 to """{"data":[{"slug":"king","title":"Король Лев","year":1994},{"slug":"trailer","title":"Реклама","is_trailer":true}],"links":{"next":"https://other/api/movies?page=3"}}""" }
        val page = provider.getMainPage(2, MainPageRequest("Мультфильмы", "movies/filter?genre=multfilm", false))
        assertTrue(page.hasNext); assertEquals(TvType.Cartoon, page.items.single().list.single().type)
        assertEquals(1994, (page.items.single().list.single() as MovieSearchResponse).year)
        assertEquals("2", requests.single().url.queryParameter("page")); assertEquals("multfilm", requests.single().url.queryParameter("genre"))
        assertEquals(base, provider.mainUrl)
        assertFalse(provider.hasDownloadSupport)
    }
    @Test fun unavailableCatalogApiUsesTheSameGenreAndPageFromTheWebsite() = runBlocking {
        reply = { request -> when (request.url.encodedPath) {
            "/api/movies/filter", "/api/series" -> 403 to ""
            "/movies/filter/genre-multfilm" -> {
                val items = """[{"slug":"animation","title":"Мультфильм","year":1994},
                    {"slug":"trailer","title":"Трейлер","is_trailer":true}]"""
                val state = """{"entities":$items,"filters":{"genre":"multfilm"},"initialPage":2}"""
                val packed = listOf(1, "19:$state").toJson()
                200 to "<html><script>self.__next_f.push($packed)</script></html>"
            }
            "/tvseries" -> {
                val state = """{"entities":[{"slug":"series","title":"Сериал"}],"initialPage":1}"""
                val packed = listOf(1, "21:$state").toJson()
                200 to "<html><script>self.__next_f.push($packed)</script></html>"
            }
            else -> 404 to ""
        } }
        val animation = provider.getMainPage(2, MainPageRequest("Мультфильмы", "movies/filter?genre=multfilm", false))
        assertEquals("$base/movies/animation", animation.items.single().list.single().url)
        assertEquals(TvType.Cartoon, animation.items.single().list.single().type)
        assertFalse(animation.hasNext)
        assertEquals("2", requests.last().url.queryParameter("page"))
        val series = provider.getMainPage(1, MainPageRequest("Сериалы", "series", false))
        assertEquals("$base/tvseries/series", series.items.single().list.single().url)
    }
    @Test fun fourKRowShowsOnlyVerifiedMoviesFromThisCatalog() = runBlocking {
        val uhd = listOf(ZonaTracks.Variant(3840, 2160))
        provider.badges.observe("$base/movies/film", uhd)
        provider.badges.observe("$base/tvseries/series", uhd)
        provider.badges.observe("https://elsewhere.example/movies/other", uhd)
        provider.badges.observe("$base/movies/full-hd", listOf(ZonaTracks.Variant(1920, 1080)))
        reply = { 200 to """{"data":{"slug":"film","title":"Фильм","kp_id":123}}""" }
        val row = provider.getMainPage(1, MainPageRequest("Фильмы в 4K", "verified-4k", false))
        assertEquals(SearchQuality.FourK, row.items.single().list.single().quality)
        assertEquals(setOf("/api/movies/film", "/api/movies/bolshoi-bak", "/api/movies/sintel", "/api/movies/slezy-stali"),
            requests.map { it.url.encodedPath }.toSet())
        assertFalse(row.hasNext)
    }
    @Test fun searchEncodesQueryAndDoesNotIncludeVideosFiltersOrTrailers() = runBlocking {
        reply = { 200 to """<title>Результаты поиска по запросу — Zona</title>
            <a title="Менталист" href="/tvseries/mentalist-2008"><img alt="Сериал Менталист (2008)" src="/poster.jpg"></a>
            <a title="Жанр" href="/movies/filter/genre-anime"><img></a><a title="Трейлер" href="/trailers/film"><img></a>""" }
        assertEquals("Менталист", provider.search("Менталист & я").single().name)
        assertTrue(requests.single().url.encodedPath.contains("%26"))
        assertEquals("identity",requests.single().headers["Accept-Encoding"])
        provider.badges.observe("$base/tvseries/mentalist-2008",listOf(ZonaTracks.Variant(3840,2160)))
        assertEquals(SearchQuality.FourK,provider.search("Менталист").single().quality)
        provider.badges.observe("$base/tvseries/mentalist-2008",emptyList(),listOf("Дубляж"))
        val dubbed = provider.search("Менталист").single() as AnimeSearchResponse
        assertEquals(TvType.TvSeries,dubbed.type)
        assertEquals(SearchQuality.FourK,dubbed.quality)
        assertTrue(dubbed.dubStatus.orEmpty().contains(DubStatus.Dubbed))
    }
    @Test fun publishedUhdIndexCanAddANewMovieAndCannotSubstituteAnotherTitle() = runBlocking {
        provider.uhdIndexUrl = "$base/uhd.json"
        var catalogId = 123
        reply = { req -> when (req.url.encodedPath) {
            "/uhd.json" -> 200 to """{"version":1,"movies":[
                {"slug":"new-film","kpId":123,"width":3840,"height":1608,"checked":${System.currentTimeMillis()}}
            ]}"""
            "/api/movies/new-film" -> 200 to """{"data":{"slug":"new-film","title":"Новый фильм","kp_id":$catalogId}}"""
            else -> 404 to ""
        } }
        val row = provider.getMainPage(1, MainPageRequest("Фильмы в 4K", "verified-4k", false))
        assertEquals(listOf("Новый фильм"), row.items.single().list.map { it.name })
        assertEquals(SearchQuality.FourK, row.items.single().list.single().quality)
        catalogId = 999
        val changed = provider.getMainPage(1, MainPageRequest("Фильмы в 4K", "verified-4k", false))
        assertTrue(changed.items.single().list.isEmpty())
    }
    @Test fun shortLadybugSearchFindsOneSeriesAndKeepsTheMovie() = runBlocking {
        val series = LadybugProvider(base).apply { searchThroughZona = true }
        provider.ladybugSeries = series
        reply = { 200 to """<title>Результаты поиска</title>
            <a title="Леди Баг и Супер-Кот" href="/tvseries/ladybug"><img alt="Леди Баг и Супер-Кот (2015)"></a>
            <a title="Леди Баг и Супер-Кот" href="/movies/ladybug"><img alt="Леди Баг и Супер-Кот (2023)"></a>""" }
        assertTrue(series.search("леди баг").isEmpty())
        val result = provider.search("леди баг")
        assertTrue(result.first() is TvSeriesSearchResponse)
        assertEquals(listOf("$base/ep/", "$base/movies/ladybug"), result.map { it.url })
        assertEquals(series.name, result.first().apiName)
        reply = { 503 to "" }
        assertEquals("$base/ep/", provider.search("леди баг").single().url)
    }
    @Test fun emptySearchRetriesShorterQueriesAndOnlyReturnsCloseTitles() = runBlocking {
        reply = { request ->
            val cards = if (request.url.pathSegments.last() == "мента") """
                <a title="Мент в законе" href="/tvseries/ment-v-zakone"><img></a>
                <a title="Менталист" href="/tvseries/mentalist-2008"><img></a>
            """ else ""
            200 to "<title>Результаты поиска по запросу — Zona</title>$cards"
        }
        assertEquals(listOf("Менталист"),provider.search("Менталсит").map { it.name })
        assertEquals("Менталсит",requests.first().url.pathSegments.last())
        assertTrue(requests.size <= 4)
    }

    @Test fun aSpecialInSearchDoesNotStopFindingTheExactSeries() = runBlocking {
        reply = { req ->
            val cards = when (req.url.pathSegments.last()) {
                "Леди Баг и Супер-Кот" -> """<a title="Леди Баг и Супер-Кот: Спецвыпуск" href="/movies/special"><img></a>"""
                "леди баг и супер кот" -> """<a title="Леди Баг и Супер-Кот" href="/tvseries/show"><img></a>"""
                else -> ""
            }
            200 to "<title>Результаты поиска по запросу</title>$cards"
        }
        val cards = provider.search("Леди Баг и Супер-Кот")
        assertEquals(listOf("$base/tvseries/show", "$base/movies/special"), cards.map { it.url })
    }
    @Test fun allPublishedSeasonsUseExactSeasonAndEpisodeNumbers() = runBlocking {
        setup()
        val loaded = provider.load("$base/tvseries/mentalist-2008") as TvSeriesLoadResponse
        assertEquals("$base/poster.jpg", loaded.posterUrl)
        assertEquals(Score.from10(8.1),loaded.score)
        assertEquals("18+",loaded.contentRating)
        assertNull(loaded.backgroundPosterUrl)
        assertEquals("Патрик Джейн",loaded.actors!!.single().roleString)
        assertEquals(listOf(1 to 1, 1 to 2, 7 to 13), loaded.episodes.map { it.season to it.episode })
        assertEquals("Серия 2", loaded.episodes[1].name)
        assertTrue(requests.any { it.url.queryParameter("season") == "7" })
        assertFalse(loaded.episodes.any { it.data.contains("signature") })
    }

    @Test fun anUnavailableSeasonDoesNotHideTheOtherSeasons() = runBlocking {
        setup()
        val existing = reply
        var seasonTwo: Pair<Int, String> = 403 to ""
        reply = { req ->
            if (req.url.encodedPath != "/api/series/mentalist-2008") existing(req) else when (req.url.queryParameter("season")) {
                null -> 200 to details().replace("""{"part":7""", """{"part":2,"episode_count":1},{"part":7""")
                "2" -> seasonTwo
                else -> existing(req)
            }
        }
        val url = "$base/tvseries/mentalist-2008"
        fun numbers(series: LoadResponse) = (series as TvSeriesLoadResponse).episodes.map { it.season to it.episode }
        assertEquals(listOf(1 to 1, 1 to 2, 7 to 13), numbers(provider.load(url)))
        seasonTwo = 200 to details(2, kp = 99)
        assertEquals(listOf(1 to 1, 1 to 2, 7 to 13), numbers(provider.load(url)))
        seasonTwo = 200 to details(2)
        assertEquals(listOf(1 to 1, 1 to 2, 2 to 1, 7 to 13), numbers(provider.load(url)))
    }
    @Test fun unavailableSearchPageFallsBackToPublishedSuggestionsButAccessDenialDoesNot() = runBlocking {
        var status = 502
        reply = { req ->
            if (req.method == "POST") 200 to """0:{"a":"$@1","f":""}
                |1:[{"title":"Менталист","slug":"mentalist-2008","type":"series","year":2008,"is_published":1},
                |{"title":"Трейлер","slug":"trailer","type":"movie","is_published":1,"is_manifest":1}]""".trimMargin().replace(",\n",",")
            else status to ""
        }
        assertEquals("Менталист",provider.search("Менталист").single().name)
        assertEquals(listOf("GET","GET","POST"),requests.map { it.method })
        assertTrue(requests.last().body!!.utf8().contains("Менталист"))
        requests.clear()
        status = 403
        try { provider.search("Менталист"); fail("Access denial must not trigger fallback") }
        catch (e: ErrorLoadingException) { assertTrue(e.message.orEmpty().contains("403")) }
        assertEquals(listOf("GET"),requests.map { it.method })
    }
    @Test fun playbackRefreshesUrlsPassesVoiceQualityAndSubtitles() = runBlocking {
        setup(); val links = mutableListOf<ExtractorLink>(); val subs = mutableListOf<SubtitleFile>()
        assertTrue(provider.loadLinks(stored(), false, subs::add, links::add))
        assertEquals(720, links.single().quality); assertTrue(links.single().name.contains("Дубляж")); assertTrue(links.single().url.endsWith("signature=fresh"))
        assertEquals("$base/sub.vtt", subs.single().url)
        val query = requests.first { it.url.encodedPath == "/getVideoSources" }.url.queryParameter("q")!!
        assertTrue(ZonaTransport.decode(query, 17).contains("episode_key=S01E01"))
        val selected = requests.first { it.url.encodedPath == "/getStreams/" }.url.queryParameter("q")!!
        assertTrue(ZonaTransport.decode(selected, 17).contains("key=7179&season=1&episode=1"))
    }

    @Test fun openingAMovieCanPlayWithoutASecondCatalogRequestForTheSameCard() = runBlocking {
        setup()
        val previous = reply
        var catalogStatus = 200
        reply = { req -> when (req.url.encodedPath) {
            "/api/movies/film" -> catalogStatus to """{"data":{"slug":"film","title":"Фильм","kp_id":412344}}"""
            "/api/movies/preview" -> 200 to """{"data":{"slug":"preview","title":"Другой фильм","kp_id":54321}}"""
            else -> previous(req)
        } }
        val movie = provider.load("$base/movies/film") as MovieLoadResponse
        provider.load("$base/movies/preview")
        catalogStatus = 403
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(movie.dataUrl, false, {}, links::add))
        assertEquals(720, links.single().quality)
        assertEquals(1, requests.count { it.url.encodedPath == "/api/movies/film" })
        val differentEdition = ZonaProvider.PlaybackRef(movie.url, 999).toJson()
        try {
            provider.loadLinks(differentEdition, false, {}, links::add)
            fail("Other edition must revalidate the catalog identity")
        } catch (expected: ErrorLoadingException) {
            assertTrue(expected.message.orEmpty().contains("403"))
        }
        assertEquals(2, requests.count { it.url.encodedPath == "/api/movies/film" })
    }

    @Test fun exactPublicMoviePageCanSupplyMetadataWhenTheCatalogDoesNotRespond() = runBlocking {
        var canonical = "$base/movies/film"
        reply = { req -> when (req.url.encodedPath) {
            "/api/movies/film" -> 403 to ""
            "/movies/film" -> 200 to """<link rel="canonical" href="$canonical">
                <meta property="og:type" content="video.movie">
                <meta property="og:title" content="Фильм (2008)">
                <meta property="video:duration" content="6300">
                <meta name="ya:ovs:content_id" content="412344">
                <meta name="ya:ovs:poster" content="$base/cover.jpg">
                <meta name="ya:ovs:genre" content="мультфильм">
                <h1>Фильм</h1>"""
            else -> 404 to ""
        } }
        val movie = provider.load("$base/movies/film") as MovieLoadResponse
        assertEquals(2008, movie.year)
        assertEquals(105, movie.duration)
        assertEquals(TvType.Cartoon, movie.type)
        assertEquals("$base/cover.jpg", movie.posterUrl)
        assertEquals(ZonaProvider.PlaybackRef(movie.url, 412344).toJson(), movie.dataUrl)
        canonical = "$base/movies/different-edition"
        try {
            provider.load(movie.url)
            fail("A different movie page must not be used")
        } catch (expected: ErrorLoadingException) {
            assertTrue(expected.message.orEmpty().contains("403"))
        }
    }

    @Test fun filePublicationTagsCannotAdvertiseUnverifiedUhd() = runBlocking {
        setup(streamBody = """[{"url":"$base/720.mp4","resolution":"720p","translation":"Дубляж [Rus | 4K, SDR]"}]""")
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(stored(), false, {}, links::add))
        assertEquals(720, links.single().quality)
        assertTrue(links.single().name.contains("Дубляж [Rus, SDR]"))
        assertFalse(links.single().name.contains("4K"))
    }
    @Test fun directHlsChecksTheUhdVariantEvenWhenTheMasterListsHdFirst() = runBlocking {
        setup(streamBody = """[{"url":"$base/master.m3u8","resolution":"HD","translation":"Дубляж"}]""")
        val previous = reply
        var uhdStatus = 206
        reply = { req -> when (req.url.encodedPath) {
            "/master.m3u8" -> 200 to "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=1280x720\nhd.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2,RESOLUTION=3840x2160\nuhd.m3u8\n"
            "/hd.m3u8" -> 200 to "#EXTM3U\n#EXTINF:10,\nhd.ts\n"
            "/uhd.m3u8" -> 200 to "#EXTM3U\n#EXTINF:10,\nuhd.ts\n"
            "/hd.ts" -> 206 to "G".repeat(64)
            "/uhd.ts" -> uhdStatus to "G".repeat(64)
            else -> previous(req)
        } }
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(stored(), true, {}, links::add))
        assertEquals(2160, links.single().quality)
        assertEquals(SearchQuality.FourK, provider.badges.quality("$base/tvseries/mentalist-2008"))
        uhdStatus = 403
        links.clear()
        assertTrue(provider.loadLinks(stored(), true, {}, links::add))
        assertTrue(links.single().quality < 2160)
    }
    @Test fun blockedCdnProducesAnErrorBeforePlayer() = runBlocking {
        setup(403); val links = mutableListOf<ExtractorLink>()
        try { provider.loadLinks(stored(), false, {}, links::add); fail("Blocked media") }
        catch (expected: ErrorLoadingException) { assertTrue(expected.message.orEmpty().contains("видеоссылок")) }
        assertTrue(links.isEmpty())
    }
    @Test fun videoDiscoveryUsesLocalTimeWhenTheTimeEndpointIsUnavailable() = runBlocking {
        setup()
        val previous = reply
        reply = { req -> if (req.url.encodedPath == "/getTime") 503 to "" else previous(req) }
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(stored(), true, {}, links::add))
        assertEquals(720, links.single().quality)
    }

    @Test fun backupVideoApiIsUsedWhenTheFastMirrorOmitsTheRequestedRelease() = runBlocking {
        setup()
        val previous = reply
        provider.videoApiOrigins = listOf(base, "$base/backup")
        val selected = """{"data":[{"video_source_type_id":3,"kinopoisk_id":412344,"episode_key":"S01E01","download_link_key":"7179-title"}]}"""
        reply = { req -> when (req.url.encodedPath) {
            "/getVideoSources" -> 200 to encoded(selected.replace("412344", "99999"))
            "/backup/getVideoSources" -> 200 to encoded(selected)
            else -> previous(req)
        } }
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(stored(), true, {}, links::add))
        assertEquals(720, links.single().quality)
        assertTrue(requests.any { it.url.encodedPath == "/backup/getVideoSources" })
    }

    @Test fun backupVideoApiCanReturnStreamsBeforeThePrimaryTimesOut() = runBlocking {
        setup(streamBody = """[{"url":"$base/1080.mp4","resolution":"1080p","translation":"Дубляж"}]""")
        val previous = reply
        provider.videoApiOrigins = listOf(base, "$base/backup")
        provider.sourceBudgetMillis = 4_000
        headerDelay = { request -> if (request.url.encodedPath == "/getVideoSources") 8_000 else 0 }
        reply = { request -> when (request.url.encodedPath) {
            "/backup/getVideoSources" -> 200 to encoded(
                """{"data":[{"video_source_type_id":3,"kinopoisk_id":412344,"episode_key":"S01E01","download_link_key":"7179-title"}]}"""
            )
            "/1080.mp4" -> 206 to "\u0000\u0000\u0000 ftypisom"
            else -> previous(request)
        } }
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(stored(), false, {}, links::add))
        assertEquals(1080, links.single().quality)
        assertTrue(requests.any { it.url.encodedPath == "/backup/getVideoSources" })
    }

    @Test fun slowAlternateSourcesDoNotDiscardVerifiedFullHd() = runBlocking {
        setup(streamBody = """[{"url":"$base/1080.mp4","resolution":"1080p"},{"url":"$base/slow.mp4","resolution":"720p"}]""")
        val previous = reply
        reply = { req ->
            if (req.url.encodedPath in setOf("/1080.mp4","/slow.mp4")) 206 to "\u0000\u0000\u0000 ftypisom"
            else previous(req)
        }
        headerDelay = { req ->
            when {
                req.url.encodedPath == "/slow.mp4" -> 3_000
                req.url.encodedPath == "/getVideoSources" && ZonaTransport.decode(req.url.queryParameter("q")!!,17)
                    .contains("movie_source_types=32&") -> 3_000
                else -> 0
            }
        }
        provider.fullHdOnly = true
        provider.sourceBudgetMillis = 1_200
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(stored(),false,{},links::add))
        assertEquals(listOf(1080),links.map { it.quality })
        assertTrue(requests.any { it.url.encodedPath == "/slow.mp4" })
    }
    @Test fun missingEpisodeOrChangedTitleNeverFallsBackToAnotherVideo() = runBlocking {
        setup()
        try { provider.loadLinks(stored(99), false, {}, {}); fail("Missing episode") } catch (_: ErrorLoadingException) { }
        assertTrue(requests.none { it.url.encodedPath == "/getVideoSources" })
        reply = { 200 to details(kp = 999) }
        try { provider.loadLinks(stored(), false, {}, {}); fail("Wrong title") } catch (_: ErrorLoadingException) { }
        assertTrue(requests.none { it.url.encodedPath == "/getVideoSources" })
    }
    @Test fun otherEpisodeFromServerIsRejected() = runBlocking {
        setup(); val previous = reply
        reply = { req -> if (req.url.encodedPath == "/getVideoSources") {
            200 to encoded("""{"data":[{"video_source_type_id":3,"kinopoisk_id":412344,"episode_key":"S01E02","download_link_key":"7179-title"}]}""")
        } else previous(req) }
        try { provider.loadLinks(stored(), false, {}, {}); fail("Wrong episode") } catch (_: ErrorLoadingException) { }
        assertTrue(requests.none { it.url.encodedPath == "/getStreams/" })
    }
    @Test fun hlsWithFailingSegmentIsRejected() = runBlocking {
        setup(streamBody = """[{"url":"$base/video.m3u8","resolution":"HLS"}]"""); val previous = reply
        reply = { req -> when(req.url.encodedPath) {
            "/video.m3u8" -> 200 to "#EXTM3U\n#EXTINF:5,\nsegment.ts\n"
            "/segment.ts" -> 404 to "Not found"
            else -> previous(req)
        } }
        try { provider.loadLinks(stored(), false, {}, {}); fail("Broken HLS") } catch (_: ErrorLoadingException) { }
        assertTrue(requests.any { it.url.encodedPath == "/segment.ts" })
    }
    @Test fun hlsValidTransportStreamIsAcceptedAndHttp200HtmlIsRejected() = runBlocking {
        setup(streamBody = """[{"url":"$base/video.m3u8","resolution":"HLS"}]"""); val previous = reply
        var segment = "G" + "\u0000".repeat(187)
        reply = { req -> when(req.url.encodedPath) {
            "/video.m3u8" -> 200 to "#EXTM3U\n#EXTINF:5,\nsegment.ts\n"
            "/segment.ts" -> 200 to segment
            else -> previous(req)
        } }
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(stored(), false, {}, links::add)); assertEquals(1,links.size)
        segment = "<html>Access denied by server</html>".repeat(3)
        try { provider.loadLinks(stored(), false, {}, {}); fail("HTML masquerades as video") } catch (_: ErrorLoadingException) { }
    }
    @Test fun publicTransportMatchesIndependentVectorsAndRejectsMalformedResponses() {
        val plain = "Тест &=123"
        val encoded = ZonaTransport.encode(plain, 17, ByteArray(12) { it.toByte() })
        assertEquals("DAABAgMEBQYHCAkKC+G469X2qwC2WWSAeXN5", encoded)
        assertEquals(plain, ZonaTransport.decode(encoded, 17))
        assertEquals("1792297158742.267", ZonaTransport.clientTime(1792297158000, "test-agent"))
        for (bad in listOf("", "a===", "AAAA", "PHA+aHRtbDwvcD4=")) {
            try { ZonaTransport.decode(bad); fail("Malformed envelope") } catch (_: IllegalArgumentException) { }
        }
    }
}
