package com.lagradost.cloudstream3

import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.downloader.AdaptiveTransferCache
import com.lagradost.cloudstream3.utils.downloader.DownloadChoices
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** Opt-in full transfer, kept separate from deterministic fixture checks. */
class LiveDownloadTest {
    @Test fun fullSelectedMovieDownloadsAndSeeksLocally() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val query = arguments.getString("movieQuery").orEmpty()
        val movieUrl = arguments.getString("movieUrl")?.takeIf(String::isNotBlank)
        val sourceName = arguments.getString("sourceName").orEmpty().ifBlank { "Кадроград · Zona" }
        val seasonNumber = arguments.getString("seasonNumber")?.toIntOrNull()
        val episodeNumber = arguments.getString("episodeNumber")?.toIntOrNull()
        val movieYear = arguments.getString("movieYear")?.toIntOrNull()
        val movieVoice = arguments.getString("movieVoice")?.takeIf(String::isNotBlank)
        val expectedHeight = arguments.getString("expectedHeight")?.toIntOrNull()
        val expectedDuration = arguments.getString("expectedDurationSeconds")?.takeIf(String::isNotBlank)?.toLong()
        val expectedAudioTracks = arguments.getString("expectedAudioTracks")?.toIntOrNull() ?: 1
        val keepOnFailure = arguments.getString("keepOnFailure") == "true"
        require(query.isNotBlank()) { "movieQuery is required for the opt-in live transfer" }
        require(expectedDuration == null || expectedDuration in 1L..86_400L) { "Invalid expected duration" }
        require(expectedAudioTracks in 1..16) { "Invalid expected number of audio tracks" }
        val directory = File(context.getExternalFilesDir(null), "live-download-${System.nanoTime()}").apply { mkdirs() }
        val id = -75184910
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val pathKey = context.getString(R.string.download_path_key)
        val previousPath = preferences.getString(pathKey, null)
        val extensionSettings = context.getSharedPreferences("kadrograd_settings_v1", 0)
        val previousCatalog = extensionSettings.getBoolean("unified_catalog", false)
            .takeIf { extensionSettings.contains("unified_catalog") }
        preferences.edit().putString(pathKey, directory.absolutePath).commit()
        var previousClient: okhttp3.OkHttpClient? = null
        var verified = false
        try {
            if (sourceName == "Кадроград") extensionSettings.edit().putBoolean("unified_catalog", true).commit()
            context.getSharedPreferences("rebuild_preference", 0).edit().putString("HAS_DONE_SETUP", "true").commit()
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putInt("app_layout_key", 0).putBoolean("auto_update_plugins", false).commit()
            ActivityScenario.launch(MainActivity::class.java).use {
                withTimeout(60_000) {
                    while (getApiFromNameNull(sourceName) == null) delay(100)
                }
                val provider = checkNotNull(getApiFromNameNull(sourceName))
                val baseClient = app.baseClient
                previousClient = baseClient
                app.baseClient = baseClient.newBuilder().addInterceptor { chain ->
                    val host = chain.request().url.host
                    try {
                        chain.proceed(chain.request()).also { response ->
                            android.util.Log.i("KadrogradDownloadTest", "Source HTTP $host ${response.code}")
                        }
                    } catch (error: java.io.IOException) {
                        android.util.Log.w("KadrogradDownloadTest", "Source HTTP $host ${error.javaClass.simpleName}")
                        throw error
                    }
                }.build()
                assertTrue(provider.hasDownloadSupport)
                val title = checkNotNull(if (movieUrl != null) {
                    provider.load(movieUrl)
                } else {
                    provider.search(query).orEmpty().asSequence().filter { it.name.equals(query, true) }
                        .firstNotNullOfOrNull { match ->
                            provider.load(match.url)?.takeIf { movieYear == null || it.year == movieYear }
                        }
                }) { "Exact movie not found" }
                assertTrue("Unexpected title: ${title.name}", title.name.equals(query, true))
                movieYear?.let { assertEquals("Unexpected catalog year", it, title.year) }
                val episodes = when (title) {
                    is MovieLoadResponse -> emptyList()
                    is AnimeLoadResponse -> title.episodes.values.flatten()
                    is TvSeriesLoadResponse -> title.episodes
                    else -> error("Unsupported title")
                }
                val selectedEpisode = if (title is MovieLoadResponse) null else episodes.single {
                    it.episode == episodeNumber && (seasonNumber == null || it.season == seasonNumber)
                }
                val data = (title as? MovieLoadResponse)?.dataUrl ?: checkNotNull(selectedEpisode).data
                val links = mutableListOf<ExtractorLink>()
                provider.loadLinks(data, false, {}, links::add)
                val choices = DownloadChoices.select(links)
                android.util.Log.i("KadrogradDownloadTest", "Available choices: ${choices.map { Triple(it.quality, it.type, it.name) }}")
                val height = arguments.getString("movieQuality")?.toIntOrNull() ?: 1080
                val format = when (arguments.getString("movieFormat")) {
                    "dash" -> ExtractorLinkType.DASH
                    "hls" -> ExtractorLinkType.M3U8
                    "mp4" -> ExtractorLinkType.VIDEO
                    else -> null
                }
                val selected = choices.firstOrNull {
                    it.quality == height && (if (format == null) it.type in setOf(ExtractorLinkType.DASH, ExtractorLinkType.M3U8) else it.type == format) &&
                        (movieVoice == null || DownloadChoices.batchChoice(it)?.voice.equals(movieVoice, ignoreCase = true))
                }
                    ?: error("No selected stream at $height; available=${choices.map { it.quality to it.type }}")
                android.util.Log.i("KadrogradDownloadTest", "Selected exact stream: ${selected.name}")
                val episode = DownloadObjects.DownloadEpisodeMetadata(id, id, "Full transfer", provider.name,
                    null, null, selectedEpisode?.season, selectedEpisode?.episode, title.type)
                val downloaded = withTimeout(15 * 60_000L) {
                    VideoDownloadManager.downloadSingleEpisode(context, null, "", episode, selected, { _, _ -> })
                }
                assertTrue("Transfer did not finish", downloaded.success)
                val saved = checkNotNull(VideoDownloadManager.getDownloadFileInfo(context, id))
                assertEquals(saved.fileLength, saved.totalBytes)
                assertTrue(saved.fileLength > 10_000_000)
                assertTrue(saved.path.scheme in setOf("content", "file"))
                android.util.Log.i("KadrogradDownloadTest", "Saved media bytes=${saved.fileLength}")
                var player: ExoPlayer? = null
                val reader = ImageReader.newInstance(1920, 1080, ImageFormat.PRIVATE, 3)
                val rendered = CompletableDeferred<Unit>()
                val frameTimestampUs = AtomicLong(-1)
                try {
                    instrumentation.runOnMainSync {
                        reader.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(Looper.getMainLooper()))
                        val localMedia = DefaultMediaSourceFactory(DefaultDataSource.Factory(context) { FileDataSource() })
                        player = ExoPlayer.Builder(context).setMediaSourceFactory(localMedia).build().apply {
                            addListener(object : Player.Listener {
                                override fun onRenderedFirstFrame() { rendered.complete(Unit) }
                                override fun onPlayerError(error: PlaybackException) { rendered.completeExceptionally(error) }
                            })
                            setVideoFrameMetadataListener { timestampUs, _, _, _ -> frameTimestampUs.set(timestampUs) }
                            setVideoSurface(reader.surface)
                            setMediaItem(MediaItem.fromUri(saved.path))
                            prepare()
                            play()
                        }
                    }
                    withTimeout(30_000) { rendered.await() }
                    instrumentation.runOnMainSync {
                        val exo = checkNotNull(player)
                        exo.pause()
                        android.util.Log.i("KadrogradDownloadTest",
                            "Saved media durationMs=${exo.duration}, catalogMinutes=${title.duration}, expectedSeconds=$expectedDuration")
                        if (expectedDuration != null) {
                            assertEquals("Unexpected saved duration", expectedDuration.toDouble(),
                                exo.duration / 1_000.0, 5.0)
                        } else {
                            assertTrue(exo.duration > (if (selectedEpisode == null) 60 else 15) * 60_000L)
                            title.duration?.takeIf { it > 0 }?.let { minutes ->
                                assertTrue("Saved duration ${exo.duration} ms is shorter than catalog duration $minutes min",
                                    exo.duration >= (minutes - 3).coerceAtLeast(1) * 60_000L)
                            }
                        }
                        val video = checkNotNull(exo.videoFormat) { "CloudStream could not read the saved video format" }
                        val audioTracks = exo.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                        assertEquals(expectedAudioTracks, audioTracks.sumOf { it.length })
                        assertTrue("The saved audio track is not selected", audioTracks.any { it.isSelected })
                        if (expectedHeight != null) assertEquals(expectedHeight, video.height)
                        Regex("""(\d+)×(\d+)""").find(selected.name)?.destructured?.let { (width, height) ->
                            assertEquals(width.toInt(), video.width)
                            assertEquals(height.toInt(), video.height)
                        }
                        android.util.Log.i("KadrogradDownloadTest", "Completed full media: ${saved.fileLength} bytes, durationMs=${exo.duration}, resolution=${video.width}x${video.height}")
                        assertTrue(exo.isCurrentMediaItemSeekable)
                        exo.seekTo((exo.duration - 10_000).coerceAtLeast(0))
                        exo.play()
                    }
                    withTimeout(20_000) {
                        while (true) {
                            var ready = false
                            instrumentation.runOnMainSync {
                                player?.playerError?.let { throw AssertionError("Saved movie seek failed", it) }
                                val exo = checkNotNull(player)
                                ready = exo.playbackState == Player.STATE_READY && exo.currentPosition >= exo.duration - 15_000 &&
                                    frameTimestampUs.get() >= (exo.duration - 15_000) * 1_000
                            }
                            if (ready) break
                            delay(100)
                        }
                    }
                } finally {
                    instrumentation.runOnMainSync { player?.release() }
                    reader.close()
                }
                verified = true
            }
        } finally {
            previousClient?.let { app.baseClient = it }
            CloudStreamApp.removeKey(VideoDownloadManager.KEY_DOWNLOAD_INFO, id.toString())
            AdaptiveTransferCache.discard(context, id)
            preferences.edit().apply { if (previousPath == null) remove(pathKey) else putString(pathKey, previousPath) }.commit()
            if (sourceName == "Кадроград") extensionSettings.edit().apply {
                if (previousCatalog == null) remove("unified_catalog") else putBoolean("unified_catalog", previousCatalog)
            }.commit()
            if (verified || !keepOnFailure) directory.deleteRecursively()
        }
    }
}
