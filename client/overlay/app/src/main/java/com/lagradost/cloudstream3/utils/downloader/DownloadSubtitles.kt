package com.lagradost.cloudstream3.utils.downloader

import android.content.Context
import androidx.media3.common.MimeTypes
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.DownloadedFileInfo
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.SubtitleSelection
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

internal object DownloadSubtitles {
    private const val maxBytes = 4L * 1024 * 1024
    private val http by lazy { app.baseClient.newBuilder().callTimeout(20, TimeUnit.SECONDS).build() }

    fun extension(track: SubtitleData): String? {
        val url = track.getFixedUrl().toHttpUrlOrNull() ?: return null
        val suffix = url.pathSegments.lastOrNull()?.substringAfterLast('.', "")?.lowercase()
        return when (suffix) {
            "srt", "vtt", "ass" -> suffix
            "ssa" -> "ass"
            "xml", "ttml" -> "ttml"
            else -> when (track.mimeType) {
                MimeTypes.TEXT_VTT -> "vtt"
                MimeTypes.APPLICATION_TTML -> "ttml"
                MimeTypes.TEXT_SSA -> "ass"
                MimeTypes.APPLICATION_SUBRIP -> "srt"
                else -> null
            }
        }
    }

    fun choose(selection: SubtitleSelection, offers: List<SubtitleData>): SubtitleData? {
        val label = selection.label ?: return null
        val matches = offers.filter { track ->
            track.name.trim() == label && track.languageCode == selection.languageCode &&
                (selection.url == null || track.getFixedUrl() == selection.url) && extension(track) != null
        }
        return matches.distinctBy { it.getFixedUrl() to it.headers }.singleOrNull()
    }

    suspend fun save(context: Context, track: SubtitleData, video: DownloadedFileInfo): Boolean {
        val format = extension(track) ?: return false
        val label = DownloadFileManagement.sanitizeFilename(track.name.filterNot(Char::isISOControl)).take(80)
        val videoName = video.displayName.substringBeforeLast('.')
        val fileName = "$videoName $label".trimEnd()
        return try {
            val base = DownloadFileManagement.basePathToFile(context, video.basePath) ?: return false
            val request = Request.Builder().url(track.getFixedUrl()).apply {
                track.headers.forEach { (name, value) -> header(name, value) }
            }.build()
            val bytes = http.newCall(request).execute().use { response ->
                val body = response.body
                if (response.code != 200 || body.contentType()?.subtype == "html" ||
                    body.contentLength() > maxBytes) return false
                val source = body.source()
                if (source.request(maxBytes + 1)) return false
                source.readByteArray().takeIf { it.isNotEmpty() } ?: return false
            }
            currentCoroutineContext().ensureActive()
            val stream = VideoDownloadManager.setupStream(base, fileName, video.relativePath, format, tryResume = true)
            try {
                stream.openNew().use { it.write(bytes) }
            } catch (error: IOException) {
                if (stream.startAt == 0L) stream.delete()
                throw error
            }
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }
}
