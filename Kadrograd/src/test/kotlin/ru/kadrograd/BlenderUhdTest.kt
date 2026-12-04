package ru.kadrograd

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class BlenderUhdTest {
    @Test fun retriesWhenServerReturnsTheWholeVideoForATailRequest() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("whole video").build())
            server.enqueue(MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 3999996-3999999/4000000")
                .body("cues").build())
            server.start()

            val url = server.url("/film.webm")
            val client = OkHttpClient.Builder()
                .addInterceptor(BlenderUhd.tailRangeInterceptor(url.toString(), 4_000_000))
                .build()
            val request = Request.Builder().url(url).header("Range", "bytes=3999996-").build()

            client.newCall(request).execute().use { assertEquals("cues", it.body.string()) }
            val first = server.takeRequest()
            val second = server.takeRequest()
            assertEquals("bytes=3999996-3999999", first.headers["Range"])
            assertEquals(first.headers["Range"], second.headers["Range"])
            assertTrue(second.headers["Cache-Control"].orEmpty().contains("no-cache"))
        }
    }

    @Test fun doesNotUseAnIncorrectTailOrRewriteEarlierRanges() {
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(MockResponse.Builder().body("whole video").build()) }
            server.enqueue(MockResponse.Builder().code(206).body("first frames").build())
            server.start()

            val url = server.url("/film.webm")
            val client = OkHttpClient.Builder()
                .addInterceptor(BlenderUhd.tailRangeInterceptor(url.toString(), 4_000_000))
                .build()
            val request = Request.Builder().url(url).header("Range", "bytes=3999996-").build()

            assertThrows(IOException::class.java) { client.newCall(request).execute().close() }
            client.newCall(request.newBuilder().header("Range", "bytes=4327-").build()).execute().use {
                assertEquals("first frames", it.body.string())
            }
            repeat(2) { assertEquals("bytes=3999996-3999999", server.takeRequest().headers["Range"]) }
            assertEquals("bytes=4327-", server.takeRequest().headers["Range"])
        }
    }
}
