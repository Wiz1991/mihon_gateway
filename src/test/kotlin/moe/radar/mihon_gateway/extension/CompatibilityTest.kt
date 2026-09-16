package moe.radar.mihon_gateway.extension

import eu.kanade.tachiyomi.source.model.*
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import moe.radar.mihon_gateway.proto.*
import moe.radar.mihon_gateway.service.MangaSourceServiceImpl
import moe.radar.mihon_gateway.state.StatelessState
import moe.radar.mihon_gateway.test.BaseTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import rx.Observable
import java.util.zip.GZIPInputStream
import kotlin.test.*
import suwayomi.tachidesk.manga.impl.extension.github.ExtensionGithubApi

class CompatibilityTest : BaseTest() {
    private val repo = "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index"
    private fun fixture(name: String): ByteArray = javaClass.getResourceAsStream("/extensions/$name.gz")!!.use {
        GZIPInputStream(it).readBytes()
    }

    @BeforeEach fun reset() { StatelessState.clear() }

    @Test fun `actual protobuf and JSON indexes agree without losing 64 bit IDs`() {
        val binary = ExtensionGithubApi.parse(fixture("index.pb"), "$repo.pb")
        val json = ExtensionGithubApi.parse(fixture("index.json"), "$repo.json")
        assertTrue(binary.size > 1000)
        assertEquals(binary, json)
        val asura = binary.single { it.pkgName.endsWith(".asurascans") }
        assertEquals("1.6.69", asura.versionName)
        assertTrue(asura.apkName.startsWith("https://github.com/keiyoushi/extensions/releases/download/"))
        assertEquals("6247824327199706550", asura.sources.single().id.toString())
        assertTrue(binary.any { it.versionName.startsWith("1.4.") })
    }

    @Test fun `unsupported and malformed API versions are rejected`() {
        listOf("1.6", "1.6.69", "1.4.50").forEach { assertTrue(ExtensionGithubApi.supports(it)) }
        listOf("1.10", "2.0", "1.2", "1.6.x", "", "NaN", "1.6.1.1").forEach {
            assertFalse(ExtensionGithubApi.supports(it), it)
        }
        assertFails { ExtensionGithubApi.parse(byteArrayOf(255.toByte()), "$repo.pb") }
        assertFails { ExtensionGithubApi.parse("{}".toByteArray(), "$repo.json") }
    }

    @Test fun `legacy repositories still resolve relative APK paths`() {
        val parsed = ExtensionGithubApi.parse("""[{"name":"Tachiyomi: Old","pkg":"example.old","apk":"old.apk","lang":"en","code":1,"version":"1.4.1","nsfw":0}]""".toByteArray(), "https://example.com/repo/index.json")
        assertEquals("https://example.com/repo/apk/old.apk", parsed.single().apkName)
        assertEquals(parsed.single().apkName, ExtensionGithubApi.getApkUrl("https://elsewhere/", parsed.single().apkName))
    }

    private open class Modern : HttpSource() {
        override val name = "Modern"
        override val lang = "en"
        override val baseUrl = "https://example.com"
        override val supportsLatest = true
        val flags = mutableListOf<Pair<Boolean, Boolean>>()
        override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate {
            flags += fetchDetails to fetchChapters
            assertEquals(Json.parseToJsonElement("""{"provider.id":42}"""), manga.memo)
            manga.title = "Updated"
            manga.url = "/new-address"
            return SMangaUpdate(manga, if (fetchChapters) listOf(SChapter.create().apply {
                url = "/chapter"; name = "Chapter 1"; memo = manga.memo
            }) else chapters)
        }
        override suspend fun getPageList(chapter: SChapter): List<eu.kanade.tachiyomi.source.model.Page> {
            assertEquals("Chapter 1", chapter.name)
            assertEquals(Json.parseToJsonElement("""{"provider.id":42}"""), chapter.memo)
            return listOf(eu.kanade.tachiyomi.source.model.Page(0, imageUrl = "$baseUrl/page.jpg"))
        }
    }

    @Test fun `RPCs call modern update flags and round trip memo without server state`() = runBlocking {
        val source = Modern()
        StatelessState.loadedSources[source.id] = source
        val service = MangaSourceServiceImpl()
        val memo = """{"provider.id":42}"""
        val details = service.getMangaDetails(GetMangaDetailsRequest.newBuilder()
            .setSourceId(source.id).setMangaUrl("/old-address").setMemo(memo).build())
        assertEquals("/new-address", details.url)
        assertEquals(memo, details.memo)
        val chapters = service.getChapterList(GetChapterListRequest.newBuilder()
            .setSourceId(source.id).setMangaUrl(details.url).setMangaTitle(details.title).setMemo(details.memo).build())
        assertEquals(memo, chapters.chaptersList.single().memo)
        val chapter = chapters.chaptersList.single()
        val pages = service.getPageList(GetPageListRequest.newBuilder().setSourceId(source.id)
            .setChapterUrl(chapter.url).setChapterName(chapter.name).setMemo(chapter.memo).build())
        assertEquals("https://example.com/page.jpg", pages.pagesList.single().imageUrl)
        assertEquals(listOf(true to false, false to true), source.flags)
    }

    @Test fun `bad memo fails before provider invocation`() = runBlocking {
        val source = Modern(); StatelessState.loadedSources[source.id] = source
        for (memo in listOf("[]", "null", "broken", "{", " ".repeat(65536) + "{}")) {
            val error = assertFailsWith<io.grpc.StatusException> {
                MangaSourceServiceImpl().getMangaDetails(GetMangaDetailsRequest.newBuilder()
                    .setSourceId(source.id).setMangaUrl("/manga").setMemo(memo).build())
            }
            assertEquals(io.grpc.Status.Code.INVALID_ARGUMENT, error.status.code)
        }
        assertTrue(source.flags.isEmpty())
    }

    @Test fun `modern caller still invokes old Rx extension methods only when requested`() = runBlocking {
        val calls = mutableListOf<String>()
        val source = object : HttpSource() {
            override val name = "Old"; override val lang = "en"; override val baseUrl = "https://example.com"
            override val supportsLatest = false
            override fun fetchMangaDetails(manga: SManga): Observable<SManga> {
                calls += "details"; return Observable.just(manga)
            }
            override fun fetchChapterList(manga: SManga): Observable<List<SChapter>> {
                calls += "chapters"; return Observable.just(emptyList())
            }
        }
        val manga = SManga.create().apply { url = "/manga"; title = "Old" }
        source.getMangaUpdate(manga, emptyList(), false, false)
        assertTrue(calls.isEmpty())
        source.getMangaUpdate(manga, emptyList(), true, false)
        source.getMangaUpdate(manga, emptyList(), false, true)
        assertEquals(listOf("details", "chapters"), calls)
    }
}
