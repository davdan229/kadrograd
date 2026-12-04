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

class VostContractTest {
    private lateinit var server: MockWebServer
    private lateinit var provider: VostProvider
    private val requests = java.util.concurrent.CopyOnWriteArrayList<RecordedRequest>()
    private var reply: (RecordedRequest) -> Pair<Int, String> = { 404 to "" }
    private var mp4Fixture: Pair<String, ByteArray>? = null
    @Before fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                mp4Fixture?.takeIf { it.first == request.url.encodedPath }?.let { fixture ->
                    return MockResponse.Builder().code(206).body(okio.Buffer().write(fixture.second)).build()
                }
                val (code, body) = reply(request)
                return MockResponse.Builder().code(code).body(body).build()
            }
        }
        server.start()
        provider = VostProvider(server.url("/").toString().trimEnd('/'))
    }
    @After fun stop() { server.close() }

    @Test fun verifiesResolutionFromTheMediumWhenTheMirrorPathIsWrong() = runBlocking {
        setup("""{"file":"${provider.mainUrl}/sd/101.mp4"}""")
        mp4Fixture = "/sd/101.mp4" to mp4WithVideoDimensions(1280, 720)
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(VostProvider.EpisodeRef(154, "101.mp4").toJson(), false, {}, links::add))
        assertEquals(720, links.single().quality)
        assertTrue(links.single().name.contains("720p"))
    }

    private fun release(type: String = "ТВ", id: Int = 154) = """
        <input name="story"><div class="global_search"></div><div class="shortstory"><div class="shortstoryHead"><h2>
        <a href="/tip/tv/$id-death-note.html">Тетрадь Смерти / Death Note</a></h2></div>
        <div class="shortstoryContent"><img src="/poster.jpg"><p><strong>Год выхода: </strong>2006</p>
        <p><strong>Тип: </strong>$type</p><p><strong>Количество серий: </strong>2 (25 мин.)</p>
        <div id="ratig-layer-$id"><span class="current-rating">84</span></div></div></div>
        <script>var data = {"1 серия":"101","2 серия":"102",};</script>
    """
    private fun setup(frame: String = """{"file":"${provider.mainUrl}/720/101.mp4?token=fresh"}""") {
        reply = { req -> 200 to when {
            req.url.encodedPath == "/frame5.php" -> frame
            req.url.encodedPath.endsWith(".mp4") -> "\u0000\u0000\u0000 ftypisom"
            else -> release()
        } }
    }
    @Test fun catalogApiFallbackPreservesRowsAndReusesTheSamePage() = runBlocking {
        provider.catalogEndpoint = "${provider.mainUrl}/v1/last"
        reply = { req ->
            if (req.url.encodedPath == "/v1/last") 200 to """{"state":{"page":1,"count":25},"data":[
                {"id":154,"title":"Тетрадь Смерти [1-2 из 37]","type":"ТВ","year":"2006","urlImagePreview":"https://cdn.example/a.jpg"},
                {"id":1895,"title":"Форма голоса [1 из 1]","type":"полнометражный фильм","year":"2016"}
            ]}""" else 503 to ""
        }
        val rows = provider.mainPage.map { row -> provider.getMainPage(1, MainPageRequest(row.name,row.data,false)) }
        assertEquals(listOf(2,1,1,1), rows.map { it.items.single().list.size })
        assertTrue(rows.all { it.hasNext })
        assertEquals(TvType.AnimeMovie, rows[1].items.single().list.single().type)
        assertEquals("${provider.mainUrl}/index.php?newsid=1895", rows[1].items.single().list.single().url)
        val apiCalls = requests.filter { it.url.encodedPath == "/v1/last" }
        assertEquals(1, apiCalls.size)
        assertEquals("20", apiCalls.single().url.queryParameter("quantity"))
    }
    @Test fun webSearchPostsCyrillicToMirrorWithoutCallingApi() = runBlocking {
        reply = { 200 to release().replace("Тетрадь Смерти / Death Note", "Тетрадь смерти &amp; мир") }
        val found = provider.search("Тетрадь смерти & мир").single() as AnimeSearchResponse
        assertEquals(2006, found.year)
        assertTrue(found.url.endsWith("/tip/tv/154-death-note.html"))
        assertEquals("POST", requests.single().method)
        assertTrue(requests.single().body!!.utf8().contains("%26"))
        assertTrue(requests.single().body!!.utf8().contains("titleonly=3"))
        assertFalse(requests.single().headers["User-Agent"].orEmpty().contains("Mobile"))
        assertTrue(requests.single().headers["User-Agent"].orEmpty().contains("Windows NT"))
        assertEquals("/index.php", requests.single().url.encodedPath)
    }
    @Test fun officialHomeCardRetainsVerifiedEpisodeIdsWhenBothDetailRoutesFail() = runBlocking {
        provider.catalogEndpoint = "${provider.mainUrl}/v1/last"
        provider.infoEndpoint = "${provider.mainUrl}/v1/info"
        reply = { request -> when (request.url.encodedPath) {
            "/v1/last" -> 200 to """{"state":{"page":1,"count":1},"data":[
                {"id":154,"title":"Каталожный релиз","type":"ТВ","urlImagePreview":"https://cdn.example/poster.jpg","series":"{'1 серия':'101'}"}
            ]}"""
            else -> 503 to ""
        } }
        val item = provider.getMainPage(1, MainPageRequest("Каталог", "all", false)).items.single().list.single()
        val preview = provider.load(item.url) as AnimeLoadResponse
        assertEquals("Каталожный релиз", preview.name)
        assertEquals("https://cdn.example/poster.jpg", preview.posterUrl)
        assertTrue(preview.episodes.getValue(DubStatus.Dubbed).single().data.contains("101.mp4"))
    }
    @Test fun unavailableWebSearchUsesApiAndReturnsPlayableCanonicalIds() = runBlocking {
        provider.searchEndpoint = "${provider.mainUrl}/v1/search"
        reply = { req -> if (req.url.encodedPath == "/v1/search") 200 to """{"data":[
            {"id":1895,"title":"Форма голоса","type":"полнометражный фильм","year":"2016"}
        ]}""" else 503 to "" }
        val found = provider.search("Форма голоса").single()
        assertEquals(TvType.AnimeMovie, found.type)
        assertEquals("${provider.mainUrl}/index.php?newsid=1895", found.url)
        assertTrue(requests.last().body!!.utf8().contains("name="))
    }

    @Test fun apiNotFoundCanRecoverAnAnimeSearchWithAMinorTypo() = runBlocking {
        provider.searchEndpoint = "${provider.mainUrl}/v1/search"
        reply = { req -> when {
            req.url.encodedPath != "/v1/search" -> 503 to ""
            req.body!!.utf8().contains("+") -> 404 to """{"error":"Ничего не найдено"}"""
            else -> 200 to """{"data":[
                {"id":154,"title":"Тетрадь Смерти / Death Note [1-37 из 37]","type":"ТВ","year":"2006"},
                {"id":1874,"title":"Тетрадь Хинако / Hinako Note [1-12 из 12]","type":"ТВ","year":"2017"}
            ]}"""
        } }
        val result = provider.search("Тетрадь смерть").single() as AnimeSearchResponse
        assertEquals(2006, result.year)
        assertTrue(result.url.endsWith("/index.php?newsid=154"))
    }
    @Test fun catalogApiCannotReturnAnotherPageAsSuccessfulPagination() = runBlocking {
        provider.catalogEndpoint = "${provider.mainUrl}/v1/last"
        reply = { req -> if (req.url.encodedPath == "/v1/last") 200 to """{"state":{"page":1,"count":30},"data":[]}""" else 503 to "" }
        try {
            provider.getMainPage(2, MainPageRequest("Каталог", "all", false))
            fail("API returned page 1 instead of page 2")
        } catch (expected: ErrorLoadingException) { assertTrue(expected.message.orEmpty().contains("другую страницу")) }
    }
    @Test fun catalogPaginationUsesMirrorPagesAndCorrectRelativePoster() = runBlocking {
        reply = { 200 to release() + """<a href="/page/3/">3</a>""" }
        val result = provider.getMainPage(2, MainPageRequest("Каталог", "all", false))
        assertTrue(result.hasNext)
        assertEquals("/page/2/", requests.single().url.encodedPath)
        assertEquals("${provider.mainUrl}/poster.jpg", result.items.single().list.single().posterUrl)
    }
    @Test fun filmRowOnlyFollowsPaginationForItsOwnCategory() = runBlocking {
        reply = { 200 to release("полнометражный фильм") + """<a href="/ongoing/page/3/">3</a>""" }
        val result = provider.getMainPage(2, MainPageRequest("Аниме-фильмы", "movies", false))
        assertEquals("/tip/polnometrazhnyy-film/page/2/", requests.single().url.encodedPath)
        assertEquals(TvType.AnimeMovie, result.items.single().list.single().type)
        assertFalse(result.hasNext)
    }
    @Test fun publishedFullHdLinksKeepTheirQualityAndLowerAlternatives() = runBlocking {
        setup("""{"file":"${provider.mainUrl}/720/101.mp4,${provider.mainUrl}/1080/101.mp4"}""")
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(VostProvider.EpisodeRef(154,"101.mp4").toJson(),false,{},links::add))
        assertEquals(listOf(1080,720),links.map { it.quality })
    }
    @Test fun unavailableArticlePathCanBeLoadedByItsVerifiedId() = runBlocking {
        reply = { request ->
            if (request.url.queryParameter("newsid") == "154") 200 to release() else 404 to ""
        }
        val card = provider.load("${provider.mainUrl}/tip/tv/154-old-address.html") as AnimeLoadResponse
        assertEquals(2, card.episodes.getValue(DubStatus.Dubbed).size)
        assertEquals("154", requests.last().url.queryParameter("newsid"))
    }
    @Test fun previewUsesOfficialApiWhenArticlesFailAndKeepsTheEpisodePlayable() = runBlocking {
        provider.infoEndpoint = "${provider.mainUrl}/v1/info"
        reply = { request -> when (request.url.encodedPath) {
            "/v1/info" -> 200 to """{"data":[{"id":999,"title":"Другая карточка"},{"id":154,"title":"Тетрадь Смерти","type":"ТВ","year":"2006","urlImagePreview":"https://cdn.example/poster.jpg","series":"{'1 серия':'101'}"}]}"""
            "/frame5.php" -> 200 to """{"file":"${provider.mainUrl}/720/101.mp4"}"""
            "/720/101.mp4" -> 206 to "\u0000\u0000\u0000 ftypisom"
            else -> 503 to ""
        } }
        val card = provider.load("${provider.mainUrl}/tip/tv/154-death-note.html") as AnimeLoadResponse
        assertEquals("Тетрадь Смерти", card.name)
        assertEquals("https://cdn.example/poster.jpg", card.posterUrl)
        val episode = card.episodes.getValue(DubStatus.Dubbed).single()
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(episode.data, false, {}, links::add))
        assertEquals(720, links.single().quality)
    }
    @Test fun oldApiCardAndEpisodeReferencesUseMirrorAndFreshPlayer() = runBlocking {
        setup()
        val loaded = provider.load("https://api.animevost.org/v1/info?id=154") as AnimeLoadResponse
        assertEquals(Score.from100(84), loaded.score)
        assertEquals(25, loaded.duration)
        assertEquals(2, loaded.episodes.getValue(DubStatus.Dubbed).size)
        val data = loaded.episodes.getValue(DubStatus.Dubbed).first().data
        assertFalse(data.contains("token="))
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(data, false, {}, links::add))
        assertTrue(links.single().url.contains("token=fresh"))
        assertEquals(720, links.single().quality)
        assertTrue(requests.any { it.url.encodedPath.endsWith(".mp4") && it.headers["Range"]?.startsWith("bytes=0-") == true })
        assertFalse(requests.any { it.url.encodedPath.startsWith("/v1/") })
    }
    @Test fun inaccessibleMediaIsNotSentToPlayer() = runBlocking {
        setup()
        val original = reply
        reply = { req -> if (req.url.encodedPath.endsWith(".mp4")) 403 to "Forbidden" else original(req) }
        val links = mutableListOf<ExtractorLink>()
        try { provider.loadLinks(VostProvider.EpisodeRef(154, "101.mp4").toJson(), false, {}, links::add); fail("Blocked CDN") }
        catch (expected: ErrorLoadingException) { assertTrue(expected.message.orEmpty().contains("видеосерверов")) }
        assertTrue(links.isEmpty())
    }

    @Test fun mirrorWithOnlyTheShortProbeCanStillPlay() = runBlocking {
        setup()
        val original = reply
        reply = { request ->
            if (request.url.encodedPath.endsWith(".mp4") && request.headers["Range"] != "bytes=0-31") 416 to ""
            else original(request)
        }
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(VostProvider.EpisodeRef(154, "101.mp4").toJson(), false, {}, links::add))
        assertEquals(720, links.single().quality)
        assertTrue(requests.any { it.headers["Range"] == "bytes=0-31" })
    }
    @Test fun missingEpisodeCannotBecomeAnotherEpisode() = runBlocking {
        setup()
        try { provider.loadLinks(VostProvider.EpisodeRef(154, "999.mp4").toJson(), false, {}, {}); fail("Missing episode") }
        catch (expected: ErrorLoadingException) { assertTrue(requests.none { it.url.encodedPath == "/frame5.php" }) }
    }
    @Test fun movieAndWrongReleaseAreDistinguished() = runBlocking {
        reply = { 200 to release("полнометражный фильм").replace("\"2 серия\":\"102\",", "") }
        assertTrue(provider.load("${provider.mainUrl}/index.php?newsid=154") is MovieLoadResponse)
        reply = { 200 to release(id = 999) }
        try { provider.load("${provider.mainUrl}/index.php?newsid=154"); fail("Wrong release") }
        catch (expected: ErrorLoadingException) { assertTrue(expected.message.orEmpty().contains("не найден")) }
    }
    @Test fun candidatesKeepOnlySelectedEpisodeAndDontInventQualityUrls() {
        val found = provider.candidates("""{"file":"[HD]https://cdn.example/720/101.mp4?a=1 or https://cdn.example/720/101.mp4?a=2"}
            var ad='https://ads.example/999.mp4'; var sd='https://other.example/101.mp4';""", "101")
        assertEquals(listOf("https://cdn.example/720/101.mp4?a=1", "https://other.example/101.mp4"), found)
    }
    @Test fun searchIncludesOldTitlesFromSecondResultPage() = runBlocking {
        reply = { req -> 200 to if (req.body!!.utf8().contains("search_start=2"))
            release(id = 2727).replace("Тетрадь Смерти / Death Note", "Монстр / Monster")
            else release() + """<div class="global_search">найдено 18 ответов</div>""" }
        val result = provider.search("Монстр")
        assertEquals(2, result.size)
        assertTrue(result.first().url.contains("/2727-"))
        assertEquals(2, requests.size)
    }
    @Test fun directCardAndPlaybackUseArticleInsteadOfNumericRedirectAndBrowserHeaders() = runBlocking {
        setup()
        val card = provider.getMainPage(1,MainPageRequest("Каталог","all",false)).items.single().list.single()
        val loaded = provider.load(card.url) as AnimeLoadResponse
        val links = mutableListOf<ExtractorLink>()
        assertTrue(provider.loadLinks(loaded.episodes.getValue(DubStatus.Dubbed).first().data,false,{},links::add))
        assertTrue(requests.none { it.url.encodedPath == "/index.php" })
        assertEquals(2,requests.count { it.url.encodedPath == "/tip/tv/154-death-note.html" })
        assertTrue(requests.first { it.url.encodedPath == "/tip/tv/154-death-note.html" }.headers["User-Agent"].orEmpty().contains("Chrome/"))
        assertTrue(requests.filter { it.url.encodedPath in setOf("/","/tip/tv/154-death-note.html","/frame5.php") }
            .all { it.headers["User-Agent"].orEmpty().contains("Windows NT") })
    }
}
