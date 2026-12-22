package moe.radar.mihon_gateway.browser

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.microsoft.playwright.CDPSession
import com.microsoft.playwright.Page
import moe.radar.mihon_gateway.network.Login
import moe.radar.mihon_gateway.network.ProxyDown
import moe.radar.mihon_gateway.network.ProxyServer

private val PAUSE_DOCUMENTS =
    json("handleAuthRequests" to true, "patterns" to listOf(mapOf("resourceType" to "Document")))
private val AS_WITHOUT_US = mapOf("response" to "Default")

suspend fun Page.givePasswordOnlyTo(proxy: ProxyServer?, whileItLoads: suspend () -> Unit) {
    val login = proxy?.login ?: return whileItLoads()
    val devTools = context().newCDPSession(this)
    val requestsWithPassword = mutableSetOf<String>()
    devTools.on("Fetch.requestPaused") { devTools.send("Fetch.continueRequest", json("requestId" to it.requestId)) }
    devTools.on("Fetch.authRequired") {
        if (it["authChallenge"].asJsonObject["source"].asString != "Proxy") {
            devTools.answer(it.requestId, AS_WITHOUT_US)
        } else {
            if (!requestsWithPassword.add(it.requestId)) throw ProxyDown("Proxy ${proxy.name} refused our password")
            devTools.answer(it.requestId, passwordOf(login))
        }
    }
    devTools.send("Fetch.enable", PAUSE_DOCUMENTS)
    whileItLoads()
    devTools.detach()
}

private val JsonObject.requestId: String get() = get("requestId").asString

private fun CDPSession.answer(requestId: String, answer: Map<String, String>) =
    send("Fetch.continueWithAuth", json("requestId" to requestId, "authChallengeResponse" to answer))

private fun passwordOf(login: Login) =
    mapOf("response" to "ProvideCredentials", "username" to login.user, "password" to login.password)

private fun json(vararg fields: Pair<String, Any>): JsonObject = Gson().toJsonTree(mapOf(*fields)).asJsonObject
