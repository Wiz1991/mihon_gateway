package moe.radar.mihon_gateway.picture

import okhttp3.Headers
import okhttp3.Request

private const val BROWSERS_OWN = "sec-"
private val SET_BY_EVERY_CLIENT = setOf(
    "accept",
    "accept-encoding",
    "accept-language",
    "cache-control",
    "connection",
    "content-length",
    "cookie",
    "host",
    "pragma",
    "priority",
    "te",
    "upgrade-insecure-requests",
    "user-agent",
)

fun headersForPhone(sent: Headers): Map<String, String> =
    sent.toMap().filterKeys { !isSetByEveryClient(it.lowercase()) }

fun hasOwnCookies(request: Request): Boolean = request.header("Cookie") != null

private fun isSetByEveryClient(name: String): Boolean = name in SET_BY_EVERY_CLIENT || name.startsWith(BROWSERS_OWN)
