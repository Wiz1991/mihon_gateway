package moe.radar.mihon_gateway.browser

import com.microsoft.playwright.Browser
import com.microsoft.playwright.BrowserType
import com.microsoft.playwright.BrowserType.LaunchOptions
import com.microsoft.playwright.Page
import moe.radar.mihon_gateway.network.ProxyDown
import moe.radar.mihon_gateway.network.ProxyServer
import java.net.Proxy

private val HEADLESS = listOf("--disable-gpu", "--no-sandbox", "--disable-dev-shm-usage")
private const val NO_WEBRTC_PAST_THE_PROXY = "--force-webrtc-ip-handling-policy=disable_non_proxied_udp"
private val CHROME_VERSION = Regex("""(?:Headless)?Chrome/([0-9]+)""")

// Chromium shows its own user agent, with "HeadlessChrome" in it, unless the caller says which one OkHttp sends.
fun BrowserType.openPage(proxy: ProxyServer?, userAgent: String? = null): Page {
    val options = LaunchOptions().setHeadless(true).setArgs(HEADLESS)
    if (proxy != null) options.setProxy(addressForBrowser(proxy)).setArgs(HEADLESS + NO_WEBRTC_PAST_THE_PROXY)
    val ofTheContext = Browser.NewContextOptions()
    if (userAgent != null) ofTheContext.setUserAgent(userAgent)
    return launch(options).newContext(ofTheContext).newPage().also { page -> userAgent?.let(page::agreeWithUserAgent) }
}

// Chromium also tells each site, in its client hints, that it is headless and which system it runs on, whatever its user agent says.
// So they say what the user agent says.
private fun Page.agreeWithUserAgent(userAgent: String) {
    val major = CHROME_VERSION.find(userAgent)?.groupValues?.get(1) ?: return
    val system = when {
        "Windows" in userAgent -> System("Windows", "15.0.0", "Win32", "x86", mobile = false)
        "Mac OS X" in userAgent -> System("macOS", "14.5.0", "MacIntel", "x86", mobile = false)
        "Android" in userAgent -> System("Android", "13.0.0", "Linux armv81l", "", mobile = true)
        "iPhone" in userAgent -> System("iOS", "17.5", "iPhone", "", mobile = true)
        "iPad" in userAgent -> System("iPadOS", "17.5", "iPad", "", mobile = true)
        else -> System("Linux", "", "Linux x86_64", "x86", mobile = false)
    }
    val chrome = mapOf("brand" to "Chromium", "version" to major)
    val other = mapOf("brand" to "Not;A=Brand", "version" to "24")
    val hints = mapOf(
        "brands" to listOf(other, chrome),
        "fullVersionList" to listOf(other, mapOf("brand" to "Chromium", "version" to "$major.0.0.0")),
        "fullVersion" to "$major.0.0.0",
        "platform" to system.name,
        "platformVersion" to system.version,
        "architecture" to system.architecture,
        "model" to "",
        "mobile" to system.mobile,
        "bitness" to "64",
        "wow64" to false,
    )
    context().newCDPSession(this).send(
        "Network.setUserAgentOverride",
        json("userAgent" to userAgent, "acceptLanguage" to "en-US,en", "platform" to system.ofJavascript, "userAgentMetadata" to hints),
    )
}

private data class System(val name: String, val version: String, val ofJavascript: String, val architecture: String, val mobile: Boolean)

private fun addressForBrowser(proxy: ProxyServer): String = when {
    proxy.type == Proxy.Type.HTTP -> "http://${proxy.name}"
    proxy.login == null -> "socks5://${proxy.name}"
    else -> throw ProxyDown("The browser cannot use proxy ${proxy.name}, because it is SOCKS5 with a password")
}
