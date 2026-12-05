package ru.kadrograd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class Mp4DimensionsTest {
    @Test fun reportsEncodedDimensionsFromTheVideoTrack() {
        val prefix = atom("ftyp", "isom".toByteArray())
        val movie = atom("moov", track("soun", 1920, 1080) + track("vide", 640, 282))

        assertEquals(ZonaTracks.Variant(640, 282), Mp4Dimensions.inspect(prefix + movie).variant)
        assertNull(Mp4Dimensions.inspect(prefix + movie.copyOf(movie.size - 2)).variant)
    }

    @Test fun skipsADataBoxWithoutReadingItsPayload() {
        val prefix = atom("ftyp", "isom".toByteArray())
        val dataHeader = ByteBuffer.allocate(16).putInt(1).put("mdat".toByteArray()).putLong(900_000_000L).array()
        val head = Mp4Dimensions.inspect(prefix + dataHeader)
        assertNull(head.variant)
        assertEquals(900_000_000L + prefix.size, head.nextBox)

        val tail = Mp4Dimensions.inspect(atom("moov", track("vide", 1280, 720)))
        assertEquals(ZonaTracks.Variant(1280, 720), tail.variant)
    }

    @Test fun readsBothMovieHeaderVersionsAndRecognizesTheAudioTrack() {
        val short = atom("mvhd", ByteBuffer.allocate(20).putInt(12, 1_000).putInt(16, 634_533).array())
        val long = atom("mvhd", ByteBuffer.allocate(32).put(0, 1.toByte()).putInt(20, 1_000)
            .putLong(24, 6_345_330_000L).array())
        val tracks = track("vide", 3840, 2160) + track("soun", 0, 0)
        val standard = Mp4Dimensions.inspect(atom("moov", short + tracks))
        val large = Mp4Dimensions.inspect(atom("moov", long + tracks))
        assertEquals(634.533, requireNotNull(standard.durationSeconds), 0.001)
        assertEquals(6_345_330.0, requireNotNull(large.durationSeconds), 0.001)
        assertTrue(standard.hasAudio)
        assertFalse(Mp4Dimensions.inspect(atom("moov", short + track("vide", 3840, 2160))).hasAudio)
    }

}

internal fun mp4WithVideoDimensions(width: Int, height: Int, durationSeconds: Int? = null): ByteArray {
    val audio = if (durationSeconds == null) byteArrayOf() else {
        val header = ByteBuffer.allocate(20).putInt(12, 1_000).putInt(16, durationSeconds * 1_000).array()
        atom("mvhd", header) + track("soun", 0, 0)
    }
    return atom("ftyp", "isom".toByteArray()) + atom("moov", track("vide", width, height) + audio)
}

private fun track(handler: String, width: Int, height: Int): ByteArray {
    val sample = ByteBuffer.allocate(28).putShort(24, width.toShort()).putShort(26, height.toShort()).array()
    val table = atom("stsd", ByteBuffer.allocate(8).putInt(0).putInt(1).array() + atom("avc1", sample))
    return atom("trak", atom("mdia", atom("hdlr", ByteArray(8) + handler.toByteArray()) +
        atom("minf", atom("stbl", table))))
}

private fun atom(type: String, body: ByteArray): ByteArray =
    ByteBuffer.allocate(8 + body.size).putInt(8 + body.size).put(type.toByteArray()).put(body).array()
