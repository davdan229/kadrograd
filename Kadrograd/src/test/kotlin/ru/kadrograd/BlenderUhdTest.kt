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
                .addInterceptor(BlenderUhd.rangeInterceptor(url.toString(), 4_000_000))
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

    @Test fun retriesATruncatedResponseWhenResumingEarlierInTheFile() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 4-5/20")
                .body("st").build())
            server.enqueue(MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 4-19/20")
                .body("0123456789abcdef").build())
            server.start()

            val url = server.url("/film.webm")
            val client = OkHttpClient.Builder()
                .addInterceptor(BlenderUhd.rangeInterceptor(url.toString(), 20))
                .build()
            val request = Request.Builder().url(url).header("Range", "bytes=4-").build()

            client.newCall(request).execute().use { assertEquals("0123456789abcdef", it.body.string()) }
            assertEquals("bytes=4-19", server.takeRequest().headers["Range"])
            assertEquals("bytes=4-19", server.takeRequest().headers["Range"])
        }
    }

    @Test fun rejectsAnUnexpectedRangeAfterRetryAndKeepsBoundedRequests() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().code(416)
                .addHeader("Content-Range", "bytes */10").build())
            server.enqueue(MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 8-11/4000000")
                .body("bad!").build())
            server.enqueue(MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 4327-4338/4000000")
                .body("first frames").build())
            server.start()

            val url = server.url("/film.webm")
            val client = OkHttpClient.Builder()
                .addInterceptor(BlenderUhd.rangeInterceptor(url.toString(), 4_000_000))
                .build()
            val request = Request.Builder().url(url).header("Range", "bytes=3999996-").build()

            assertThrows(IOException::class.java) { client.newCall(request).execute().close() }
            client.newCall(request.newBuilder().header("Range", "bytes=4327-4338").build()).execute().use {
                assertEquals("first frames", it.body.string())
            }
            repeat(2) { assertEquals("bytes=3999996-3999999", server.takeRequest().headers["Range"]) }
            assertEquals("bytes=4327-4338", server.takeRequest().headers["Range"])
        }
    }
}
