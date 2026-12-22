package moe.radar.mihon_gateway.extension

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class ExtensionApiTest {
    private fun Class<*>.typeOf(getter: String, setter: String): Class<*> {
        val type = getMethod(getter).returnType
        getMethod(setter, type)
        return type
    }

    @Test
    fun `extensions find what API 1_7 added to a manga`() {
        val manga = SManga::class.java
        assertEquals(List::class.java, manga.typeOf("getAltTitles", "setAltTitles"))
        assertEquals(Map::class.java, manga.typeOf("getTrackers", "setTrackers"))
        assertEquals(List::class.java, manga.typeOf("getExternalLinks", "setExternalLinks"))
        assertEquals(String::class.java, manga.typeOf("getLanguage", "setLanguage"))
        assertEquals(String::class.java, manga.typeOf("getOriginalLanguage", "setOriginalLanguage"))
        assertEquals(SManga.ContentRating::class.java, manga.typeOf("getContentRating", "setContentRating"))
        SManga.ExternalLink::class.java.getConstructor(String::class.java, String::class.java, String::class.java)
    }

    @Test
    fun `extensions find what API 1_7 added to a chapter`() {
        val chapter = SChapter::class.java
        assertEquals(String::class.java, chapter.typeOf("getNumber", "setNumber"))
        assertEquals(String::class.java, chapter.typeOf("getVolume", "setVolume"))
        assertEquals(List::class.java, chapter.typeOf("getScanlators", "setScanlators"))
        assertEquals(String::class.java, chapter.typeOf("getLanguage", "setLanguage"))
        assertEquals(SChapter.ContentAccess::class.java, chapter.typeOf("getContentAccess", "setContentAccess"))
        SChapter.ContentAccess.Scheduled::class.java.getConstructor(Instant::class.java)
    }
}
