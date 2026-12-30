package eu.kanade.tachiyomi.network

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import android.content.Context
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.radar.mihon_gateway.browser.BrowserCheck
import moe.radar.mihon_gateway.browser.BrowserScreenshots
import moe.radar.mihon_gateway.config.NetworkConfigModule
import moe.radar.mihon_gateway.network.RevalidateCacheInterceptor
import moe.radar.mihon_gateway.network.GroupVotesInterceptor
import moe.radar.mihon_gateway.network.PublicSocketFactory
import moe.radar.mihon_gateway.network.ProxyDown
import moe.radar.mihon_gateway.network.ProxyPool
import moe.radar.mihon_gateway.network.ErrorPageInterceptor
import moe.radar.mihon_gateway.network.RetryAfterInterceptor
import moe.radar.mihon_gateway.network.SourceProxies
import moe.radar.mihon_gateway.network.dispatcherWithLimitPerHostOnly
import moe.radar.mihon_gateway.network.registerSocksPasswords
import moe.radar.mihon_gateway.network.watchProxies
import moe.radar.mihon_gateway.image.OfflineInterceptor
import moe.radar.mihon_gateway.telemetry.SiteRequestTracing
import okhttp3.Cache
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import xyz.nulldev.ts.config.ApplicationRootDir
import xyz.nulldev.ts.config.GlobalConfigManager
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val CACHE_BYTES = 5L * 1024 * 1024

class NetworkHelper(
    context: Context,
    val publicSockets: PublicSocketFactory = PublicSocketFactory(),
    browserCheckTimeout: Duration = 30.seconds,
    webshareFile: Path = Path.of(ApplicationRootDir, "webshare.txt"),
) {
    val cookieStore = PersistentCookieStore(context)

    init {
        CookieHandler.setDefault(
            CookieManager(cookieStore, CookiePolicy.ACCEPT_ALL),
        )
    }

    private val network = GlobalConfigManager.module<NetworkConfigModule>()
    val proxyPool = ProxyPool(network.proxies, network.rotateEvery, publicSockets, webshareFile)
    val proxies get() = proxyPool.current

    val sourceProxies = SourceProxies(
        context.getSharedPreferences("gateway_proxies", Context.MODE_PRIVATE),
        network.proxyByDefault,
        proxyPool,
    )
    private val screenshots = BrowserScreenshots(network.browserScreenshots)
    private val directCheck = BrowserCheck(cookieStore, publicSockets, { null }, browserCheckTimeout, screenshots)
    private val proxyCheck = BrowserCheck(
        cookieStore, publicSockets,
        { host -> proxies?.findReachableProxy(host) ?: throw ProxyDown("No proxies configured") },
        browserCheckTimeout, screenshots,
    )

    private val userAgent =
        MutableStateFlow(
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
        )
    val userAgentFlow = userAgent.asStateFlow()

    fun defaultUserAgentProvider(): String = userAgent.value

    val client by lazy { createClient() }

    val cloudflareClient by lazy { client }

    private fun createClient(): OkHttpClient {
        if (network.proxies.isNotEmpty()) registerSocksPasswords(network.proxies)
        val tracing = SiteRequestTracing(proxyPool)
        val cloudflare = createCloudflareInterceptor()

        return OkHttpClient.Builder()
            .cookieJar(PersistentCookieJar(cookieStore))
            .dispatcher(dispatcherWithLimitPerHostOnly())
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(2, TimeUnit.MINUTES)
            .cache(Cache(directory = Files.createTempDirectory("tachidesk_network_cache").toFile(), maxSize = CACHE_BYTES))
            .eventListenerFactory(tracing)
            .addInterceptor(UncaughtExceptionInterceptor())
            .addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))
            .addInterceptor(tracing)
            .addInterceptor(RevalidateCacheInterceptor())
            .addInterceptor(GroupVotesInterceptor())
            .addInterceptor(OfflineInterceptor())
            .addInterceptor(::proceedOnRouteOfSource)
            .addInterceptor(cloudflare)
            .addInterceptor(ErrorPageInterceptor())
            .addNetworkInterceptor(RetryAfterInterceptor())
            .addNetworkInterceptor(cloudflare.networkInterceptor)
            .socketFactory(publicSockets)
            .watchProxies()
            .build()
    }

    // Extensions find this interceptor by its class when they build their own clients.
    private fun createCloudflareInterceptor() = CloudflareInterceptor(
        userAgent = ::defaultUserAgentProvider,
        passBrowserCheck = if (network.passBrowserChecks) directCheck::pass else null,
        passProxyCheck = if (network.passBrowserChecks) proxyCheck::pass else null,
    )

    private fun proceedOnRouteOfSource(chain: Interceptor.Chain): Response {
        val pool = sourceProxies.forCall()
        val route = when {
            pool != null -> chain.withProxy(null).withProxySelector(pool)
                .withProxyAuthenticator(pool.passwords)
                .withSocketFactory(SocketFactory.getDefault())
            proxies != null -> chain.withProxy(Proxy.NO_PROXY).withSocketFactory(publicSockets)
            else -> chain
        }
        return route.proceed(chain.request())
    }
}
