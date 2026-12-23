package moe.radar.mihon_gateway.service

import com.google.common.io.ByteStreams
import com.google.protobuf.ByteString
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import moe.radar.mihon_gateway.extension.InstalledExtensions
import moe.radar.mihon_gateway.proto.GetImageRequest
import moe.radar.mihon_gateway.proto.GetImageResponse
import moe.radar.mihon_gateway.proto.getImageResponse
import okhttp3.Response
import okhttp3.ResponseBody

private const val LARGEST_IMAGE_MB = 32
private const val LARGEST_IMAGE_BYTES = LARGEST_IMAGE_MB * 1000 * 1000

class PageCalls(private val installed: InstalledExtensions, private val places: SourcePlaces) {
    suspend fun image(request: GetImageRequest): GetImageResponse {
        val source = requireWebsite(request.sourceId)
        return places.askSourceUnlessBusy(source, "image") {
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

    private fun requireWebsite(sourceId: Long): HttpSource =
        installed.requireSource(sourceId) as? HttpSource ?: throw refused("Source $sourceId is not a website")
}

private fun readUpToTheLimit(image: ResponseBody): ByteString {
    val bytes = ByteString.readFrom(ByteStreams.limit(image.byteStream(), LARGEST_IMAGE_BYTES + 1L))
    check(bytes.size() <= LARGEST_IMAGE_BYTES) { "image is larger than $LARGEST_IMAGE_MB MB" }
    return bytes
}
