package ru.kadrograd

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class LadybugContractTest {
    @Test fun russianAndEnglishSearchesOpenTheSameCartoonSeries() = runBlocking {
        val provider = LadybugProvider()
        val canonical = provider.search("Леди Баг и Супер-Кот").single()
        for (query in listOf("леди баг", "мультсериал Леди Баг и Супер-Кот", "Ледибаг и Кот Нуар", "Леди Баг сериал",
            "Miraculous Ladybug", "Ladybug and Cat Noir", "Miraculous: Tales of Ladybug & Cat Noir",
            "Miraculous: Tales of Ladybug and Cat Noir season 7", "Леди Баг и Супер-Кот 2015")) {
            assertEquals(query, canonical.url, provider.search(query).single().url)
        }
        assertTrue(provider.search("Леди Баг и Супер-Кот: Пробуждение силы").isEmpty())
    }

    @Test fun combinesVoicesFromAllPlaylistsAndExcludesTheUpcomingTrailer() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val base = server.url("/").toString().trimEnd('/')
            val mirror = server.url("/").newBuilder().host("127.0.0.1").build().toString().trimEnd('/')
            val episodes = listOf("/ep/s1/e1/" to "Начало", "/ep/s7/e1/" to "Повтор",
                "/ep/s7/e2/" to "Скоро", "/ep/s7/e3/" to "S7E3_Название")
            val catalogRequests = AtomicInteger()
            val publishedPlaylistRequests = AtomicInteger()
            fun reply(text: String) = MockResponse.Builder().body(text).build()
            fun mp4(width: Int, height: Int, length: Int) = MockResponse.Builder().code(206)
                .body(Buffer().write(mp4WithVideoDimensions(width, height, length))).build()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                    "/ep/" -> {
                        catalogRequests.incrementAndGet()
                        if (request.url.host != "127.0.0.1") reply("<html>Temporarily unavailable</html>")
                        else reply(episodes.joinToString("") { (path, title) -> """<a href="$mirror$path"><h2>$title</h2></a>""" })
                    }
                    "/php/get-playlists.php" -> when (request.url.queryParameter("ep")) {
                        "701" -> {
                            publishedPlaylistRequests.incrementAndGet()
                            if (request.url.host != "127.0.0.1")
                                reply("""[{"file":"{TheDoctor Team}$base/1080.mp4;{Юпикс}$base/540.mp4"}]""")
                            else reply("""[{"file":"{TheDoctor team}$base/trailer.mp4;{TheDoctor team}$base/1080.mp4;{Вторая студия}$base/720.mp4",
                                "subtitle":"[Русские]$base/subs.vtt"},{"file":"{TheDoctor Team}$base/master.m3u8","subtitle":null}]""")
                        }
                        "702" -> reply("""[{"file":"{Дубляж}$base/trailer.mp4"}]""")
                        else -> MockResponse(code = 404)
                    }
                    "/ep/playlists/101.txt" -> reply("""[{"file":"{Дисней}$base/1080.mp4;{SDI Media}$base/720.mp4"}]""")
                    "/ep/playlists/601.txt" -> reply("""[{"file":"{ТВ-3}$base/1080.mp4;{ТВ-3 ЦЕНЗУРА}$base/720.mp4"}]""")
                    "/ep/playlists/701.txt" -> reply("""[{"file":"{Юпикс}$base/540.mp4;{Французский}$base/360.mp4"}]""")
                    "/1080.mp4" -> if (request.headers["Referer"] == "$base/ep/s7/e1/") MockResponse(code = 403)
                        else mp4(1920, 1080, 1_325)
                    "/720.mp4" -> mp4(1280, 720, 1_325)
                    "/540.mp4" -> mp4(960, 540, 1_325)
                    "/360.mp4" -> mp4(640, 360, 1_325)
                    "/trailer.mp4" -> mp4(1920, 1080, 43)
                    "/master.m3u8" -> reply("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=854x480\nvariant.tar\n")
                    "/variant.tar" -> reply("#EXTM3U\n#EXTINF:1325.0,\nsegment.tar\n#EXT-X-ENDLIST\n")
                    "/segment.tar" -> reply("G".repeat(64))
                    else -> MockResponse(code = 404)
                }
            }
            val provider = LadybugProvider(base, mirror, playlistArchive = base)
            val search = provider.search("леди баг и супер кот 7 сезон")
            assertEquals(1, search.size)
            assertTrue(provider.search("Рик и Морти").isEmpty())
            val show = provider.load(search.single().url) as TvSeriesLoadResponse
            assertEquals(2, catalogRequests.get())
            assertEquals(listOf(1 to 1, 7 to 1), show.episodes.map { it.season to it.episode })
            assertEquals("$base/ep/s7/e1/", show.episodes.last().data)
            val links = mutableListOf<ExtractorLink>()
            val subtitles = mutableListOf<SubtitleFile>()
            assertTrue(provider.loadLinks(show.episodes.last().data, false, subtitles::add, links::add))
            assertEquals(4, publishedPlaylistRequests.get())
            assertEquals(listOf(1080, 720, 540, 480, 360), links.map { it.quality })
            assertEquals(listOf("TheDoctor Team", "Вторая студия", "Юпикс", "TheDoctor Team", "Французский оригинал"),
                links.map { it.name.substringBefore(" ·") })
            assertEquals(ExtractorLinkType.M3U8, links[3].type)
            assertEquals("Русские", subtitles.single().lang)
            assertEquals(listOf(mirror, mirror, base, mirror, base).map { "$it/ep/s7/e1/" }, links.map { it.referer })
            assertEquals("$mirror/ep/s7/e1/", subtitles.single().headers?.get("Referer"))
            val archiveLinks = mutableListOf<ExtractorLink>()
            assertTrue(provider.loadLinks(show.episodes.first().data, false, {}, archiveLinks::add))
            assertEquals(listOf("Кириллица (Дисней)", "SDI Media"), archiveLinks.map { it.name.substringBefore(" ·") })
            val officialDubs = mutableListOf<ExtractorLink>()
            assertTrue(provider.loadLinks("$base/ep/s6/e1/", false, {}, officialDubs::add))
            assertEquals(listOf("Zone Vision (ТВ-3)", "Zone Vision (ТВ-3, версия с цензурой)"),
                officialDubs.map { it.name.substringBefore(" ·") })
            assertTrue(officialDubs.first().extractorData.orEmpty().contains("\"0\":\"ТВ-3\""))
        }
    }
}
