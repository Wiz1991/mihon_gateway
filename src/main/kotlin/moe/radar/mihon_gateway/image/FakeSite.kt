package moe.radar.mihon_gateway.image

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
private val IMAGE = "a fake image".encodeUtf8()

class FakeSite : Interceptor {
    private val requests = mutableListOf<Request>()
    private val image = FakeImage()

    val onlyRequest: Request? get() = requests.singleOrNull()

    override fun intercept(chain: Interceptor.Chain): Response {
        requests += chain.request()
        val withoutBody = Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", JPEG.toString())
            .build()
        return withoutBody.newBuilder().networkResponse(withoutBody).body(image).build()
    }

    fun isUnchanged(response: Response): Boolean =
        !image.wasRead && response.isSuccessful && response.body.byteString() == IMAGE
}

private class FakeImage : ResponseBody() {
    var wasRead = false
        private set

    private val content = object : ForwardingSource(Buffer().write(IMAGE)) {
        override fun read(sink: Buffer, byteCount: Long): Long {
            wasRead = true
            return super.read(sink, byteCount)
        }
    }.buffer()

    override fun contentType(): MediaType = JPEG

    override fun contentLength(): Long = IMAGE.size.toLong()

    override fun source(): BufferedSource = content
}
