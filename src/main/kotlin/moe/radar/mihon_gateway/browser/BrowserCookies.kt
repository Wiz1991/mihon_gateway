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
    .domain(cookie.domain.removePrefix("."))
    .path(cookie.path)
    .expiresAt(if (cookie.expires > 0) (cookie.expires * 1000).toLong() else Long.MAX_VALUE)
    .apply {
        if (cookie.secure) secure()
        if (cookie.httpOnly) httpOnly()
    }
    .build()
