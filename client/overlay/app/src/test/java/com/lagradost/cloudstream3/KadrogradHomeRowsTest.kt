package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.ui.KadrogradHomeRows
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class KadrogradHomeRowsTest {
    @Test fun failedOptionalSectionKeepsTheAvailableSections() = runBlocking {
        val api = provider { request ->
            if (request.data == "series") throw ErrorLoadingException("Каталог недоступен")
            newHomePageResponse(request.name, listOf(newMovieSearchResponse("Фильм", "https://example.org/film")))
        }
        val result = KadrogradHomeRows.load(api, 1)
        assertEquals(listOf("Фильмы", "Мультфильмы"), result.flatMap { it.items }.map { it.name })
    }

    @Test fun allFailedSectionsKeepTheOriginalError() = runBlocking {
        val api = provider { throw ErrorLoadingException("Сервер недоступен") }
        try {
            KadrogradHomeRows.load(api, 1)
            fail("Expected the network error")
        } catch (failure: ErrorLoadingException) {
            assertEquals("Сервер недоступен", failure.message)
        }
    }

    @Test fun cancellationStillStopsLoading() = runBlocking {
        val api = provider { throw CancellationException("Provider changed") }
        try {
            KadrogradHomeRows.load(api, 1)
            fail("Expected cancellation")
        } catch (cancelled: CancellationException) {
            assertEquals("Provider changed", cancelled.message)
        }
    }

    private fun provider(respond: MainAPI.(MainPageRequest) -> HomePageResponse) = object : MainAPI() {
        override var name = "Кадроград · Zona"
        override val mainPage = mainPageOf("movies" to "Фильмы", "series" to "Сериалы", "animation" to "Мультфильмы")
        override suspend fun getMainPage(page: Int, request: MainPageRequest) = respond(request)
    }
}
