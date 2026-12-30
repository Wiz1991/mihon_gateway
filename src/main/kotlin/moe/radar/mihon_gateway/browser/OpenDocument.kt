package moe.radar.mihon_gateway.browser

import com.microsoft.playwright.CDPSession
import com.microsoft.playwright.Page
import moe.radar.mihon_gateway.network.PrivateAddressException
import moe.radar.mihon_gateway.network.PublicSocketFactory
import moe.radar.mihon_gateway.network.ProxyServer
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import xyz.nulldev.androidcompat.webkit.WebDocument
import java.util.Base64

fun Page.openDocument(document: WebDocument, outside: PublicSocketFactory, proxy: ProxyServer?) {
    val body = document.data
    val hasBase = document.url.toHttpUrlOrNull() != null
    if (body != null || document.url.startsWith("data:") || proxy?.login != null) {
        val session = context().newCDPSession(this)
        if (proxy?.login != null) session.answerProxyLogin(proxy)
        val supplied = document.takeIf { hasBase && body != null }
        session.handleRequests(supplied, outside, proxy?.login != null)
    }

    when {
        body == null || hasBase -> navigate(document.url)
        document.mimeType.substringBefore(';').equals("text/html", ignoreCase = true) -> setContent(body)
        else -> navigate("data:${document.mimeType};base64,${encoded(body)}")
    }
}

private fun CDPSession.handleRequests(supplied: WebDocument?, outside: PublicSocketFactory, authenticate: Boolean) {
    var pending = supplied
    on("Fetch.requestPaused") { request ->
        val address = request["request"].asJsonObject["url"].asString.toHttpUrlOrNull()
        val id = request.requestId
        val document = pending
        if (document != null && request["resourceType"].asString == "Document") {
            pending = null
            supply(id, document)
            return@on
        }
        try {
            address?.let { outside.requirePublic(it.host) }
            send("Fetch.continueRequest", json("requestId" to id))
        } catch (_: PrivateAddressException) {
            send("Fetch.failRequest", json("requestId" to id, "errorReason" to "BlockedByClient"))
        }
    }
    send("Fetch.enable", json("handleAuthRequests" to authenticate))
}

private fun CDPSession.supply(id: String, document: WebDocument) {
    val type = mapOf("name" to "Content-Type", "value" to "${document.mimeType}; charset=utf-8")
    val response = json(
        "requestId" to id,
        "responseCode" to 200,
        "responseHeaders" to listOf(type),
        "body" to encoded(requireNotNull(document.data)),
    )
    send("Fetch.fulfillRequest", response)
}

private fun encoded(body: String): String = Base64.getEncoder().encodeToString(body.toByteArray())
