package moe.radar.mihon_gateway.browser

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.microsoft.playwright.CDPSession
import moe.radar.mihon_gateway.network.Login
import moe.radar.mihon_gateway.network.ProxyDown
import moe.radar.mihon_gateway.network.ProxyServer

private val gson = Gson()
private val AS_WITHOUT_US = mapOf("response" to "Default")

fun CDPSession.givePasswordOnlyTo(proxy: ProxyServer) {
    val login = requireNotNull(proxy.login)
    val requestsWithPassword = mutableSetOf<String>()
    on("Fetch.authRequired") {
        if (it["authChallenge"].asJsonObject["source"].asString != "Proxy") {
            answer(it.requestId, AS_WITHOUT_US)
        } else {
            if (!requestsWithPassword.add(it.requestId)) throw ProxyDown("Proxy ${proxy.name} refused our password")
            answer(it.requestId, passwordOf(login))
        }
    }
}

internal val JsonObject.requestId: String get() = get("requestId").asString

private fun CDPSession.answer(requestId: String, answer: Map<String, String>) =
    send("Fetch.continueWithAuth", json("requestId" to requestId, "authChallengeResponse" to answer))

private fun passwordOf(login: Login) =
    mapOf("response" to "ProvideCredentials", "username" to login.user, "password" to login.password)

internal fun json(vararg fields: Pair<String, Any>): JsonObject = gson.toJsonTree(mapOf(*fields)).asJsonObject
