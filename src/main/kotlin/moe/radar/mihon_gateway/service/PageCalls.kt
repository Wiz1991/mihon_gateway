package moe.radar.mihon_gateway.service

import com.google.common.io.ByteStreams
import com.google.protobuf.ByteString
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import moe.radar.mihon_gateway.extension.InstalledExtensions
import moe.radar.mihon_gateway.picture.PlainPictures
import moe.radar.mihon_gateway.proto.GetImageRequest
import moe.radar.mihon_gateway.proto.GetImageResponse
import moe.radar.mihon_gateway.proto.ListPagesRequest
import moe.radar.mihon_gateway.proto.ListPagesResponse
import moe.radar.mihon_gateway.proto.getImageResponse
import moe.radar.mihon_gateway.proto.listPagesResponse
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody

private const val LARGEST_IMAGE_MB = 32
private const val LARGEST_IMAGE_BYTES = LARGEST_IMAGE_MB * 1000 * 1000

class PageCalls(
    private val installed: InstalledExtensions,
    private val places: SourcePlaces,
    private val gatewaysClient: OkHttpClient,
) {
    suspend fun list(request: ListPagesRequest): ListPagesResponse {
        val source = requireWebsite(request.sourceId)
        val asked = SChapter.create().apply {
            url = request.chapterUrl
            name = request.chapterName
            memo = parseMemo(request.memo)
        }
        return places.askSourceUnlessBusy(source, "pages", reasonWhenGone = FailureReason.SITE_NOT_FOUND) {
            val found = source.getPageList(asked)
            val plainPictures = PlainPictures(source, gatewaysClient)
            listPagesResponse { pages += found.map { toProto(it, plainPictures.find(it)) } }
        }
    }

    suspend fun image(request: GetImageRequest): GetImageResponse {
        val source = requireWebsite(request.sourceId)
        if (request.url.isEmpty() && request.pageUrl.isEmpty()) throw refused("An image needs a url or a page_url")
        return places.askSourceUnlessBusy(source, "image") {
            askForImage(source, request).use { image ->
                getImageResponse {
                    bytes = readUpToTheLimit(image.body)
                    contentType = image.header("Content-Type") ?: "application/octet-stream"
                }
            }
        }
    }

    private suspend fun askForImage(source: HttpSource, request: GetImageRequest): Response =
        if (request.pageUrl.isEmpty()) {
            askForPageOrCover(source, request.url)
        } else {
            askForPage(source, request)
        }

    private suspend fun askForPage(source: HttpSource, request: GetImageRequest): Response {
        val page = Page(index = 0, url = request.pageUrl, imageUrl = request.url.ifEmpty { null })
        if (page.imageUrl == null) page.imageUrl = source.getImageUrl(page)
        return source.getImage(page)
    }

    private suspend fun askForPageOrCover(source: HttpSource, url: String): Response = try {
        source.getImage(Page(index = 0, imageUrl = url))
    } catch (_: IndexOutOfBoundsException) {
        askForImageThatIsNoPage(source, url)
    }

    private suspend fun askForImageThatIsNoPage(source: HttpSource, url: String): Response =
        source.client.newCall(GET(url, source.headers)).awaitSuccess()

    private fun requireWebsite(sourceId: Long): HttpSource =
        installed.requireSource(sourceId) as? HttpSource ?: throw refused("Source $sourceId is not a website")
}

private fun readUpToTheLimit(image: ResponseBody): ByteString {
    val bytes = ByteString.readFrom(ByteStreams.limit(image.byteStream(), LARGEST_IMAGE_BYTES + 1L))
    check(bytes.size() <= LARGEST_IMAGE_BYTES) { "image is larger than $LARGEST_IMAGE_MB MB" }
    return bytes
}
