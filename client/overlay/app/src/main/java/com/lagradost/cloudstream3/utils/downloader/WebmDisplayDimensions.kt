package com.lagradost.cloudstream3.utils.downloader

import androidx.media3.common.Format
import androidx.media3.muxer.SeekableMuxerOutput
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/** Adds Matroska display dimensions while the muxer is still recording its seek offsets. */
internal class WebmDisplayDimensions(private val output: SeekableMuxerOutput, format: Format) :
    SeekableMuxerOutput by output {
    private val width = format.width
    private val height = format.height
    private val displayWidth: Int
    private val displayHeight: Int
    private var written = false

    init {
        val ratio = format.pixelWidthHeightRatio
        val target = width * ratio.toDouble()
        require(width > 0 && height > 0 && target.isFinite() && target > 0)
        val maxScale = (Int.MAX_VALUE / maxOf(width, height) / maxOf(target, height.toDouble()))
            .toInt().coerceIn(1, 128)
        val scale = (1..maxScale).firstOrNull {
            abs(target * it - (target * it).roundToInt()) / (width * it) < 0.00001
        } ?: maxScale
        displayWidth = (target * scale).roundToInt().coerceAtLeast(1)
        displayHeight = height * scale
    }

    override fun write(bytes: ByteBuffer): Int {
        val size = bytes.remaining()
        if (written || size !in 5..2_000_000 || bytes.getInt(bytes.position()) != TRACKS) return output.write(bytes)
        val source = bytes.duplicate()
        val root = element(source)
        if (source.hasRemaining()) throw IOException("Unexpected bytes after the WebM track header")
        var videoTracks = 0
        val tracks = rewrite(root.payload) { track ->
            if (track.id != TRACK_ENTRY) wrap(track.id, track.payload)
            else wrap(track.id, rewrite(track.payload) { entry ->
                if (entry.id != VIDEO) wrap(entry.id, entry.payload)
                else {
                    videoTracks++
                    wrap(VIDEO, rewrite(entry.payload) { child ->
                        if (child.id in setOf(DISPLAY_WIDTH, DISPLAY_HEIGHT, DISPLAY_UNIT)) byteArrayOf()
                        else wrap(child.id, child.payload)
                    } + unsigned(DISPLAY_WIDTH, displayWidth) + unsigned(DISPLAY_HEIGHT, displayHeight))
                }
            })
        }
        if (videoTracks != 1) throw IOException("Expected one WebM video track")
        val header = ByteBuffer.wrap(wrap(TRACKS, tracks))
        while (header.hasRemaining()) if (output.write(header) <= 0) throw IOException("Could not write WebM track header")
        bytes.position(bytes.limit())
        written = true
        return size
    }

    fun requireWritten() {
        if (!written) throw IOException("WebM display dimensions were not saved")
    }

    private data class Element(val id: Int, val payload: ByteArray)

    private fun element(buffer: ByteBuffer): Element {
        val id = number(buffer, isId = true).toInt()
        val size = number(buffer, isId = false)
        if (size > buffer.remaining()) throw IOException("Invalid WebM track header")
        return Element(id, ByteArray(size.toInt()).also(buffer::get))
    }

    private fun number(buffer: ByteBuffer, isId: Boolean): Long {
        if (!buffer.hasRemaining()) throw IOException("Incomplete EBML element")
        val first = buffer.get().toInt() and 0xff
        if (first == 0) throw IOException("Invalid EBML element")
        val width = Integer.numberOfLeadingZeros(first) - 23
        if (width - 1 > buffer.remaining() || isId && width > 4) throw IOException("Invalid EBML element width")
        var number = (if (isId) first else first and (0xff shr width)).toLong()
        repeat(width - 1) { number = (number shl 8) or (buffer.get().toLong() and 0xff) }
        return number
    }

    private fun rewrite(bytes: ByteArray, transform: (Element) -> ByteArray): ByteArray {
        val buffer = ByteBuffer.wrap(bytes)
        return ByteArrayOutputStream(bytes.size).apply {
            while (buffer.hasRemaining()) write(transform(element(buffer)))
        }.toByteArray()
    }

    private fun unsigned(id: Int, value: Int) = wrap(id, ByteBuffer.allocate(4).putInt(value).array())

    private fun wrap(id: Int, payload: ByteArray): ByteArray {
        val idWidth = (32 - Integer.numberOfLeadingZeros(id) + 7) / 8
        val sizeWidth = (1..4).first { payload.size < (1 shl (7 * it)) - 1 }
        val buffer = ByteBuffer.allocate(idWidth + sizeWidth + payload.size)
        for (index in idWidth - 1 downTo 0) buffer.put((id shr (index * 8)).toByte())
        val size = payload.size or (1 shl (7 * sizeWidth))
        for (index in sizeWidth - 1 downTo 0) buffer.put((size shr (index * 8)).toByte())
        return buffer.put(payload).array()
    }

    private companion object {
        const val TRACKS = 0x1654AE6B
        const val TRACK_ENTRY = 0xAE
        const val VIDEO = 0xE0
        const val DISPLAY_WIDTH = 0x54B0
        const val DISPLAY_HEIGHT = 0x54BA
        const val DISPLAY_UNIT = 0x54B2
    }
}
