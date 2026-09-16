package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.proto.GetMangaDetailsRequest
import moe.radar.mihon_gateway.proto.GetPopularMangaRequest
import moe.radar.mihon_gateway.state.StatelessState
import moe.radar.mihon_gateway.test.BaseTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The gRPC boundary against a source that fails or answers with less than the caller asked for.
 * Either way the caller is told what happened, never handed an empty UNKNOWN.
 */
class ProviderFailureTest : BaseTest() {
    private val service = MangaSourceServiceImpl()
    private val id = 6247824327199706550L

    @AfterEach fun cleanup() {
        StatelessState.clear()
    }

    private fun failing(failure: Throwable): CatalogueSource = object : CatalogueSource {
        override val id = this@ProviderFailureTest.id
        override val name = "Failing"
        override val lang = "en"
        override val supportsLatest = false

        override fun getFilterList() = FilterList()

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate = throw failure

        override suspend fun getPopularManga(page: Int): MangasPage = throw failure
    }

    @Test fun `an Error inside the extension fails the details call instead of vanishing`(): Unit = runBlocking {
        StatelessState.loadedSources[id] = failing(NoClassDefFoundError("okhttp3/zstd/ZstdInterceptor"))
        val failure = assertFailsWith<StatusException> {
            service.getMangaDetails(
                GetMangaDetailsRequest.newBuilder().setSourceId(id).setMangaUrl("/series/death-toll").build()
            )
        }
        assertEquals(Status.Code.INTERNAL, failure.status.code)
        assertEquals("[FETCH_FAILED] manga details failed: okhttp3/zstd/ZstdInterceptor", failure.status.description)
    }

    @Test fun `an Error inside the extension fails the popular listing instead of vanishing`(): Unit = runBlocking {
        StatelessState.loadedSources[id] = failing(VerifyError("bad type on operand stack"))
        val failure = assertFailsWith<StatusException> {
            service.getPopularManga(GetPopularMangaRequest.newBuilder().setSourceId(id).setPage(1).build())
        }
        assertEquals(Status.Code.INTERNAL, failure.status.code)
        assertEquals("[FETCH_FAILED] popular listing failed: bad type on operand stack", failure.status.description)
    }

    @Test fun `a title the source no longer serves stays NOT_FOUND`(): Unit = runBlocking {
        StatelessState.loadedSources[id] = failing(HttpException(404))
        val failure = assertFailsWith<StatusException> {
            service.getMangaDetails(
                GetMangaDetailsRequest.newBuilder().setSourceId(id).setMangaUrl("/series/gone").build()
            )
        }
        assertEquals(Status.Code.NOT_FOUND, failure.status.code)
        assertEquals("[HTTP_ERROR] HTTP 404: manga details", failure.status.description)
    }

    @Test fun `details without a title keep the title the caller asked for`(): Unit = runBlocking {
        StatelessState.loadedSources[id] = object : CatalogueSource {
            override val id = this@ProviderFailureTest.id
            override val name = "Metadata only"
            override val lang = "en"
            override val supportsLatest = false

            override fun getFilterList() = FilterList()

            override suspend fun getMangaUpdate(
                manga: SManga,
                chapters: List<SChapter>,
                fetchDetails: Boolean,
                fetchChapters: Boolean,
            ) = SMangaUpdate(SManga.create().apply { description = "A diary, embellished." }, chapters)
        }
        val details = service.getMangaDetails(
            GetMangaDetailsRequest.newBuilder()
                .setSourceId(id)
                .setMangaUrl("/series/a_diary_of_embellished_patches/")
                .setMangaTitle("A Diary of Embellished Patches")
                .build()
        )
        assertEquals("A Diary of Embellished Patches", details.title)
        assertEquals("/series/a_diary_of_embellished_patches/", details.url)
        assertEquals("A diary, embellished.", details.description)
    }

    @Test fun `a broken JVM kills the process instead of being reported as a failed call`(): Unit = runBlocking {
        StatelessState.loadedSources[id] = failing(OutOfMemoryError("Java heap space"))
        val failure = assertFailsWith<OutOfMemoryError> {
            service.getPopularManga(GetPopularMangaRequest.newBuilder().setSourceId(id).setPage(1).build())
        }
        assertEquals("Java heap space", failure.message)
    }

    @Test fun `a listing card the parser left untitled fails the call instead of vanishing`(): Unit = runBlocking {
        StatelessState.loadedSources[id] = object : CatalogueSource {
            override val id = this@ProviderFailureTest.id
            override val name = "Half-built cards"
            override val lang = "en"
            override val supportsLatest = false

            override fun getFilterList() = FilterList()

            override suspend fun getPopularManga(page: Int) =
                MangasPage(listOf(SManga.create().apply { url = "/series/untitled" }), false)
        }
        val failure = assertFailsWith<StatusException> {
            service.getPopularManga(GetPopularMangaRequest.newBuilder().setSourceId(id).setPage(1).build())
        }
        assertEquals(Status.Code.INTERNAL, failure.status.code)
    }

    @Test fun `a source that is down stays UNAVAILABLE`(): Unit = runBlocking {
        StatelessState.loadedSources[id] = failing(HttpException(503))
        val failure = assertFailsWith<StatusException> {
            service.getPopularManga(GetPopularMangaRequest.newBuilder().setSourceId(id).setPage(1).build())
        }
        assertEquals(Status.Code.UNAVAILABLE, failure.status.code)
        assertEquals("[HTTP_ERROR] HTTP 503: popular listing", failure.status.description)
    }
}
