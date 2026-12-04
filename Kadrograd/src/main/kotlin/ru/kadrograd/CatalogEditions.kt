package ru.kadrograd

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.getMalId
import com.lagradost.cloudstream3.LoadResponse.Companion.readIdFromString
import com.lagradost.cloudstream3.SimklSyncServices
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson

internal data class CatalogEdition(
    val season: Int,
    val year: Int,
    val episodes: Int,
    val malId: Int,
    val libriaId: Int,
    val vostId: Int,
)

internal data class CatalogSeries(
    val kpId: Int,
    val title: String,
    val zonaPath: String,
    val editions: List<CatalogEdition>,
) {
    val key = "kp-$kpId"

    fun paths(): List<CatalogPath> = listOf(CatalogPath("zona", zonaPath)) + editions.flatMap {
        listOf(CatalogPath("libria", "/api/v1/anime/releases/${it.libriaId}"),
            CatalogPath("vost", "/index.php?newsid=${it.vostId}"))
    }

    fun episodesFor(path: CatalogPath, response: LoadResponse): List<Episode> {
        if (response.type != TvType.Anime) return emptyList()
        if (path.source == "zona" && path.path == zonaPath && response is TvSeriesLoadResponse) {
            return response.episodes.filter { episode ->
                val ref = tryParseJson<ZonaProvider.PlaybackRef>(episode.data) ?: return@filter false
                ref.kpId == kpId && ref.season == episode.season && ref.episode == episode.episode &&
                    (episode.season ?: 0) > 0 && (episode.episode ?: 0) > 0
            }
        }
        if (response !is AnimeLoadResponse) return emptyList()
        val edition = editions.firstOrNull {
            when (path.source) {
                "libria" -> path.path == "/api/v1/anime/releases/${it.libriaId}"
                "vost" -> path.path == "/index.php?newsid=${it.vostId}"
                else -> false
            }
        } ?: return emptyList()
        if (response.year != edition.year) return emptyList()
        if (path.source == "libria") {
            val mal = response.getMalId()
            val id = mal?.toIntOrNull() ?: readIdFromString(mal)[SimklSyncServices.Mal]?.toIntOrNull()
            if (id != edition.malId) return emptyList()
        }
        val episodes = response.episodes.values.flatten().distinctBy { it.data }
        if (episodes.mapNotNull { it.episode }.sorted() != (1..edition.episodes).toList()) return emptyList()
        return episodes.map { it.copy(season = edition.season) }
    }
}

internal data class CatalogPath(val source: String, val path: String)

internal object CatalogEditions {
    // Each season has its own published release IDs. A matching title alone cannot join two editions.
    private val series = listOf(
        CatalogSeries(707090, "Психопаспорт", "/tvseries/psihopasport", listOf(
            CatalogEdition(1, 2012, 22, 13601, 9527, 238),
            CatalogEdition(2, 2014, 11, 23281, 418, 1013),
            CatalogEdition(3, 2019, 8, 39491, 8506, 2351),
        )),
    )
    private val byKey = series.associateBy { it.key }
    private val byPath = series.flatMap { entry -> entry.paths().map { it to entry } }.toMap()
    private val vostArticle = Regex("""/(?:[A-Za-z0-9_-]+/)*(\d+)-[^/?#]+\.html""")

    fun byKey(key: String) = byKey[key]

    fun byPath(path: CatalogPath): CatalogSeries? {
        val id = vostArticle.matchEntire(path.path)?.groupValues?.get(1)
        val normalized = if (path.source == "vost" && id != null) path.copy(path = "/index.php?newsid=$id") else path
        return byPath[normalized]
    }
}
