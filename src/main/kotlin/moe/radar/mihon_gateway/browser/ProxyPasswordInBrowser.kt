package moe.radar.mihon_gateway.browser

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.microsoft.playwright.CDPSession
import moe.radar.mihon_gateway.network.Login
import moe.radar.mihon_gateway.network.ProxyDown
import moe.radar.mihon_gateway.network.ProxyServer

private val gson = Gson()
private val DEFAULT_RESPONSE = mapOf("response" to "Default")

fun CDPSession.answerProxyLogin(proxy: ProxyServer) {
    val login = requireNotNull(proxy.login)
    val requestsWithPassword = mutableSetOf<String>()
    on("Fetch.authRequired") {
        if (it["authChallenge"].asJsonObject["source"].asString != "Proxy") {
            respond(it.requestId, DEFAULT_RESPONSE)
        } else {
            if (!requestsWithPassword.add(it.requestId)) throw ProxyDown("Proxy ${proxy.name} refused our password")
            respond(it.requestId, passwordOf(login))
        }
    }
}

internal val JsonObject.requestId: String get() = get("requestId").asString

private fun CDPSession.respond(requestId: String, response: Map<String, String>) =
    send("Fetch.continueWithAuth", json("requestId" to requestId, "authChallengeResponse" to response))

private fun passwordOf(login: Login) =
    mapOf("response" to "ProvideCredentials", "username" to login.user, "password" to login.password)

internal fun json(vararg fields: Pair<String, Any>): JsonObject = gson.toJsonTree(mapOf(*fields)).asJsonObject
