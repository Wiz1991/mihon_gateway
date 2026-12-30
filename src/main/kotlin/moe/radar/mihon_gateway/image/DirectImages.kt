package moe.radar.mihon_gateway.image

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.coroutines.Continuation

class DirectImage(val address: String, val headers: Map<String, String>)

class DirectImages(private val source: HttpSource, gatewayClient: OkHttpClient) {
    private val dryRun by lazy { DryRun(source.client, gatewayClient) }
    private val headersByKind = mutableMapOf<Kind, Map<String, String>?>()
    private val extensionOverridesGetImage = overridesGetImage(source)

    fun find(page: Page): DirectImage? {
        val address = page.imageUrl?.toHttpUrlOrNull() ?: return null
        if (extensionOverridesGetImage || address.fragment != null) return null

        val headers = dryRunOrNull { headersFor(page, address) } ?: return null
        return DirectImage(address.toString(), headers)
    }

    private fun headersFor(page: Page, address: HttpUrl): Map<String, String>? {
        val request = source.requestForImage(page)
        if (!asksOnlyFor(address, request)) return null

        val kind = kindOf(request)
        if (kind !in headersByKind) headersByKind[kind] = dryRunOrNull { headersFor(request) }
        return headersByKind[kind]
    }

    private fun headersFor(request: Request): Map<String, String>? {
        val sent = dryRun.findRequestForUnchangedImage(request) ?: return null
        return headersForReader(sent.headers).takeIf { asksOnlyFor(request.url, sent) && !hasOwnCookies(sent) }
    }
}

private data class Kind(
    val host: String,
    val fileEnding: String,
    val queryNames: Set<String>,
    val headers: Map<String, String>,
)

private fun kindOf(request: Request) = Kind(
    host = request.url.host,
    fileEnding = request.url.pathSegments.last().substringAfterLast('.', ""),
    queryNames = request.url.queryParameterNames,
    headers = headersForReader(request.headers),
)

private fun overridesGetImage(source: HttpSource): Boolean {
    val getImage = source.javaClass.getMethod("getImage", Page::class.java, Continuation::class.java)
    return getImage.declaringClass != HttpSource::class.java
}

private fun asksOnlyFor(address: HttpUrl, request: Request): Boolean = request.method == "GET" && request.url == address

private fun <T> dryRunOrNull(attempt: () -> T?): T? = try {
    nullIfSiteIsRequested(attempt)
} catch (outOfMemory: OutOfMemoryError) {
    throw outOfMemory
} catch (_: Throwable) {
    null
}
