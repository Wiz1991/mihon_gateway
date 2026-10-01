package moe.radar.mihon_gateway.extension

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.*
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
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
        assertEquals(binary.map { it.copy(repo = "") }, json.map { it.copy(repo = "") })
        assertEquals("$repo.pb", binary.first().repo)
        assertEquals("$repo.json", json.first().repo)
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

    @Test fun `a malformed index entry is skipped without losing the rest`() {
        val entries = listOf(
            """{"name":"Mismatched","packageName":"example.mismatched","extensionLib":"1.6","versionCode":"1","versionName":"9.9.9","resources":{"apkUrl":"a.apk","iconUrl":"a.png"},"sources":[]}""",
            """{"name":"Nameless","packageName":"","extensionLib":"1.6","versionCode":"2","versionName":"1.6.2","resources":{"apkUrl":"b.apk","iconUrl":"b.png"},"sources":[]}""",
            """{"name":"Good","packageName":"example.good","extensionLib":"1.6","versionCode":"3","versionName":"1.6.3","resources":{"apkUrl":"good.apk","iconUrl":"good.png"},"sources":[{"id":"7","name":"Good","language":"en"}]}""",
            """{"name":"Repeat","packageName":"example.good","extensionLib":"1.6","versionCode":"4","versionName":"1.6.4","resources":{"apkUrl":"repeat.apk","iconUrl":"repeat.png"},"sources":[]}""",
        )
        val parsed = ExtensionGithubApi.parse(
            """{"signingKey":"cafebabe","extensionList":{"extensions":[${entries.joinToString(",")}]}}""".toByteArray(),
            "https://example.com/repo/index.json",
        )
        assertEquals(listOf("example.good"), parsed.map { it.pkgName })
        assertEquals(3, parsed.single().versionCode)
        assertEquals("cafebabe", parsed.single().signingKey)
    }

    @Test fun `a legacy array repository is refused instead of listing extensions nothing can install`() {
        val error = assertFailsWith<IllegalArgumentException> {
            ExtensionGithubApi.parse("""[{"name":"Tachiyomi: Old","pkg":"example.old","apk":"old.apk","lang":"en","code":1,"version":"1.4.1","nsfw":0}]""".toByteArray(), "https://example.com/repo/index.json")
        }
        assertEquals("Legacy array repository index publishes no signing key and no JVM JAR", error.message)
    }

    @Test fun `plaintext repository and artifact URLs are refused`() {
        assertEquals(
            "Extension URL must use https: http://mirror.example/index.json",
            assertFailsWith<IllegalArgumentException> {
                ExtensionGithubApi.secure("http://mirror.example/index.json")
            }.message,
        )
        ExtensionGithubApi.secure("https://mirror.example/index.json")
        ExtensionGithubApi.secure("http://127.0.0.1:8080/index.json")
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
        val nested = """{"a":""" + "[".repeat(5000) + "]".repeat(5000) + "}"
        for (memo in listOf("[]", "null", "broken", "{", " ".repeat(65536) + "{}", nested)) {
            val error = assertFailsWith<io.grpc.StatusException> {
                MangaSourceServiceImpl().getMangaDetails(GetMangaDetailsRequest.newBuilder()
                    .setSourceId(source.id).setMangaUrl("/manga").setMemo(memo).build())
            }
            assertEquals(io.grpc.Status.Code.INVALID_ARGUMENT, error.status.code)
        }
        assertTrue(source.flags.isEmpty())
    }

    /** Builds its pages from the memo, the way current keiyoushi sources keep the manga path out of the url. */
    private class Linked : HttpSource() {
        override val name = "Linked"
        override val lang = "en"
        override val baseUrl = "https://example.com"
        override val supportsLatest = false
        override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate {
            val details = SManga.create().apply { title = "Fresh copy" }
            val listed = listOf(SChapter.create().apply { url = "chapter-1"; name = "Chapter 1"; memo = manga.memo })
            return SMangaUpdate(details, if (fetchChapters) listed else chapters)
        }
        override fun getMangaUrl(manga: SManga): String {
            val path = manga.memo["path"]?.jsonPrimitive?.content ?: error("Refresh the manga.")
            return baseUrl + path
        }
        override fun getChapterUrl(chapter: SChapter): String {
            val path = chapter.memo["path"]?.jsonPrimitive?.content ?: error("Refresh the chapter list.")
            return baseUrl + path + chapter.url
        }
    }

    @Test fun `replies carry the page the extension builds from its memo`() = runBlocking {
        val source = Linked(); StatelessState.loadedSources[source.id] = source
        val service = MangaSourceServiceImpl()
        val memo = """{"path":"/manga/blue-box/"}"""
        val details = service.getMangaDetails(GetMangaDetailsRequest.newBuilder()
            .setSourceId(source.id).setMangaUrl("1935").setMemo(memo).build())
        assertEquals(memo, details.memo, "details without a memo of their own keep the one asked with")
        assertEquals("https://example.com/manga/blue-box/", details.webUrl)
        val chapters = service.getChapterList(GetChapterListRequest.newBuilder()
            .setSourceId(source.id).setMangaUrl("1935").setMemo(memo).build())
        assertEquals("https://example.com/manga/blue-box/chapter-1", chapters.chaptersList.single().webUrl)
    }

    @Test fun `a page the extension cannot build leaves the address empty and the call whole`() = runBlocking {
        val source = Linked(); StatelessState.loadedSources[source.id] = source
        val chapters = MangaSourceServiceImpl().getChapterList(GetChapterListRequest.newBuilder()
            .setSourceId(source.id).setMangaUrl("1935").build())
        assertEquals("", chapters.chaptersList.single().webUrl)
        assertEquals("chapter-1", chapters.chaptersList.single().url)
    }

    private class Exhausted : HttpSource() {
        override val name = "Exhausted"
        override val lang = "en"
        override val baseUrl = "https://example.com"
        override val supportsLatest = true
        override suspend fun getPopularManga(page: Int): MangasPage = throw HttpException(404)
        override suspend fun getLatestUpdates(page: Int): MangasPage = throw HttpException(404)
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
            throw HttpException(404)
        override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate =
            throw HttpException(404)
        override suspend fun getPageList(chapter: SChapter): List<eu.kanade.tachiyomi.source.model.Page> =
            throw HttpException(404)
    }

    private class Broken : HttpSource() {
        override val name = "Broken"
        override val lang = "en"
        override val baseUrl = "https://example.com"
        override val supportsLatest = true
        override suspend fun getPopularManga(page: Int): MangasPage = throw HttpException(503)
        override suspend fun getLatestUpdates(page: Int): MangasPage = throw HttpException(503)
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
            throw HttpException(503)
        override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate =
            throw HttpException(503)
        override suspend fun getPageList(chapter: SChapter): List<eu.kanade.tachiyomi.source.model.Page> =
            throw HttpException(503)
    }

    @Test fun `a 404 past the last listing page ends the crawl and reports the series as absent`(): Unit = runBlocking {
        val source = Exhausted()
        StatelessState.loadedSources[source.id] = source
        val service = MangaSourceServiceImpl()

        val popular = service.getPopularManga(GetPopularMangaRequest.newBuilder()
            .setSourceId(source.id).setPage(9).build())
        assertTrue(popular.mangaList.isEmpty())
        assertFalse(popular.hasNextPage)

        val latest = service.getLatestManga(GetLatestMangaRequest.newBuilder()
            .setSourceId(source.id).setPage(9).build())
        assertTrue(latest.mangaList.isEmpty())
        assertFalse(latest.hasNextPage)

        val search = service.searchManga(SearchMangaRequest.newBuilder()
            .setSourceId(source.id).setQuery("anything").setPage(9).build())
        assertTrue(search.mangaList.isEmpty())
        assertFalse(search.hasNextPage)

        val details = assertFailsWith<io.grpc.StatusException> {
            service.getMangaDetails(GetMangaDetailsRequest.newBuilder()
                .setSourceId(source.id).setMangaUrl("/manga").build())
        }
        assertEquals("[HTTP_ERROR] HTTP 404: manga details", details.status.description)
        assertEquals(io.grpc.Status.Code.NOT_FOUND, details.status.code)
        val chapters = assertFailsWith<io.grpc.StatusException> {
            service.getChapterList(GetChapterListRequest.newBuilder()
                .setSourceId(source.id).setMangaUrl("/manga").build())
        }
        assertEquals("[HTTP_ERROR] HTTP 404: chapter list", chapters.status.description)
        assertEquals(io.grpc.Status.Code.NOT_FOUND, chapters.status.code)
        val pages = assertFailsWith<io.grpc.StatusException> {
            service.getPageList(GetPageListRequest.newBuilder()
                .setSourceId(source.id).setChapterUrl("/chapter").build())
        }
        assertEquals("[HTTP_ERROR] HTTP 404: page list", pages.status.description)
        assertEquals(io.grpc.Status.Code.NOT_FOUND, pages.status.code)
    }

    @Test fun `a 404 on the first listing page fails instead of reporting a source without content`(): Unit = runBlocking {
        val source = Exhausted()
        StatelessState.loadedSources[source.id] = source
        val service = MangaSourceServiceImpl()

        val popular = assertFailsWith<io.grpc.StatusException> {
            service.getPopularManga(GetPopularMangaRequest.newBuilder()
                .setSourceId(source.id).setPage(1).build())
        }
        assertEquals("[HTTP_ERROR] HTTP 404: popular listing", popular.status.description)
        assertEquals(io.grpc.Status.Code.NOT_FOUND, popular.status.code)

        val latest = assertFailsWith<io.grpc.StatusException> {
            service.getLatestManga(GetLatestMangaRequest.newBuilder()
                .setSourceId(source.id).setPage(1).build())
        }
        assertEquals("[HTTP_ERROR] HTTP 404: latest listing", latest.status.description)

        val search = assertFailsWith<io.grpc.StatusException> {
            service.searchManga(SearchMangaRequest.newBuilder()
                .setSourceId(source.id).setQuery("anything").setPage(1).build())
        }
        assertEquals("[HTTP_ERROR] HTTP 404: search", search.status.description)
    }

    @Test fun `a server error is never read as the end of a listing`(): Unit = runBlocking {
        val source = Broken()
        StatelessState.loadedSources[source.id] = source
        val service = MangaSourceServiceImpl()

        val popular = assertFailsWith<io.grpc.StatusException> {
            service.getPopularManga(GetPopularMangaRequest.newBuilder()
                .setSourceId(source.id).setPage(9).build())
        }
        assertEquals("[HTTP_ERROR] HTTP 503: popular listing", popular.status.description)

        val latest = assertFailsWith<io.grpc.StatusException> {
            service.getLatestManga(GetLatestMangaRequest.newBuilder()
                .setSourceId(source.id).setPage(9).build())
        }
        assertEquals("[HTTP_ERROR] HTTP 503: latest listing", latest.status.description)

        val search = assertFailsWith<io.grpc.StatusException> {
            service.searchManga(SearchMangaRequest.newBuilder()
                .setSourceId(source.id).setQuery("anything").setPage(9).build())
        }
        assertEquals("[HTTP_ERROR] HTTP 503: search", search.status.description)

        val chapters = assertFailsWith<io.grpc.StatusException> {
            service.getChapterList(GetChapterListRequest.newBuilder()
                .setSourceId(source.id).setMangaUrl("/manga").build())
        }
        assertEquals("[HTTP_ERROR] HTTP 503: chapter list", chapters.status.description)
        assertEquals(io.grpc.Status.Code.UNAVAILABLE, chapters.status.code)

        val details = assertFailsWith<io.grpc.StatusException> {
            service.getMangaDetails(GetMangaDetailsRequest.newBuilder()
                .setSourceId(source.id).setMangaUrl("/manga").build())
        }
        assertEquals(io.grpc.Status.Code.UNAVAILABLE, details.status.code)

        val pages = assertFailsWith<io.grpc.StatusException> {
            service.getPageList(GetPageListRequest.newBuilder()
                .setSourceId(source.id).setChapterUrl("/chapter").build())
        }
        assertEquals("[HTTP_ERROR] HTTP 503: page list", pages.status.description)
        assertEquals(io.grpc.Status.Code.UNAVAILABLE, pages.status.code)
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
