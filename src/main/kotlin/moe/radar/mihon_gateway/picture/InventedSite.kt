package moe.radar.mihon_gateway.picture

import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8
import okio.ForwardingSource
import okio.buffer

private val JPEG = "image/jpeg".toMediaType()
private val PICTURE = "an invented picture".encodeUtf8()

class InventedSite : Interceptor {
    private val asked = mutableListOf<Request>()
    private val picture = InventedPicture()

    val onlyRequest: Request? get() = asked.singleOrNull()

    override fun intercept(chain: Interceptor.Chain): Response {
        asked += chain.request()
        val withoutBody = Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", JPEG.toString())
            .build()
        return withoutBody.newBuilder().networkResponse(withoutBody).body(picture).build()
    }

    fun arrivedUntouched(answer: Response): Boolean =
        !picture.wasLookedAt && answer.isSuccessful && answer.body.byteString() == PICTURE
}

private class InventedPicture : ResponseBody() {
    var wasLookedAt = false
        private set

    private val content = object : ForwardingSource(Buffer().write(PICTURE)) {
        override fun read(sink: Buffer, byteCount: Long): Long {
            wasLookedAt = true
            return super.read(sink, byteCount)
        }
    }.buffer()

    override fun contentType(): MediaType = JPEG

    override fun contentLength(): Long = PICTURE.size.toLong()

    override fun source(): BufferedSource = content
}
