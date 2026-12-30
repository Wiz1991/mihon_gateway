package moe.radar.mihon_gateway.network

import okhttp3.HttpUrl
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val REST_DURATIONS = listOf(1.minutes, 5.minutes, 15.minutes)

class ProxyRotation(val proxies: List<ProxyServer>, val rotateEvery: Duration?) {
    private class Start(val proxy: ProxyServer, val at: Instant)

    private class Rest(val timesInARow: Int, val until: Instant)

    private val starts = mutableMapOf<String, Start>()
    private val rests = mutableMapOf<ProxyServer, Rest>()

    @Synchronized
    fun proxyFor(host: String, now: Instant): ProxyServer? {
        val available = proxies - resting(now)
        if (available.isEmpty()) return null
        val start = starts.getOrPut(siteOf(host)) { Start(withFewestSites(available, now), now) }
        return proxyNow(start, available, now)
    }

    @Synchronized
    fun resting(now: Instant): List<ProxyServer> = proxies.filter { proxy ->
        val rest = rests[proxy]
        rest != null && now < rest.until
    }

    @Synchronized
    fun markUnreachable(proxy: ProxyServer, now: Instant) {
        if (proxy in resting(now)) return
        val times = rests[proxy]?.timesInARow ?: 0
        val length = REST_DURATIONS.getOrElse(times) { REST_DURATIONS.last() }
        rests[proxy] = Rest(times + 1, now + length)
    }

    @Synchronized
    fun markReachable(proxy: ProxyServer) {
        rests.remove(proxy)
    }

    private fun withFewestSites(available: List<ProxyServer>, now: Instant): ProxyServer {
        val inUse = starts.values.map { start -> proxyNow(start, available, now) }
        return available.minBy { proxy -> inUse.count { it == proxy } }
    }

    private fun proxyNow(start: Start, available: List<ProxyServer>, now: Instant): ProxyServer {
        val moves = if (rotateEvery == null) 0 else ((now - start.at) / rotateEvery).toInt()
        val turn = proxies.indexOf(start.proxy) + moves
        val fromThereOn = proxies.indices.map { proxies[(turn + it).mod(proxies.size)] }
        return fromThereOn.first { it in available }
    }
}

private fun siteOf(host: String): String =
    HttpUrl.Builder().scheme("https").host(host).build().topPrivateDomain() ?: host
