package ru.kadrograd

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** CloudStream owns the app language. Catalog labels are read when a row is built. */
internal object CatalogLabels {
    @Volatile private var application: Context? = null

    fun bind(context: Context) {
        application = context.applicationContext ?: context
    }

    private val isRussian get() = application == null || Locale.getDefault().language == "ru"

    fun custom(russian: String, english: String) = if (isRussian) russian else english

    @Suppress("DEPRECATION", "DiscouragedApi")
    fun host(key: String, russian: String, english: String): String {
        val context = application ?: return russian
        val locale = Locale.getDefault()
        val config = context.resources.configuration
        val resources = if (config.locale == locale) context.resources else
            context.createConfigurationContext(Configuration(config).apply { setLocale(locale) }).resources
        val id = resources.getIdentifier(key, "string", context.packageName).takeIf { it != 0 }
            ?: resources.getIdentifier(key, "string", "com.lagradost.cloudstream3")
        if (id == 0) return custom(russian, english)
        return resources.getString(id)
    }

    val catalog get() = if (isRussian) "Каталог" else host("all", "Все", "All")
    val movies get() = host("movies", "Фильмы", "Movies")
    val series get() = host("tv_series", "Сериалы", "TV Series")
    val cartoons get() = host("cartoons", "Мультфильмы", "Cartoons")
    val anime get() = host("anime", "Аниме", "Anime")
    val ongoing get() = if (isRussian) "Сейчас выходят" else host("status_ongoing", "Выходит", "Ongoing")
    val episode get() = host("episode", "Серия", "Episode")
    val animatedSeries get() = if (isRussian) "Мультсериалы" else "$cartoons · $series"
    val animeSeries get() = if (isRussian) "Аниме-сериалы" else "$anime · $series"
    val animeMovies get() = if (isRussian) "Аниме-фильмы" else "$anime · $movies"
    val uhdMovies get() = if (isRussian) "Фильмы в 4K" else "$movies · 4K"
}
