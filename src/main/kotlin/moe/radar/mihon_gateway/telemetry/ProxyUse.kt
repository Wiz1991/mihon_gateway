package moe.radar.mihon_gateway.telemetry

import io.opentelemetry.api.common.Attributes
import java.net.Proxy

const val NO_PROXY = "none"

interface ProxyUse {
    fun nameOf(proxy: Proxy): String?

    fun restsNowByName(): Map<String, Boolean>
}

object NoProxies : ProxyUse {
    override fun nameOf(proxy: Proxy) = null

    override fun restsNowByName() = emptyMap<String, Boolean>()
}

fun countFailedProxyConnect(name: String) =
    Telemetry.instruments.failedProxyConnects.add(1, Attributes.of(Label.proxy, name))
