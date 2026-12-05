package ru.kadrograd

import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.*
import org.junit.Test

class MosfilmProviderTest {
    @Test fun keepsThePublishedOrderOfPartsAndRejectsAMismatchedPart() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val base = server.url("/").toString().trimEnd('/')
            val edition = MosfilmProvider.editions.entries.single { it.value.size == 4 }
            val page = base + edition.key
            val html = edition.value.reversed().joinToString(
                prefix = """<h1 class="lead-movie__title">Анна Каренина</h1>""", separator = "",
            ) { """<div class="modal-video-player__tab" data-tab-src="$base/play/embed/$it/">RUTUBE</div>""" }
            server.enqueue(MockResponse.Builder().body(html).build())
            server.enqueue(MockResponse.Builder().body(html).build())
            val source = MosfilmProvider(base, base)
            val card = source.load(page) as TvSeriesLoadResponse
            assertEquals(listOf(1, 2, 3, 4), card.episodes.map { it.episode })
            assertEquals(edition.value, card.episodes.map { tryParseJson<MosfilmProvider.Playback>(it.data)?.id })
            val forged = card.episodes.first().data.replace(edition.value.first(), edition.value.last())
            assertTrue(runCatching { source.loadLinks(forged, false, {}, {}) }.exceptionOrNull() is ErrorLoadingException)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun verifiesFullFilmAndFiltersUnauthorizedOrTruncatedSources() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val base = server.url("/").toString().trimEnd('/')
            val id = "6dd052a50f9a9d219092ef75f05f6607"
            val path = "/cinema/films/vladivostok/"
            val movie = "$base$path"
            var allowed = true
            fun reply(text: String) = MockResponse.Builder().body(text).build()
            val variants = """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=3840x2160
                unavailable.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=1920x1080
                full.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=200000,RESOLUTION=1280x720
                sample.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=100000,RESOLUTION=854x480
                encrypted.m3u8
            """.trimIndent()
            fun stream(duration: Int, extra: String = "") = "#EXTM3U\n$extra#EXTINF:$duration,\nsegment.ts\n#EXT-X-ENDLIST"
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                    "/cinema/films/" -> reply("""<a class="catalog-list__card" href="$path">
                        <div class="card-shiny__title">Владивосток</div></a>""")
                    path -> reply("""<h1 class="lead-movie__title">Владивосток</h1>
                        <div class="lead-movie__item"><span class="lead-movie__item-title">Дата выхода:</span>
                        <span class="lead-movie__item-value">2021</span></div>
                        <div class="modal-video-player__tab" data-tab-src="$base/play/embed/$id/">RuTube</div>""")
                    "/api/play/options/$id/" -> reply("""{"acl_access":{"allowed":$allowed},"author":{"id":25963146},
                        "effective_video":"$id","has_video":true,"duration":600000,"video_balancer":{"m3u8":"$base/master.m3u8"}}""")
                    "/master.m3u8" -> reply(variants)
                    "/full.m3u8" -> reply(stream(600))
                    "/sample.m3u8" -> reply(stream(42))
                    "/encrypted.m3u8" -> reply(stream(600, "#EXT-X-KEY:METHOD=AES-128,URI=\"secret\"\n"))
                    "/segment.ts" -> reply("G".repeat(64))
                    else -> MockResponse(code = 404)
                }
            }
            val source = MosfilmProvider(base, base)
            assertEquals(movie, source.search("Владивосток").single().url)
            val card = source.load(movie) as MovieLoadResponse
            assertEquals(2021, card.year)
            val links = mutableListOf<ExtractorLink>()
            assertTrue(source.loadLinks(card.dataUrl, false, {}, links::add))
            assertEquals(listOf(1080), links.map { it.quality })
            assertEquals("$base/full.m3u8", links.single().url)
            allowed = false
            links.clear()
            assertTrue(runCatching { source.loadLinks(card.dataUrl, false, {}, links::add) }.exceptionOrNull() is ErrorLoadingException)
            assertTrue(links.isEmpty())
        }
    }
}
