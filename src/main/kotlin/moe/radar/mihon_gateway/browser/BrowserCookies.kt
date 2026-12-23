package moe.radar.mihon_gateway.browser

import okhttp3.Cookie
import com.microsoft.playwright.options.Cookie as BrowserCookie

fun toBrowser(cookie: Cookie): BrowserCookie = BrowserCookie(cookie.name, cookie.value)
    .setDomain(cookie.domain)
    .setPath(cookie.path)
    .setSecure(cookie.secure)
    .setHttpOnly(cookie.httpOnly)
    .apply { if (cookie.persistent) setExpires((cookie.expiresAt / 1000).toDouble()) }

fun fromBrowser(cookie: BrowserCookie): Cookie = Cookie.Builder()
    .name(cookie.name)
    .value(cookie.value)
    .domain(requireNotNull(cookie.domain).removePrefix("."))
    .path(requireNotNull(cookie.path))
    .apply {
        val seconds = requireNotNull(cookie.expires)
        expiresAt(if (seconds > 0) (seconds * 1000).toLong() else Long.MAX_VALUE)
        if (requireNotNull(cookie.secure)) secure()
        if (requireNotNull(cookie.httpOnly)) httpOnly()
    }
    .build()
