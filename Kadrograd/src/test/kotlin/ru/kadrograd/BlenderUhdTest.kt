package ru.kadrograd

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class BlenderUhdTest {
    @Test fun theVerifiedCueIndexIsServedWithoutAnotherNetworkRequest() {
        MockWebServer().use { server ->
            server.start()
            val url = server.url("/film.webm")
            val index = BlenderUhd.CueBlock(3_999_996, "cues".toByteArray())
            val client = OkHttpClient.Builder()
                .addInterceptor(BlenderUhd.rangeInterceptor(url.toString(), 4_000_000, index))
                .build()
            val request = Request.Builder().url(url).header("Range", "bytes=3999996-").build()
            client.newCall(request).execute().use {
                assertEquals(206, it.code)
                assertEquals("bytes 3999996-3999999/4000000", it.header("Content-Range"))
                assertEquals("cues", it.body.string())
            }
            assertEquals(0, server.requestCount)
        }
    }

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
            assertEquals("bytes=-4", second.headers["Range"])
            assertTrue(second.headers["Cache-Control"].orEmpty().contains("no-cache"))
        }
    }

    @Test fun retriesWikimediaTailUsingAlternativeQueryAndReportsTheOriginalUrl() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("whole video").build())
            server.enqueue(MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 3999996-3999999/4000000")
                .body("cues").build())
            server.start()

            val url = "https://upload.wikimedia.org/film.webm".toHttpUrl()
            val client = OkHttpClient.Builder()
                .addInterceptor(BlenderUhd.rangeInterceptor(url.toString(), 4_000_000))
                .addInterceptor { chain ->
                    val request = chain.request()
                    val target = server.url(request.url.encodedPath).newBuilder()
                        .encodedQuery(request.url.encodedQuery).build()
                    chain.proceed(request.newBuilder().url(target).build())
                }.build()
            val request = Request.Builder().url(url).header("Range", "bytes=3999996-").build()

            client.newCall(request).execute().use {
                assertEquals("cues", it.body.string())
                assertEquals(url, it.request.url)
            }
            assertEquals(null, server.takeRequest().url.encodedQuery)
            val second = server.takeRequest()
            assertEquals("download=1", second.url.encodedQuery)
            assertEquals("bytes=-4", second.headers["Range"])
        }
    }

    @Test fun readsOnlyCueBytesFromAWiderWikimediaRange() {
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(MockResponse.Builder().body("whole video").build()) }
            server.enqueue(MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 3934460-3999999/4000000")
                .body("p".repeat(65_536) + "cues").build())
            server.start()

            val url = "https://upload.wikimedia.org/film.webm".toHttpUrl()
            val client = OkHttpClient.Builder()
                .addInterceptor(BlenderUhd.rangeInterceptor(url.toString(), 4_000_000))
                .addInterceptor { chain ->
                    val request = chain.request()
                    chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
                }.build()
            val request = Request.Builder().url(url).header("Range", "bytes=3999996-").build()

            client.newCall(request).execute().use {
                assertEquals(url, it.request.url)
                assertEquals("bytes 3999996-3999999/4000000", it.header("Content-Range"))
                assertEquals(4L, it.body.contentLength())
                assertEquals("cues", it.body.string())
            }
            assertEquals("bytes=3999996-3999999", server.takeRequest().headers["Range"])
            assertEquals("bytes=-4", server.takeRequest().headers["Range"])
            assertEquals("bytes=3934460-3999999", server.takeRequest().headers["Range"])
        }
    }

    @Test fun retriesATruncatedResponseWhenResumingEarlierInTheFile() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 4-5/4000000")
                .body("st").build())
            server.enqueue(MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 4-19/4000000")
                .body("0123456789abcdef").build())
            server.start()

            val url = server.url("/film.webm")
            val client = OkHttpClient.Builder()
                .addInterceptor(BlenderUhd.rangeInterceptor(url.toString(), 4_000_000))
                .build()
            val request = Request.Builder().url(url).header("Range", "bytes=4-19").build()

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
            assertEquals("bytes=3999996-3999999", server.takeRequest().headers["Range"])
            assertEquals("bytes=-4", server.takeRequest().headers["Range"])
            assertEquals("bytes=4327-4338", server.takeRequest().headers["Range"])
        }
    }
}
