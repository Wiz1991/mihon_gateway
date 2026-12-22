package moe.radar.mihon_gateway.browser

import com.microsoft.playwright.BrowserType
import com.microsoft.playwright.BrowserType.LaunchOptions
import com.microsoft.playwright.Page
import moe.radar.mihon_gateway.network.ProxyDown
import moe.radar.mihon_gateway.network.ProxyServer
import java.net.Proxy

private val HEADLESS = listOf("--disable-gpu", "--no-sandbox", "--disable-dev-shm-usage")
private const val NO_WEBRTC_PAST_THE_PROXY = "--force-webrtc-ip-handling-policy=disable_non_proxied_udp"

fun BrowserType.openPage(proxy: ProxyServer?): Page {
    val options = LaunchOptions().setHeadless(true).setArgs(HEADLESS)
    if (proxy != null) options.setProxy(addressForBrowser(proxy)).setArgs(HEADLESS + NO_WEBRTC_PAST_THE_PROXY)
    return launch(options).newContext().newPage()
}

private fun addressForBrowser(proxy: ProxyServer): String = when {
    proxy.type == Proxy.Type.HTTP -> "http://${proxy.name}"
    proxy.login == null -> "socks5://${proxy.name}"
    else -> throw ProxyDown("The browser cannot use proxy ${proxy.name}, because it is SOCKS5 with a password")
}
