package moe.radar.mihon_gateway.telemetry

import eu.kanade.tachiyomi.source.Source
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class SourceKeyTest {
    private class NamedSource(override val name: String, override val lang: String) : Source {
        override val id = 1L
    }

    @Test
    fun `a source has the same key here as in moe_radar`() {
        class Case(val name: String, val language: String, val key: String, val because: String)
        val cases = listOf(
            Case("MangaFire", "en", "mangafire_en", "keys are lower case"),
            Case(" Death Toll  Scans", "en", "death_toll_scans_en", "spaces become underscores"),
            Case("Fury (No Text)", "other", "fury_(no_text)_other", "all other characters stay"),
            Case("MangaFire", "zh-Hans", "mangafire_zh-hans", "the language is lower case too"),
            Case("MangaFire", "", "mangafire", "there is no language to add"),
        )
        for (case in cases) assertEquals(case.key, sourceKey(NamedSource(case.name, case.language)), case.because)
    }
}
