package moe.radar.mihon_gateway.picture

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.coroutines.Continuation

class PlainPicture(val address: String, val headers: Map<String, String>)

class PlainPictures(private val source: HttpSource, gatewaysClient: OkHttpClient) {
    private val rehearsal by lazy { Rehearsal(source.client, gatewaysClient) }
    private val headersByKind = mutableMapOf<Kind, Map<String, String>?>()
    private val extensionLoadsPicturesItself = loadsPicturesItself(source)

    fun find(page: Page): PlainPicture? {
        val address = page.imageUrl?.toHttpUrlOrNull() ?: return null
        if (extensionLoadsPicturesItself || address.fragment != null) return null

        val headers = rehearsed { headersFor(page, address) } ?: return null
        return PlainPicture(address.toString(), headers)
    }

    private fun headersFor(page: Page, address: HttpUrl): Map<String, String>? {
        val request = source.requestForPicture(page)
        if (!asksOnlyFor(address, request)) return null

        val kind = kindOf(request)
        if (kind !in headersByKind) headersByKind[kind] = rehearsed { headersFor(request) }
        return headersByKind[kind]
    }

    private fun headersFor(request: Request): Map<String, String>? {
        val sent = rehearsal.requestThatGivesTheFinishedPicture(request) ?: return null
        return headersForPhone(sent.headers).takeIf { asksOnlyFor(request.url, sent) && !hasOwnCookies(sent) }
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
    headers = headersForPhone(request.headers),
)

private fun loadsPicturesItself(source: HttpSource): Boolean {
    val getImage = source.javaClass.getMethod("getImage", Page::class.java, Continuation::class.java)
    return getImage.declaringClass != HttpSource::class.java
}

private fun asksOnlyFor(address: HttpUrl, request: Request): Boolean = request.method == "GET" && request.url == address

private fun <T> rehearsed(attempt: () -> T?): T? = try {
    nullWhenItAsksTheSite(attempt)
} catch (outOfMemory: OutOfMemoryError) {
    throw outOfMemory
} catch (_: Throwable) {
    null
}
