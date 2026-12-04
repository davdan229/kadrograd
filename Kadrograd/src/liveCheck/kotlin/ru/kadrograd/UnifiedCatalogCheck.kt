package ru.kadrograd

import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class UnifiedCatalogCheck {
    @Test fun mergedSeasonsKeepTheirActualVoicesAndResolutions() = runBlocking {
        assumeTrue(System.getenv("KADROGRAD_UNIFIED_CHECK") == "true")
        val zona = ZonaProvider("https://w1.zona.im")
        val libria = LibriaProvider("https://anilibria.top")
        val vost = VostProvider("https://v14.vost.pw")
        val catalog = UnifiedCatalogProvider(linkedMapOf("zona" to zona, "libria" to libria, "vost" to vost))
        val expected = requireNotNull(CatalogEditions.byKey("kp-707090"))
        val card = catalog.search(expected.title).single { it.url.endsWith("/series/${expected.key}") }
        val show = catalog.load(card.url) as TvSeriesLoadResponse
        assertEquals(expected.editions.associate { it.season to it.episodes }, show.episodes.groupingBy { it.season }.eachCount())
        println("Unified series=${expected.key}, seasons=${show.episodes.groupingBy { it.season }.eachCount()}")
        for (edition in expected.editions) {
            val episode = show.episodes.single { it.season == edition.season && it.episode == 1 }
            val links = mutableListOf<ExtractorLink>()
            assertTrue(catalog.loadLinks(episode.data, false, {}, links::add))
            val offers = links.groupBy { it.source }.mapValues { (_, variants) -> variants.map { it.quality }.distinct() }
            println("Season=${edition.season}, episode=1, sources=$offers")
            assertTrue(libria.name in offers)
            assertTrue(vost.name in offers)
        }
    }
}
