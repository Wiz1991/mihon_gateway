package moe.radar.mihon_gateway.browser

import okhttp3.Cookie
import com.microsoft.playwright.options.Cookie as BrowserCookie

fun toBrowser(cookie: Cookie): BrowserCookie = BrowserCookie(cookie.name, cookie.value)
    .setDomain(if (cookie.hostOnly) cookie.domain else ".${cookie.domain}")
    .setPath(cookie.path)
    .setSecure(cookie.secure)
    .setHttpOnly(cookie.httpOnly)
    .apply { if (cookie.persistent) setExpires((cookie.expiresAt / 1000).toDouble()) }

fun fromBrowser(cookie: BrowserCookie): Cookie = Cookie.Builder()
    .name(cookie.name)
    .value(cookie.value)
    .apply {
        val host = requireNotNull(cookie.domain)
        if (host.startsWith('.')) domain(host.removePrefix(".")) else hostOnlyDomain(host)
    }
    .path(requireNotNull(cookie.path))
    .apply {
        val seconds = requireNotNull(cookie.expires)
        if (seconds >= 0) expiresAt((seconds * 1000).toLong())
        if (requireNotNull(cookie.secure)) secure()
        if (requireNotNull(cookie.httpOnly)) httpOnly()
    }
    .build()
