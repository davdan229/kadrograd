package com.lagradost.cloudstream3

import android.app.Instrumentation
import android.graphics.ImageFormat
import android.media.ImageReader
import android.view.View
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onData
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.platform.app.InstrumentationRegistry
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.plugins.RepositoryManager
import com.lagradost.cloudstream3.plugins.BundledSources
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.ui.search.SearchViewModel
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.instanceOf
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class KadrogradHomeTest {
    @Test fun sourcePickerListsAllBundledSourcesAndKeepsLaterFilterChanges() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences("rebuild_preference", 0).edit().putString("HAS_DONE_SETUP", "true").commit()
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putInt("app_layout_key", 0).putBoolean("auto_update_plugins", false).commit()
        val settings = context.getSharedPreferences("kadrograd_client", 0)
        val previousTypes = DataStoreHelper.homePreference
        DataStoreHelper.homePreference = listOf(TvType.Movie, TvType.TvSeries)
        settings.edit().remove("home_types_migrated").commit()
        try {
            BundledSources.migrateHomeTypes(context)
            assertTrue(DataStoreHelper.homePreference.contains(TvType.Anime))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: HomeViewModel
                scenario.onActivity { activity ->
                    model = ViewModelProvider(activity)[HomeViewModel::class.java]
                    val navHost = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
                    if (navHost.navController.currentDestination?.id != R.id.navigation_home) {
                        navHost.navController.navigate(R.id.navigation_home)
                    }
                }
                withTimeout(60_000) {
                    while (getApiFromNameNull("Кадроград · AnimeVost") == null) delay(100)
                }
                lateinit var search: SearchViewModel
                scenario.onActivity { search = ViewModelProvider(it)[SearchViewModel::class.java] }
                search.reloadRepos()
                val seriesUrl = "https://ledybag.website/ep/"
                for (title in listOf("леди баг", "Miraculous: Tales of Ladybug & Cat Noir")) {
                    search.searchAndCancel(title, setOf("Кадроград · Zona"))
                    withTimeout(20_000) {
                        while (true) {
                            var found = false
                            scenario.onActivity {
                                val result = search.searchResponse.value
                                val card = (result as? Resource.Success)?.value?.list
                                    ?.singleOrNull { it.url == seriesUrl }
                                found = card?.let {
                                    it.type == TvType.Cartoon && it.apiName == "Кадроград · Леди Баг"
                                } ?: false
                            }
                            if (found) break
                            delay(100)
                        }
                    }
                }
                for (name in listOf("Кадроград · AnimeVost", "Кадроград · AniLibria", "Кадроград · Zona")) {
                    onView(allOf(withId(R.id.home_api_fab), isDisplayed())).perform(click())
                    onData(allOf(instanceOf(String::class.java), containsString(name)))
                        .inRoot(isDialog()).inAdapterView(withId(R.id.listview1)).perform(click())
                    withTimeout(10_000) {
                        while (true) {
                            var selected = false
                            scenario.onActivity { selected = model.apiName.value == name }
                            if (selected) break
                            delay(100)
                        }
                    }
                }
                scenario.onActivity { activity ->
                    val original = java.util.Locale.getDefault().toLanguageTag()
                    try {
                        for (name in listOf("Кадроград · AnimeVost", "Кадроград · AniLibria", "Кадроград · Zona")) {
                            val source = checkNotNull(getApiFromNameNull(name))
                            val sections = source.mainPage.map { it.data }
                            for (language in listOf("fr", "en", "ru")) {
                                CommonActivity.setLocale(activity, language)
                                assertEquals(activity.getString(R.string.movies),
                                    source.mainPage.single { it.data == "movies" }.name)
                                assertEquals(sections, source.mainPage.map { it.data })
                                assertEquals(name, source.name)
                            }
                        }
                    } finally {
                        CommonActivity.setLocale(activity, original)
                    }
                }
                DataStoreHelper.homePreference = listOf(TvType.Movie)
                BundledSources.migrateHomeTypes(context)
                assertEquals(listOf(TvType.Movie), DataStoreHelper.homePreference)
            }
        } finally { DataStoreHelper.homePreference = previousTypes }
    }

    @Test fun allBundledSourcesHaveAVisibleHeroAndPlayButton() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        context.getSharedPreferences("rebuild_preference", 0).edit()
            .putString("HAS_DONE_SETUP", "true")
            .putString("0/home_api_used", "\"Кадроград · AnimeVost\"").commit()
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putInt("app_layout_key", 0).putBoolean("auto_update_plugins", false).commit()
        val directory = File(context.getExternalFilesDir(null), "android-checks").apply { mkdirs() }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: HomeViewModel
            scenario.onActivity { model = ViewModelProvider(it)[HomeViewModel::class.java] }
            withTimeout(60_000) {
                while (getApiFromNameNull("Кадроград · AnimeVost") == null) delay(250)
            }
            val repo = "https://raw.githubusercontent.com/davdan229/kadrograd/main/repo.json"
            withTimeout(10_000) {
                while (RepositoryManager.getRepositories().none { it.url == repo }) delay(100)
            }
            val plugin = PluginManager.getPluginsOnline().single { it.internalName == "Kadrograd" }
            assertEquals(PluginManager.getPluginPath(context, "Kadrograd", repo).absolutePath, plugin.filePath)
            assertTrue(File(plugin.filePath).isFile)
            assertTrue(getApiFromNameNull("Кадроград · Zona")!!.hasDownloadSupport)
            scenario.onActivity { activity ->
                val navHost = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
                if (navHost.navController.currentDestination?.id != R.id.navigation_home) {
                    navHost.navController.navigate(R.id.navigation_home)
                }
            }
            val failures = mutableListOf<String>()
            for ((key, name) in listOf("vost" to "Кадроград · AnimeVost", "libria" to "Кадроград · AniLibria", "zona" to "Кадроград · Zona")) {
                model.loadAndCancel(name, forceReload = true, fromUI = true)
                val ready = withTimeoutOrNull(65_000) {
                    while (true) {
                        var ready = false
                        scenario.onActivity {
                            val preview = model.preview.value
                            ready = model.apiName.value == name && preview is Resource.Success &&
                                preview.value.second.isNotEmpty() && preview.value.second.all { it.apiName == name }
                        }
                        if (ready) break
                        delay(500)
                    }
                    true
                }
                if (ready != true) {
                    failures.add("$name: no preview; page=${model.page.value?.javaClass?.simpleName}, preview=${model.preview.value?.javaClass?.simpleName}")
                } else {
                    delay(3_000)
                    scenario.onActivity { activity ->
                        val pager = activity.findViewById<View>(R.id.home_preview_viewpager)
                        val play = activity.findViewById<View>(R.id.home_preview_play)
                        if (pager == null || !pager.isShown || pager.height <= 0) failures.add("$name: hero missing")
                        if (play == null || !play.isShown) failures.add("$name: play button missing")
                    }
                }
                instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
                    File(directory, "home-$key.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                }
            }
            try {
                renderZonaUhd(instrumentation)
            } catch (failure: Exception) {
                failures.add("Zona UHD playback: ${failure.message}")
            }
            assertTrue(failures.joinToString("\n"), failures.isEmpty())
        }
    }

    private suspend fun renderZonaUhd(instrumentation: Instrumentation) {
        val api = requireNotNull(getApiFromNameNull("Кадроград · Zona"))
        val shelf = requireNotNull(api.getMainPage(1, MainPageRequest("Фильмы в 4K", "verified-4k", false)))
        val card = shelf.items.flatMap { it.list }.single { it.url.endsWith("/movies/slezy-stali") }
        check(card.quality == SearchQuality.FourK) { "Card has no verified 4K badge" }
        val movie = api.load(card.url) as MovieLoadResponse
        val links = mutableListOf<ExtractorLink>()
        api.loadLinks(movie.dataUrl, false, {}, links::add)
        val link = links.first { it.quality == 2160 && it.name.startsWith("Blender Foundation") }
        val transferred = AtomicLong()
        val transfer = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, spec: DataSpec, network: Boolean) {
                android.util.Log.i("KadrogradUhdTest", "Opening ${spec.uri.host} at ${spec.position}, length=${spec.length}")
            }
            override fun onTransferStart(source: DataSource, spec: DataSpec, network: Boolean) {
                android.util.Log.i("KadrogradUhdTest", "Started at ${spec.position}, length=${spec.length}")
            }
            override fun onBytesTransferred(source: DataSource, spec: DataSpec, network: Boolean, count: Int) {
                val total = transferred.addAndGet(count.toLong())
                if (total / 1_048_576 != (total - count) / 1_048_576) {
                    android.util.Log.i("KadrogradUhdTest", "Received $total bytes")
                }
            }
            override fun onTransferEnd(source: DataSource, spec: DataSpec, network: Boolean) {
                android.util.Log.i("KadrogradUhdTest", "Closed at ${spec.position}, received=${transferred.get()}")
            }
        }
        val interceptor = requireNotNull(api.getVideoInterceptor(link))
        val http = app.baseClient.newBuilder()
            .addInterceptor(interceptor)
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                chain.proceed(request).also { response ->
                    val wanted = request.header("Range") ?: "full"
                    val returned = response.header("Content-Range") ?: "none"
                    val size = response.header("Content-Length") ?: "unknown"
                    android.util.Log.i("KadrogradUhdTest", "HTTP ${response.code}, range=$wanted, returned=$returned, bytes=$size")
                }
            }
            .build()
        val source = ProgressiveMediaSource.Factory(
            OkHttpDataSource.Factory(http).setUserAgent(link.headers["User-Agent"])
                .setDefaultRequestProperties(link.headers).setTransferListener(transfer)
        ).createMediaSource(MediaItem.fromUri(link.url))
        val firstFrame = CompletableDeferred<VideoSize>()
        val reader = ImageReader.newInstance(3840, 1714, ImageFormat.PRIVATE, 2)
        var player: ExoPlayer? = null
        try {
            instrumentation.runOnMainSync {
                val active = ExoPlayer.Builder(instrumentation.targetContext).build()
                player = active
                active.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        android.util.Log.i("KadrogradUhdTest", "Playback state=$playbackState, buffered=${active.bufferedPosition}, received=${transferred.get()}")
                    }
                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        android.util.Log.i("KadrogradUhdTest", "Video size=${videoSize.width}x${videoSize.height}")
                    }
                    override fun onRenderedFirstFrame() {
                        firstFrame.complete(active.videoSize)
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        firstFrame.completeExceptionally(error)
                    }
                })
                active.setVideoSurface(reader.surface)
                active.setMediaSource(source)
                active.prepare()
                active.play()
            }
            val size = withTimeout(35_000) { firstFrame.await() }
            check(size.width == 3840 && size.height == 1714) { "Expected 3840×1714, got ${size.width}×${size.height}" }
            android.util.Log.i("KadrogradUhdTest", "First frame rendered at ${size.width}×${size.height}")
        } finally {
            instrumentation.runOnMainSync { player?.release() }
            reader.close()
        }
    }
}
