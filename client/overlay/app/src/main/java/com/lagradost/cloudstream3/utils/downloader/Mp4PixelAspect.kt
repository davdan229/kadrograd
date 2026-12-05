package com.lagradost.cloudstream3.utils.downloader

import java.io.RandomAccessFile
import kotlin.math.roundToLong

private val visualSampleEntries = setOf("avc1", "avc3", "hvc1", "hev1", "av01", "dvhe", "dvh1", "dvav", "dva1")

/** Media3 1.9 writes a square-pixel pasp box. Correct its values in the finished MP4 without moving samples. */
internal fun restoreMp4PixelAspect(path: String, ratio: Float) {
    val denominator = 1_000_000
    val numerator = (ratio.toDouble() * denominator).roundToLong()
    require(numerator in 1..Int.MAX_VALUE.toLong())

    RandomAccessFile(path, "rw").use { file ->
        var boxes = file.boxes(0, file.length())
        for (type in listOf("moov", "trak", "mdia", "minf", "stbl")) {
            boxes = boxes.filter { it.type == type }.flatMap { file.boxes(it.payload, it.end) }
        }
        val aspect = boxes.filter { it.type == "stsd" && it.end - it.payload >= 8 }
            .flatMap { file.boxes(it.payload + 8, it.end) }
            .filter { it.type in visualSampleEntries && it.end - it.payload >= 78 }
            .flatMap { file.boxes(it.payload + 78, it.end) }
            .single { it.type == "pasp" && it.end - it.payload == 8L }
        file.seek(aspect.payload)
        file.writeInt(numerator.toInt())
        file.writeInt(denominator)
    }
}

private data class Mp4Box(val type: String, val payload: Long, val end: Long)

private fun RandomAccessFile.boxes(start: Long, end: Long): Sequence<Mp4Box> = sequence {
    var offset = start
    val type = ByteArray(4)
    while (end - offset >= 8) {
        seek(offset)
        val shortSize = readInt().toLong() and 0xffffffffL
        readFully(type)
        val size = when (shortSize) {
            0L -> end - offset
            1L -> {
                require(end - offset >= 16)
                readLong()
            }
            else -> shortSize
        }
        val payload = filePointer
        require(size >= payload - offset && size <= end - offset) { "Invalid MP4 box size" }
        val next = offset + size
        yield(Mp4Box(String(type, Charsets.US_ASCII), payload, next))
        offset = next
    }
}
