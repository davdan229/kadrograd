package com.lagradost.cloudstream3.utils.downloader

import android.os.SystemClock
import kotlinx.coroutines.delay
import okhttp3.Response
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

internal object DownloadHttp {
    private const val retryBudgetMillis = 45_000L

    fun isTransient(status: Int): Boolean = status == 408 || status == 429 || status in 500..599

    fun retryDelay(header: String?, status: Int?, attempt: Int, now: Long = System.currentTimeMillis()): Long {
        val value = header?.trim().orEmpty()
        if (value.isNotEmpty()) {
            if (value.all(Char::isDigit)) {
                val seconds = value.toLongOrNull() ?: return Long.MAX_VALUE
                return seconds.coerceAtMost(Long.MAX_VALUE / 1_000) * 1_000
            }
            try {
                val retryAt = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli()
                return (retryAt - now).coerceAtLeast(0)
            } catch (_: DateTimeParseException) {
                // Invalid hints use normal backoff.
            }
        }
        val initialDelay = if (status == 429) 1_000L else 250L
        return initialDelay shl attempt.coerceIn(0, 5)
    }

    /** Retry HTTP throttling and temporary failures before a caller sees the response body. */
    suspend fun request(accept: Set<Int> = emptySet(), send: suspend () -> Response): Response {
        val started = SystemClock.elapsedRealtime()
        for (attempt in 0..3) {
            val response = send()
            if (attempt == 3 || response.code in accept || !isTransient(response.code)) return response
            val wait = retryDelay(response.header("Retry-After"), response.code, attempt)
            if (wait > retryBudgetMillis - (SystemClock.elapsedRealtime() - started)) return response
            response.close()
            delay(wait)
        }
        error("Unreachable retry state")
    }
}
