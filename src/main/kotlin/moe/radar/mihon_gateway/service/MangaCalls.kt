package moe.radar.mihon_gateway.service

import com.google.common.io.ByteStreams
import com.google.protobuf.ByteString
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import moe.radar.mihon_gateway.extension.InstalledExtensions
import moe.radar.mihon_gateway.proto.GetImageRequest
import moe.radar.mihon_gateway.proto.GetImageResponse
import moe.radar.mihon_gateway.proto.GetLatestMangaRequest
import moe.radar.mihon_gateway.proto.GetLatestMangaResponse
import moe.radar.mihon_gateway.proto.GetPopularMangaRequest
import moe.radar.mihon_gateway.proto.GetPopularMangaResponse
import moe.radar.mihon_gateway.proto.ReadMangaRequest
import moe.radar.mihon_gateway.proto.ReadMangaResponse
import moe.radar.mihon_gateway.proto.SearchMangaRequest
import moe.radar.mihon_gateway.proto.SearchMangaResponse
import moe.radar.mihon_gateway.proto.getImageResponse
import moe.radar.mihon_gateway.proto.getLatestMangaResponse
import moe.radar.mihon_gateway.proto.getPopularMangaResponse
import moe.radar.mihon_gateway.proto.readMangaResponse
import moe.radar.mihon_gateway.proto.searchMangaResponse
import moe.radar.mihon_gateway.telemetry.measureQuestion
import okhttp3.Response
import okhttp3.ResponseBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import kotlin.time.Clock

private const val MOST_CALLS_PER_SOURCE = 20
private const val LARGEST_IMAGE_MB = 32
private const val LARGEST_IMAGE_BYTES = LARGEST_IMAGE_MB * 1000 * 1000

class MangaCalls(private val installed: InstalledExtensions) {
    private val beingRead = ConcurrentHashMap.newKeySet<Pair<Long, String>>()
    private val freePlacesBySource = ConcurrentHashMap<Long, Semaphore>()

    suspend fun popular(request: GetPopularMangaRequest): GetPopularMangaResponse {
        val source = installed.requireSource(request.sourceId)
        return askSourceUnlessBusy(source, "popular") {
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
        return askSourceUnlessBusy(source, "latest") {
            val list = readList(request.page) { source.getLatestUpdates(request.page) }
            getLatestMangaResponse {
                manga += list.mangas.map { toProto(it, source) }
                hasNextPage = list.hasNextPage
            }
        }
    }

    suspend fun search(request: SearchMangaRequest): SearchMangaResponse {
        val source = installed.requireSource(request.sourceId)
        return askSourceUnlessBusy(source, "search") {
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
        val asked = SManga.create().apply {
            url = request.mangaUrl
            title = request.mangaTitle
            memo = parseMemo(request.memo)
        }
        return askSourceUnlessBusy(source, "read", reasonWhenGone = FailureReason.SITE_NOT_FOUND) {
            val update = source.getMangaUpdate(
                asked,
                chapters = emptyList(),
                fetchDetails = request.details,
                fetchChapters = true,
            )
            val read = update.manga.apply { fillInWhatTheExtensionLeftOut(request) }
            val now = Clock.System.now()
            readMangaResponse {
                manga = if (request.details) toProto(read, source) else urlAndMemoToProto(read)
                chapters += update.chapters.distinctBy { it.url }.map { toProto(it, source, now) }
            }
        }
    }

    suspend fun image(request: GetImageRequest): GetImageResponse {
        val source = installed.requireSource(request.sourceId) as? HttpSource
            ?: throw refused("Source ${request.sourceId} is not a website")
        return askSourceUnlessBusy(source, "image") {
            askForImage(source, request.url).use { image ->
                getImageResponse {
                    bytes = readUpToTheLimit(image.body)
                    contentType = image.header("Content-Type") ?: "application/octet-stream"
                }
            }
        }
    }

    private suspend fun askForImage(source: HttpSource, url: String): Response = try {
        source.getImage(Page(index = 0, imageUrl = url))
    } catch (_: IndexOutOfBoundsException) {
        askForImageThatIsNoPage(source, url)
    }

    private suspend fun askForImageThatIsNoPage(source: HttpSource, url: String): Response =
        source.client.newCall(GET(url, source.headers)).awaitSuccess()

    private suspend fun <T> askSourceUnlessBusy(
        source: CatalogueSource,
        question: String,
        reasonWhenGone: FailureReason = FailureReason.UNREADABLE,
        ask: suspend () -> T,
    ): T = measureQuestion(source, question) {
        val freePlaces = freePlacesBySource.computeIfAbsent(source.id) { Semaphore(MOST_CALLS_PER_SOURCE) }
        if (!freePlaces.tryAcquire()) throw busy("${source.name} already answers $MOST_CALLS_PER_SOURCE calls")
        try {
            askSource(source, question, reasonWhenGone, ask)
        } finally {
            freePlaces.release()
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

private fun SManga.fillInWhatTheExtensionLeftOut(request: ReadMangaRequest) {
    if (isMissing { url }) url = request.mangaUrl
    if (isMissing { title }) title = request.mangaTitle
    if (memo.isEmpty()) memo = parseMemo(request.memo)
}

private fun isMissing(read: () -> String): Boolean = try {
    read().isBlank()
} catch (_: UninitializedPropertyAccessException) {
    true
}

private fun parseMemo(memo: String): JsonObject {
    if (memo.isEmpty()) return JsonObject(emptyMap())
    return try {
        Json.parseToJsonElement(memo).jsonObject
    } catch (e: IllegalArgumentException) {
        throw refused("The memo is not a JSON object", e)
    }
}

private fun readUpToTheLimit(image: ResponseBody): ByteString {
    val bytes = ByteString.readFrom(ByteStreams.limit(image.byteStream(), LARGEST_IMAGE_BYTES + 1L))
    check(bytes.size() <= LARGEST_IMAGE_BYTES) { "image is larger than $LARGEST_IMAGE_MB MB" }
    return bytes
}
