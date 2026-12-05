package ru.kadrograd

import com.lagradost.cloudstream3.mainPageOf

internal val animeHomePage get() = mainPageOf(
    "all" to CatalogLabels.catalog,
    "movies" to CatalogLabels.movies,
    "series" to CatalogLabels.series,
    "ongoing" to CatalogLabels.ongoing,
)
