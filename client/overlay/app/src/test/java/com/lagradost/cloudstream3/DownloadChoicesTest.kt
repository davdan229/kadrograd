package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream3.utils.downloader.DownloadChoices
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects.BatchChoice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DownloadChoicesTest {
    private suspend fun link(label: String, resolution: Int, vararg voices: String, stream: String = "main") =
        newExtractorLink("Fixture", label, "https://cdn.example/$stream.mpd#$label", ExtractorLinkType.DASH) {
            quality = resolution
            referer = "https://catalog.example/title"
            extractorData = org.json.JSONObject().put("kind", "zona-dash-v1").put("width", 1920).put("height", resolution)
                .put("voices", org.json.JSONObject(voices.mapIndexed { index, name -> "$index" to name }.toMap())).toString()
        }

    @Test fun pickerOffersEachQualityAndVoiceWithoutAmbiguousOrDuplicateEntries() = runBlocking {
        val multiHd = link("multi-hd", 1080, "Студия А", "Студия Б")
        val multiSd = link("multi-sd", 480, "Студия А", "Студия Б")
        val hdA = link("hd-a", 1080, "Студия А")
        val hdB = link("hd-b", 1080, "Студия Б")
        val sdA = link("sd-a", 480, "Студия А")
        val sdB = link("sd-b", 480, "Студия Б")
        val duplicate = link("duplicate", 1080, "студия а")
        assertEquals(listOf(hdA, hdB, sdA, sdB), DownloadChoices.select(listOf(multiHd,multiSd,hdA,hdB,sdA,sdB,duplicate)))
    }
    @Test fun oldExtensionsKeepQualityWhenNotEveryVoiceHasAnExplicitLink() = runBlocking {
        val multi = link("multi", 720, "Студия А", "Студия Б")
        val single = link("single", 720, "Студия А")
        assertEquals(listOf(multi,single), DownloadChoices.select(listOf(multi,single)))
    }
    @Test fun unrelatedProvidersArePreserved() = runBlocking {
        val direct = newExtractorLink("Other", "Original", "https://cdn.example/file.mp4", ExtractorLinkType.VIDEO)
        assertEquals(listOf(direct), DownloadChoices.select(listOf(direct)))
    }
    @Test fun anotherStreamKeepsItsOwnAudioChoicesAtTheSameResolution() = runBlocking {
        val mainA = link("main-a", 1080, "Студия А")
        val mainB = link("main-b", 1080, "Студия Б")
        val alternate = link("alternate", 1080, "Студия А", "Студия Б", stream = "alternate")
        val alternateA = link("alternate-a", 1080, "Студия А", stream = "alternate")
        assertEquals(listOf(mainA, mainB, alternate, alternateA), DownloadChoices.select(listOf(mainA, mainB, alternate, alternateA)))
    }

    @Test fun mirrorFallbackPreservesTheSingleVoiceAndResolution() = runBlocking {
        val selected = link("selected", 1080, "Студия А")
        val backup = link("backup", 1080, "студия а", stream = "backup")
        val ambiguous = link("ambiguous", 1080, "Студия А", "Студия Б", stream = "mixed")
        val otherVoice = link("otherVoice", 1080, "Студия Б", stream = "other-voice")
        val lower = link("lower", 720, "Студия А", stream = "lower")
        val sameManifest = link("sameManifest", 1080, "Студия А")
        val secondBackup = link("second", 1080, "Студия А", stream = "second")
        val duplicateBackup = link("duplicate", 1080, "Студия А", stream = "backup")
        val offers = listOf(selected, lower, otherVoice, ambiguous, sameManifest, backup, secondBackup, duplicateBackup)
        assertEquals(listOf(selected, backup, secondBackup), DownloadChoices.mirrors(selected, offers))
        assertEquals(listOf(selected, backup, secondBackup), DownloadChoices.batchMirrors(offers))
        assertEquals(listOf(ambiguous), DownloadChoices.mirrors(ambiguous, listOf(selected, backup)))
    }

    @Test fun batchKeepsVoiceAndQualityAcrossEpisodeUrls() = runBlocking {
        val selected = DownloadChoices.batchChoice(link("ep1", 1080, "Студия А", stream = "one"))
        assertNotNull(selected)
        assertEquals(selected, DownloadChoices.batchChoice(link("ep2", 1080, "студия а", stream = "two")))
        assertNotEquals(selected, DownloadChoices.batchChoice(link("lower", 720, "Студия А")))
        assertNotEquals(selected, DownloadChoices.batchChoice(link("other", 1080, "Студия Б")))
        assertNull(DownloadChoices.batchChoice(link("multiple", 1080, "Студия А", "Студия Б")))
    }

    @Test fun restartedDownloadResumesTheExactBackupAfterMirrorOrderChanges() = runBlocking {
        val selected = link("selected", 1080, "Студия А")
        val backup = link("backup", 1080, "Студия А", stream = "backup")
        val newMirror = link("new", 1080, "Студия А", stream = "new")
        val differentVoice = link("backup", 1080, "Студия Б", stream = "backup")
        val previous = listOf(selected, backup)
        assertEquals(2, DownloadChoices.resumeIndex(previous, 1, listOf(selected, newMirror, backup)))
        assertNull(DownloadChoices.resumeIndex(previous, 1, listOf(selected, differentVoice)))
        assertNull(DownloadChoices.resumeIndex(previous, 1, listOf(newMirror, backup)))
    }

    @Test fun namedCartoonTracksKeepTheSameSelectionAcrossFormats() = runBlocking {
        suspend fun offer(type: ExtractorLinkType, voice: String) = newExtractorLink(
            "Кадроград · Леди Баг", "$voice · 1920×1080", "https://cdn.example/$type/$voice", type,
        ) {
            quality = 1080
            referer = "https://ledybag.website/ep/s7/e1/"
            extractorData = org.json.JSONObject().put("kind", "ladybug-rendition-v1")
                .put("width", 1920).put("height", 1080)
                .put("voices", org.json.JSONObject().put("0", voice)).toString()
        }
        val mp4 = offer(ExtractorLinkType.VIDEO, "Юпикс")
        val hls = offer(ExtractorLinkType.M3U8, "Юпикс")
        val dash = offer(ExtractorLinkType.DASH, "Юпикс")
        val original = offer(ExtractorLinkType.M3U8, "Французская")
        assertEquals(DownloadChoices.batchChoice(mp4), DownloadChoices.batchChoice(hls))
        assertEquals(DownloadChoices.batchChoice(mp4), DownloadChoices.batchChoice(dash))
        assertEquals(listOf(mp4, hls, dash), DownloadChoices.mirrors(mp4, listOf(original, hls, dash)))
    }

    @Test fun oldZonaQueueMatchesAfterUnverifiedResolutionTagIsRemoved() = runBlocking {
        val source = "Кадроград · Zona"
        val direct = newExtractorLink(source, "Zona · Дубляж [Rus, SDR] · 720×300 · MP4",
            "https://cdn.example/movie.mp4", ExtractorLinkType.VIDEO) { quality = 300 }
        val saved = BatchChoice(source, 300, "zona · дубляж [rus, 4k, sdr] · 720×300 · mp4")
        assertTrue(DownloadChoices.matchesBatchChoice(direct, saved))
        assertTrue(DownloadChoices.matchesBatchChoice(direct, saved.copy(voice = saved.voice.replace(", 4k", " | 4k"))))
        assertFalse(DownloadChoices.matchesBatchChoice(direct, saved.copy(quality = 2160)))
        assertFalse(DownloadChoices.matchesBatchChoice(direct, saved.copy(voice = saved.voice.replace("дубляж", "другая студия"))))
    }
}
