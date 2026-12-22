package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SChapter.ContentAccess
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SManga.ContentRating
import eu.kanade.tachiyomi.source.model.SManga.Tracker
import moe.radar.mihon_gateway.proto.externalLink
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.chapter
import moe.radar.mihon_gateway.test.manga
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private val MONDAY = Instant.parse("2026-12-21T12:00:00Z")

class ToProtoTest : AndroidEnvironmentTest() {
    private val source = FakeSource(baseUrl = "https://example.com")

    private fun sent(fill: SManga.() -> Unit) = toProto(manga("/berserk", fill), source)

    private fun sentChapter(fill: SChapter.() -> Unit) = toProto(chapter("/berserk/1", fill), source, MONDAY)

    @Test
    fun `everything API 1_7 added to a manga is sent`() {
        val sent = sent {
            altTitles = listOf("ベルセルク", "Berserk: The Prototype")
            trackers = mapOf(
                Tracker.AniList to "30002",
                Tracker.MyAnimeList to "2",
                Tracker.MangaUpdates to "51239621230",
                Tracker.MangaBaka to "1677",
            )
            language = "en"
            originalLanguage = "ja"
            contentRating = ContentRating.Mature
            externalLinks = listOf(SManga.ExternalLink("Dark Horse", "https://darkhorse.com", "en"))
        }

        assertEquals(listOf("ベルセルク", "Berserk: The Prototype"), sent.altTitlesList)
        assertEquals(
            mapOf("anilist" to "30002", "myanimelist" to "2", "mangaupdates" to "51239621230", "mangabaka" to "1677"),
            sent.trackerIdsMap,
        )
        assertEquals("en", sent.language)
        assertEquals("ja", sent.originalLanguage)
        assertEquals("mature", sent.contentRating)
        assertEquals(
            listOf(externalLink { label = "Dark Horse"; url = "https://darkhorse.com"; language = "en" }),
            sent.externalLinksList,
        )
    }

    @Test
    fun `everything API 1_7 added to a chapter is sent`() {
        val sent = sentChapter {
            number = "6.10"
            volume = "2"
            scanlators = listOf("Dark Horse", "Evil Genius")
            language = "en"
        }

        assertEquals("6.10", sent.number)
        assertEquals("2", sent.volume)
        assertEquals(listOf("Dark Horse", "Evil Genius"), sent.groupsList)
        assertEquals("en", sent.language)
        assertFalse(sent.locked)
    }

    @Test
    fun `a chapter number is the extension's own, and empty when it does not know`() {
        class Case(val given: Float, val sent: String, val because: String)
        val cases = listOf(
            Case(1f, "1", "a whole number needs no decimals"),
            Case(100f, "100", "zeros before the point count"),
            Case(58.3f, "58.3", "decimals stay"),
            Case(0f, "0", "a prologue is often number 0"),
            Case(20240101f, "20240100", "a Float cannot hold the exact number"),
            Case(-1f, "", "this is what extensions leave when they do not know"),
            Case(-2f, "", "no chapter has a negative number"),
            Case(Float.NaN, "", "it is not a number"),
            Case(Float.POSITIVE_INFINITY, "", "no chapter is infinitely far"),
        )
        for (case in cases) {
            val sent = sentChapter { name = "Chapter 7"; chapter_number = case.given }

            assertEquals(case.sent, sent.number, "${case.given}: ${case.because}")
        }
    }

    @Test
    fun `a number that the extension wrote as nan is unknown`() {
        for (text in listOf("nan", "NaN")) {
            val sent = sentChapter { number = text; volume = text }

            assertEquals("", sent.number)
            assertEquals("", sent.volume)
        }
    }

    @Test
    fun `a chapter is locked as long as nobody can read it freely`() {
        class Case(val access: ContentAccess, val locked: Boolean, val opensAt: Instant?, val because: String)
        val nextWeek = MONDAY + 7.days
        val yesterday = MONDAY - 1.days
        val cases = listOf(
            Case(ContentAccess.Open, false, null, "everyone can read it"),
            Case(ContentAccess.Unlocked, false, null, "it was paid for"),
            Case(ContentAccess.Locked, true, null, "it has to be paid for"),
            Case(ContentAccess.Scheduled(nextWeek), true, nextWeek, "it opens next week"),
            Case(ContentAccess.Scheduled(yesterday), false, yesterday, "it opened yesterday"),
        )
        for (case in cases) {
            val sent = sentChapter { contentAccess = case.access }

            assertEquals(case.locked, sent.locked, case.because)
            assertEquals(case.opensAt?.toEpochMilliseconds() ?: 0, sent.opensAt, case.because)
        }
    }

    @Test
    fun `groups that an older extension joined into one text are separate`() {
        assertEquals(listOf("Dark Horse", "Evil Genius"), sentChapter { scanlator = "Dark Horse, Evil Genius" }.groupsList)
        assertEquals(emptyList(), sentChapter { scanlator = null }.groupsList)
    }

    @Test
    fun `the type is the genre that names one`() {
        assertEquals("manhwa", sent { genre = "Action, Manga, Manhwa" }.type)
        assertEquals("manga", sent { genre = "Manga, Action" }.type)
        assertEquals("", sent { genre = "Action" }.type)
    }

    @Test
    fun `a cover is an address that works outside the extension`() {
        class Case(val given: String, val sent: String, val because: String)
        val cases = listOf(
            Case("https://cdn.example.com/a.jpg", "https://cdn.example.com/a.jpg", "it already works"),
            Case("/covers/a.jpg?w=1", "https://example.com/covers/a.jpg?w=1", "a path belongs to the site"),
            Case("http://127.0.0.1/covers/a.jpg", "https://example.com/covers/a.jpg", "extensions put this before a path"),
            Case("https://localhost/covers/a.jpg", "https://example.com/covers/a.jpg", "some write it this way"),
        )
        for (case in cases) {
            assertEquals(case.sent, sent { thumbnail_url = case.given }.thumbnailUrl, case.because)
        }
    }

    @Test
    fun `the web page is the one the extension builds, or empty when it cannot`() {
        assertEquals("https://example.com/berserk", sent { }.webUrl)

        val confused = object : FakeSource() {
            override fun getMangaUrl(manga: SManga): String = error("Refresh the manga")
        }
        assertEquals("", toProto(manga("/berserk"), confused).webUrl)
    }
}
