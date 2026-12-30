package moe.radar.mihon_gateway.service

import com.google.common.io.ByteStreams
import com.google.protobuf.ByteString
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import moe.radar.mihon_gateway.extension.InstalledExtensions
import moe.radar.mihon_gateway.image.DirectImages
import moe.radar.mihon_gateway.proto.GetImageRequest
import moe.radar.mihon_gateway.proto.GetImageResponse
import moe.radar.mihon_gateway.proto.ListPagesRequest
import moe.radar.mihon_gateway.proto.ListPagesResponse
import moe.radar.mihon_gateway.proto.getImageResponse
import moe.radar.mihon_gateway.proto.listPagesResponse
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody

private const val MAX_IMAGE_MB = 32
private const val MAX_IMAGE_BYTES = MAX_IMAGE_MB * 1000 * 1000

class PageCalls(
    private val installed: InstalledExtensions,
    private val callLimiter: SourceCallLimiter,
    private val gatewayClient: OkHttpClient,
) {
    suspend fun list(request: ListPagesRequest): ListPagesResponse {
        val source = requireHttpSource(request.sourceId)
        val chapter = SChapter.create().apply {
            url = request.chapterUrl
            name = request.chapterName
            memo = parseMemo(request.memo)
        }
        return callLimiter.callSourceUnlessBusy(source, "pages", notFoundReason = FailureReason.SITE_NOT_FOUND) {
            val found = source.getPageList(chapter)
            val directImages = DirectImages(source, gatewayClient)
            listPagesResponse { pages += found.map { toProto(it, directImages.find(it)) } }
        }
    }

    suspend fun image(request: GetImageRequest): GetImageResponse {
        val source = requireHttpSource(request.sourceId)
        if (request.url.isEmpty() && request.pageUrl.isEmpty()) throw refused("An image needs a url or a page_url")
        return callLimiter.callSourceUnlessBusy(source, "image") {
            loadImage(source, request).use { image ->
                getImageResponse {
                    bytes = readLimited(image.body)
                    contentType = image.header("Content-Type") ?: "application/octet-stream"
                }
            }
        }
    }

    private suspend fun loadImage(source: HttpSource, request: GetImageRequest): Response =
        if (request.pageUrl.isEmpty()) {
            loadPageOrCover(source, request.url)
        } else {
            loadPage(source, request)
        }

    private suspend fun loadPage(source: HttpSource, request: GetImageRequest): Response {
        val page = Page(index = 0, url = request.pageUrl, imageUrl = request.url.ifEmpty { null })
        if (page.imageUrl == null) page.imageUrl = source.getImageUrl(page)
        return source.getImage(page)
    }

    private suspend fun loadPageOrCover(source: HttpSource, url: String): Response = try {
        source.getImage(Page(index = 0, imageUrl = url))
    } catch (_: IndexOutOfBoundsException) {
        loadCover(source, url)
    }

    private suspend fun loadCover(source: HttpSource, url: String): Response =
        source.client.newCall(GET(url, source.headers)).awaitSuccess()

    private fun requireHttpSource(sourceId: Long): HttpSource =
        installed.requireSource(sourceId) as? HttpSource ?: throw refused("Source $sourceId is not a website")
}

private fun readLimited(image: ResponseBody): ByteString {
    val bytes = ByteString.readFrom(ByteStreams.limit(image.byteStream(), MAX_IMAGE_BYTES + 1L))
    check(bytes.size() <= MAX_IMAGE_BYTES) { "image is larger than $MAX_IMAGE_MB MB" }
    return bytes
}
