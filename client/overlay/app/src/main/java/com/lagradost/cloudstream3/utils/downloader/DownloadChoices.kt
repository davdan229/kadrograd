package com.lagradost.cloudstream3.utils.downloader

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.BatchChoice
import org.json.JSONObject
import java.util.Locale

/** Prefer explicitly named voices when the extension supplies every available combination. */
internal object DownloadChoices {
    private data class Stream(val url: String, val kind: String, val width: Int, val height: Int)
    private data class Offer(val stream: Stream, val voices: Set<String>)
    private val translationTags = Regex("""\s*\[([^\[\]]+)]""")
    private val uhdTag = Regex("""(?<![\p{L}\p{N}])(?:4\s*k|uhd|2160\s*p?)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)

    private fun offer(link: ExtractorLink): Offer? = runCatching {
        val text = link.extractorData?.takeIf { it.length <= 1_000_000 } ?: return@runCatching null
        val context = JSONObject(text)
        val kind = context.optString("kind")
        val supported = when (kind) {
            "zona-dash-v1" -> link.type == ExtractorLinkType.DASH
            "zona-hls-v1" -> link.type == ExtractorLinkType.M3U8
            "ladybug-rendition-v1" -> link.type in setOf(ExtractorLinkType.VIDEO, ExtractorLinkType.M3U8, ExtractorLinkType.DASH)
            else -> false
        }
        if (!supported) return@runCatching null
        val width = context.optInt("width")
        val height = context.optInt("height")
        if (width <= 0 || height <= 0) return@runCatching null
        val audio = context.getJSONObject("voices")
        val voices = audio.keys().asSequence().map { audio.getString(it).trim().lowercase(Locale.ROOT) }
            .filter(String::isNotEmpty).toSet()
        if (voices.isEmpty()) return@runCatching null
        Offer(Stream(link.url.substringBefore('#'), kind, width, height), voices)
    }.getOrNull()

    fun batchChoice(link: ExtractorLink): BatchChoice? {
        val offer = offer(link)
        if (offer != null) {
            val voice = offer.voices.singleOrNull() ?: return null
            return BatchChoice(link.source, link.quality, voice)
        }
        val label = when {
            link.name.startsWith("AnimeVost · ") -> "AnimeVost"
            link.name.startsWith("AniLibria · ") -> "AniLibria"
            else -> link.name
        }
        return BatchChoice(link.source, link.quality, label.trim().lowercase(Locale.ROOT))
    }

    fun matchesBatchChoice(link: ExtractorLink, selection: BatchChoice): Boolean {
        val offered = batchChoice(link) ?: return false
        if (offered == selection) return true
        if (offered.source != selection.source || offered.quality != selection.quality ||
            !offered.voice.startsWith("zona · ") || !selection.voice.startsWith("zona · ")) return false
        // Existing queue entries may contain publication tags removed from the current display label.
        fun withoutUhd(label: String) = translationTags.replace(label) { match ->
            val tags = match.groupValues[1]
            if (!uhdTag.containsMatchIn(tags)) return@replace match.value
            val relevant = tags.split(',', '|').map { uhdTag.replace(it, "").trim().trim('-', '/', '+').trim() }
                .filter(String::isNotEmpty)
            if (relevant.isEmpty()) "" else relevant.joinToString(", ", prefix = " [", postfix = "]")
        }
        return withoutUhd(offered.voice) == withoutUhd(selection.voice)
    }

    fun equivalentMirror(selected: ExtractorLink, candidate: ExtractorLink): Boolean {
        if (selected.source != candidate.source || selected.referer.isBlank() ||
            selected.referer != candidate.referer || selected.quality != candidate.quality) return false
        val original = offer(selected) ?: return false
        val backup = offer(candidate) ?: return false
        return original.stream != backup.stream && original.voices.size == 1 && original.voices == backup.voices &&
            original.stream.width == backup.stream.width && original.stream.height == backup.stream.height
    }

    // Both links come from the same episode's verified provider response.
    fun mirrors(selected: ExtractorLink, links: List<ExtractorLink>): List<ExtractorLink> {
        val backups = links.filter { equivalentMirror(selected, it) }.distinctBy { offer(it)?.stream }
        return listOf(selected) + backups
    }

    fun batchMirrors(links: List<ExtractorLink>): List<ExtractorLink> {
        val selected = links.firstOrNull() ?: return links
        return if (offer(selected) != null) mirrors(selected, links) else links
    }

    fun resumeIndex(previous: List<ExtractorLink>, index: Int, available: List<ExtractorLink>): Int? {
        val original = previous.firstOrNull() ?: return null
        val selected = available.firstOrNull() ?: return null
        val saved = previous.getOrNull(index) ?: return null
        fun ExtractorLink.sameStream(other: ExtractorLink) = source == other.source && type == other.type &&
            quality == other.quality && url == other.url && extractorData == other.extractorData &&
            headers == other.headers && referer == other.referer
        if (!original.sameStream(selected)) return null
        return available.indexOfFirst { saved.sameStream(it) }.takeIf { it >= 0 }
    }

    fun select(links: List<ExtractorLink>): List<ExtractorLink> {
        val named = links.map { it to offer(it) }
        val offered = named.mapNotNull { it.second }.filter { it.voices.size == 1 }.groupBy { it.stream }
            .mapValues { (_, items) -> items.flatMap { it.voices }.toSet() }
        val used = mutableSetOf<Offer>()
        return named.filter { (_, offer) ->
            when {
                offer == null -> true
                offer.voices.size > 1 -> offered[offer.stream]?.containsAll(offer.voices) != true
                else -> used.add(offer)
            }
        }.map { it.first }
    }
}
