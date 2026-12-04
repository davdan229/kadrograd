package ru.kadrograd

import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.SearchResponse
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

internal object TitleSearch {
    private val separators = Regex("[^\\p{L}\\p{N}]+")
    private val releaseProgress = Regex(
        """\s+\[(?:OVA\s+)?(?:\d{1,4}-)?\d{1,4}(?:\s+из\s+\d{1,4}\+?)?].*$""",
        RegexOption.IGNORE_CASE,
    )

    fun normalize(title: String): String =
        title.lowercase().replace('ё', 'е').replace(separators, " ").trim()

    suspend fun anime(query: String, search: suspend (String) -> List<SearchResponse>): List<SearchResponse> {
        val input = query.trim()
        if (input.isBlank()) return emptyList()
        val target = normalize(input)
        val results = search(input)
        fun titles(card: SearchResponse) = card.name.replace(releaseProgress, "").split(" / ").map(::normalize)
        if (results.any { card -> target in titles(card) }) {
            return results.sortedByDescending { card -> target in titles(card) }
        }
        if (results.any { card -> titles(card).any { it.startsWith("$target ") || distance(target, it) != null } }) {
            return results
        }
        val candidates = coroutineScope {
            probes(input).map { probe ->
                async {
                    withTimeoutOrNull(4_000) {
                        try { search(probe) } catch (_: ErrorLoadingException) { emptyList() }
                    }.orEmpty()
                }
            }.awaitAll().flatten()
        }
        val matches = candidates.mapNotNull { card ->
            titles(card).mapNotNull { distance(target, it) }.minOrNull()?.let { it to card }
        }.sortedBy { it.first }.map { it.second }
        return (matches + results).distinctBy { it.url }
    }

    fun probes(input: String): List<String> {
        val normalized = normalize(input)
        if (normalized.length !in 4..100) return emptyList()
        val words = normalized.split(' ')
        val longest = words.maxBy { it.length }
        val prefixLength = (longest.length / 2 + 1).coerceIn(3, 6)
        val additional = if (words.size == 1) listOf(longest.take(3), longest.takeLast(prefixLength)) else listOf(longest)
        return (listOf(normalized, words.dropLast(1).joinToString(" "), longest.take(prefixLength)) + additional).distinct()
            .filter { it.length >= 3 && !it.equals(input, ignoreCase = true) }
            .take(3)
    }

    fun distance(query: String, title: String): Int? {
        if (query.length !in 4..100 || title.length !in 1..104) return null
        val limit = (query.length / 6 + 1).coerceAtMost(3)
        if (kotlin.math.abs(query.length - title.length) > limit) return null
        val distances = Array(query.length + 1) { row -> IntArray(title.length + 1).also { it[0] = row } }
        for (column in title.indices) distances[0][column + 1] = column + 1
        for (row in 1..query.length) {
            for (column in 1..title.length) {
                val substitution = if (query[row - 1] == title[column - 1]) 0 else 1
                distances[row][column] = minOf(
                    distances[row - 1][column] + 1,
                    distances[row][column - 1] + 1,
                    distances[row - 1][column - 1] + substitution,
                )
                if (row > 1 && column > 1 && query[row - 1] == title[column - 2] && query[row - 2] == title[column - 1]) {
                    distances[row][column] = minOf(distances[row][column], distances[row - 2][column - 2] + 1)
                }
            }
        }
        return distances[query.length][title.length].takeIf { it <= limit }
    }
}
