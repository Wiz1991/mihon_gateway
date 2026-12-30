package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import io.opentelemetry.extension.kotlin.asContextElement
import kotlinx.coroutines.withContext
import moe.radar.mihon_gateway.extension.InstalledExtensions
import moe.radar.mihon_gateway.network.RevalidateCache
import moe.radar.mihon_gateway.network.GroupVotes
import moe.radar.mihon_gateway.proto.GetLatestMangaRequest
import moe.radar.mihon_gateway.proto.GetLatestMangaResponse
import moe.radar.mihon_gateway.proto.GetPopularMangaRequest
import moe.radar.mihon_gateway.proto.GetPopularMangaResponse
import moe.radar.mihon_gateway.proto.ReadMangaRequest
import moe.radar.mihon_gateway.proto.ReadMangaResponse
import moe.radar.mihon_gateway.proto.SearchMangaRequest
import moe.radar.mihon_gateway.proto.SearchMangaResponse
import moe.radar.mihon_gateway.proto.getLatestMangaResponse
import moe.radar.mihon_gateway.proto.getPopularMangaResponse
import moe.radar.mihon_gateway.proto.readMangaResponse
import moe.radar.mihon_gateway.proto.searchMangaResponse
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock

class MangaCalls(private val installed: InstalledExtensions, private val callLimiter: SourceCallLimiter) {
    private val beingRead = ConcurrentHashMap.newKeySet<Pair<Long, String>>()

    suspend fun popular(request: GetPopularMangaRequest): GetPopularMangaResponse {
        val source = installed.requireSource(request.sourceId)
        return callLimiter.callSourceUnlessBusy(source, "popular") {
            val list = readList(request.page) { source.getPopularManga(request.page) }
            getPopularMangaResponse {
                manga += list.mangas.map { toProto(it, source) }
                hasNextPage = list.hasNextPage
            }
        }
    }

    suspend fun latest(request: GetLatestMangaRequest): GetLatestMangaResponse {
        val source = installed.requireSource(request.sourceId)
        if (!source.supportsLatest) throw refused("${source.name} has no list of latest updates")
        return callLimiter.callSourceUnlessBusy(source, "latest") {
            val list = readList(request.page) {
                withContext(RevalidateCache.asContextElement()) { source.getLatestUpdates(request.page) }
            }
            getLatestMangaResponse {
                manga += list.mangas.map { toProto(it, source) }
                hasNextPage = list.hasNextPage
            }
        }
    }

    suspend fun search(request: SearchMangaRequest): SearchMangaResponse {
        val source = installed.requireSource(request.sourceId)
        return callLimiter.callSourceUnlessBusy(source, "search") {
            val list = readList(request.page) {
                source.getSearchManga(request.page, request.query, source.getFilterList())
            }
            searchMangaResponse {
                manga += list.mangas.map { toProto(it, source) }
                hasNextPage = list.hasNextPage
            }
        }
    }

    suspend fun read(request: ReadMangaRequest): ReadMangaResponse {
        val manga = request.sourceId to request.mangaUrl
        if (!beingRead.add(manga)) throw busy("${request.mangaUrl} is already being read")
        try {
            return readFromSite(request)
        } finally {
            beingRead.remove(manga)
        }
    }

    private suspend fun readFromSite(request: ReadMangaRequest): ReadMangaResponse {
        val source = installed.requireSource(request.sourceId)
        val known = SManga.create().apply {
            url = request.mangaUrl
            title = request.mangaTitle
            memo = parseMemo(request.memo).withoutChapterNotes()
        }
        return callLimiter.callSourceUnlessBusy(source, "read", notFoundReason = FailureReason.SITE_NOT_FOUND) {
            val votes = GroupVotes()
            val update = withContext(votes.asContextElement()) {
                source.getMangaUpdate(
                    known,
                    chapters = emptyList(),
                    fetchDetails = request.details,
                    fetchChapters = true,
                )
            }
            val read = update.manga.apply { fillMissingFields(request) }
            val now = Clock.System.now()
            readMangaResponse {
                manga = if (request.details) toProto(read, source) else urlAndMemoToProto(read)
                chapters += update.chapters.distinctBy { it.url }.map { toProto(it, source, now) }
                groupVotes += votes.groups.map(::toProto)
            }
        }
    }
}

private suspend fun readList(page: Int, read: suspend () -> MangasPage): MangasPage {
    val list = try {
        read()
    } catch (failure: HttpException) {
        if (isPastTheLastPage(failure, page)) MangasPage(emptyList(), hasNextPage = false) else throw failure
    }
    return list.copy(mangas = list.mangas.distinctBy { it.url })
}

private fun isPastTheLastPage(failure: HttpException, page: Int): Boolean = failure.code == 404 && page > 1

private fun SManga.fillMissingFields(request: ReadMangaRequest) {
    if (isMissing { url }) url = request.mangaUrl
    if (isMissing { title }) title = request.mangaTitle
    if (memo.isEmpty()) memo = parseMemo(request.memo)
}

private fun isMissing(read: () -> String): Boolean = try {
    read().isBlank()
} catch (_: UninitializedPropertyAccessException) {
    true
}
