package ru.kadrograd

import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmixContractTest {
    @Test fun seriesWithAGenericCardUrlOpensItsEpisodes() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val origin = server.url("/").toString().trimEnd('/')
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = when (request.url.encodedPath) {
                        "/" -> "<html></html>"
                        "/123-office.html" -> """
                            <script type="application/ld+json">
                            {"@graph":[{"@type":"WebPage","mainEntity":{"@type":["TVSeries","CreativeWork"]}}]}
                            </script>
                            <article class="fullstory" data-id="123"><h1 class="name">Офис</h1></article>
                        """.trimIndent()
                        "/seria/komedia-ser/123-office.html" ->
                            """<article class="fullstory" data-id="123"><h1 class="name">Офис</h1></article>"""
                        "/124-movie.html" -> """
                            <script type="application/ld+json">{"@type":"Movie","name":"Пример"}</script>
                            <article class="fullstory" data-id="124"><h1 class="name">Пример</h1></article>
                        """.trimIndent()
                        "/api/movies/player-data" -> """{"message":{"translations":{"video":{"Студия 1":"$origin/season1.json","Студия 2":"$origin/season2.json"}}}}"""
                        "/season1.json" -> """[{"title":"1 сезон","folder":[{"id":"1","title":"1 серия","file":"[720p]$origin/episode-720.mp4"}]}]"""
                        "/season2.json" -> """[{"title":"1 сезон","folder":[{"id":"1","title":"1 серия","file":"[1080p]$origin/episode-1080.mp4"},{"id":"2","title":"2 серия","file":"[720p]$origin/episode-two.mp4"}]}]"""
                        else -> return MockResponse.Builder().code(404).build()
                    }
                    return MockResponse.Builder().body(body).build()
                }
            }

            val provider = FilmixProvider(origin)
            val series = provider.load("$origin/123-office.html") as TvSeriesLoadResponse
            assertEquals(listOf(1 to 1, 1 to 2), series.episodes.map { it.season to it.episode })
            val qualities = mutableMapOf<String, Int>()
            assertTrue(provider.loadLinks(series.episodes.first().data, false, {}, { qualities[it.name] = it.quality }))
            assertEquals(setOf(720, 1080), qualities.values.toSet())
            val category = provider.load("$origin/seria/komedia-ser/123-office.html") as TvSeriesLoadResponse
            assertEquals(series.episodes.map { it.data }, category.episodes.map { it.data })
            assertTrue(provider.load("$origin/124-movie.html") is MovieLoadResponse)
        }
    }
}
