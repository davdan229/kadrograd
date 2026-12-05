package ru.kadrograd

import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson

internal data class CatalogFilm(
    val kpId: Int,
    val title: String,
    val year: Int,
    val zona: CatalogPath,
    val mosfilm: CatalogPath,
    val rutubeId: String,
) {
    val key get() = "kp-$kpId"
    val paths get() = listOf(zona, mosfilm)

    fun matches(path: CatalogPath, response: MovieLoadResponse): Boolean {
        if (response.type != TvType.Movie || response.year != year ||
            TitleSearch.normalize(response.name) != TitleSearch.normalize(title)) return false
        return when (path) {
            zona -> tryParseJson<ZonaProvider.PlaybackRef>(response.dataUrl)?.kpId == kpId
            mosfilm -> tryParseJson<MosfilmProvider.Playback>(response.dataUrl)?.id == rutubeId
            else -> false
        }
    }
}

internal object CatalogFilms {
    // The title, year and runtime match each paired release.
    private val films = listOf(
        CatalogFilm(4456630, "Владивосток", 2021, CatalogPath("zona", "/movies/vladivostok-2021"),
            CatalogPath("mosfilm", "/cinema/films/vladivostok/"), "6dd052a50f9a9d219092ef75f05f6607"),
        CatalogFilm(5101673, "Хитровка. Знак четырёх", 2023, CatalogPath("zona", "/movies/hitrovka-znak-chetyreh"),
            CatalogPath("mosfilm", "/cinema/films/khitrovka-znak-chetyryekh/"), "e4815c220252ceac0ea9c0460b8cf5bc"),
        CatalogFilm(447688, "Палата №6", 2009, CatalogPath("zona", "/movies/palata-6-2009"),
            CatalogPath("mosfilm", "/cinema/films/palata-6/"), "48be756b83375cacdb5a9b6bb81b0e89"),
        CatalogFilm(79928, "Всадник по имени Смерть", 2004, CatalogPath("zona", "/movies/vsadnik-po-imeni-smert"),
            CatalogPath("mosfilm", "/cinema/films/vsadnik-po-imeni-smert/"), "5c68e7af4a9ffb61b2dc99548fdae625"),
    )
    private val byKey = films.associateBy { it.key }
    private val byPath = films.flatMap { film -> film.paths.map { it to film } }.toMap()

    fun byKey(key: String) = byKey[key]
    fun byPath(path: CatalogPath) = byPath[path]
}
