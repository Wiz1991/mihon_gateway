package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.network.PersistentCookieStore
import moe.radar.mihon_gateway.proto.ClearCookiesRequest
import moe.radar.mihon_gateway.proto.CookieData
import moe.radar.mihon_gateway.proto.GetCookiesRequest
import moe.radar.mihon_gateway.proto.GetCookiesResponse
import moe.radar.mihon_gateway.proto.SetCookiesRequest
import moe.radar.mihon_gateway.proto.getCookiesResponse
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.URI

class CookieCalls(private val cookieStore: PersistentCookieStore) {
    fun setCookies(request: SetCookiesRequest) {
        val site = parseUrl(request.url)
        cookieStore.addAll(site, request.cookiesList.map { toCookie(it, site) })
    }

    fun getCookies(request: GetCookiesRequest): GetCookiesResponse {
        val sentToSite = cookieStore.forHost(parseUrl(request.url).host)
        return getCookiesResponse { cookies += sentToSite.map { toProto(it) } }
    }

    fun clearCookies(request: ClearCookiesRequest) {
        if (request.url.isEmpty()) {
            cookieStore.removeAll()
            return
        }
        val domainsSentToSite = cookieStore.forHost(parseUrl(request.url).host).map { it.domain }.distinct()
        domainsSentToSite.forEach { cookieStore.remove(URI("https://$it")) }
    }
}

private fun parseUrl(url: String): HttpUrl = try {
    url.toHttpUrl()
} catch (e: IllegalArgumentException) {
    throw refused("Not a web address: $url", e)
}

private fun toCookie(from: CookieData, site: HttpUrl): Cookie = try {
    Cookie.Builder()
        .name(from.name)
        .value(from.value)
        .domain(from.domain.removePrefix(".").ifEmpty { site.host })
        .path(from.path.ifEmpty { "/" })
        .expiresAt(if (from.expiresAt > 0) from.expiresAt else Long.MAX_VALUE)
        .apply {
            if (from.secure) secure()
            if (from.httpOnly) httpOnly()
        }
        .build()
} catch (e: IllegalArgumentException) {
    throw refused("Not a cookie: '${from.name}', ${e.message}", e)
}
