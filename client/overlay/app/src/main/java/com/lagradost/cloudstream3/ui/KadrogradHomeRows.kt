package com.lagradost.cloudstream3.ui

import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

internal object KadrogradHomeRows {
    fun supports(api: MainAPI): Boolean = api.name == "Кадроград" || api.name.startsWith("Кадроград · ")

    suspend fun load(api: MainAPI, page: Int): List<HomePageResponse> = coroutineScope {
        val sections = api.mainPage.map { item ->
            async {
                try {
                    val response = withTimeoutOrNull(38_000) {
                        api.getMainPage(page, MainPageRequest(item.name, item.data, item.horizontalImages))
                    } ?: throw ErrorLoadingException("Раздел ${item.name} не ответил")
                    Result.success(response)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failed: Exception) {
                    Result.failure(failed)
                }
            }
        }.awaitAll()
        val available = sections.mapNotNull { it.getOrNull() }
        if (available.none { row -> row.items.any { it.list.isNotEmpty() } }) {
            sections.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
        }
        available
    }
}
