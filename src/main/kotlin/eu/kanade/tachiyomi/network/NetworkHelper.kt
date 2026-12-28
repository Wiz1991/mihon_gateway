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
import moe.radar.mihon_gateway.network.FreshAnswersInterceptor
import moe.radar.mihon_gateway.network.GroupVotesInterceptor
import moe.radar.mihon_gateway.network.OutsideOnly
import moe.radar.mihon_gateway.network.ProxyDown
import moe.radar.mihon_gateway.network.ProxyPool
import moe.radar.mihon_gateway.network.RefusedPageInterceptor
import moe.radar.mihon_gateway.network.RequestedWaitInterceptor
import moe.radar.mihon_gateway.network.SourceProxies
import moe.radar.mihon_gateway.network.dispatcherWithLimitPerHostOnly
import moe.radar.mihon_gateway.network.letJavaAnswerSocksProxies
import moe.radar.mihon_gateway.network.watchProxies
import moe.radar.mihon_gateway.picture.OfflineInterceptor
import moe.radar.mihon_gateway.telemetry.SiteRequestTracing
import okhttp3.Cache
import okhttp3.OkHttpClient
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

class NetworkHelper(
    context: Context,
    val outsideOnly: OutsideOnly = OutsideOnly(),
    longestWaitForABrowserCheck: Duration = 30.seconds,
    webshareFile: Path = Path.of(ApplicationRootDir, "webshare.txt"),
) {
    //    private val preferences: PreferencesHelper by injectLazy()

//    private val cacheDir = File(context.cacheDir, "network_cache")

//    private val cacheSize = 5L * 1024 * 1024 // 5 MiB

    // Tachidesk -->
    val cookieStore = PersistentCookieStore(context)

    init {
        CookieHandler.setDefault(
            CookieManager(cookieStore, CookiePolicy.ACCEPT_ALL),
        )
    }
    // Tachidesk <--

    private val network = GlobalConfigManager.module<NetworkConfigModule>()
    val proxyPool = ProxyPool(network.proxies, network.rotateEvery, outsideOnly, webshareFile)
    val proxies get() = proxyPool.current

    val sourceProxies = SourceProxies(
        context.getSharedPreferences("gateway_proxies", Context.MODE_PRIVATE),
        network.proxyByDefault,
        proxyPool,
    )
    private val screenshots = BrowserScreenshots(network.browserScreenshots)
    private val directCheck = BrowserCheck(cookieStore, outsideOnly, { null }, longestWaitForABrowserCheck, screenshots)
    private val proxyCheck = BrowserCheck(
        cookieStore, outsideOnly,
        { host -> proxies?.firstThatAnswers(host) ?: throw ProxyDown("No proxies configured") },
        longestWaitForABrowserCheck, screenshots,
    )

    private val userAgent =
        MutableStateFlow(
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
        )
    val userAgentFlow = userAgent.asStateFlow()

    fun defaultUserAgentProvider(): String = userAgent.value

    private val baseClientBuilder: OkHttpClient.Builder
        get() {
            val builder =
                OkHttpClient
                    .Builder()
                    .cookieJar(PersistentCookieJar(cookieStore))
                    .dispatcher(dispatcherWithLimitPerHostOnly())
                    .connectTimeout(30, TimeUnit.SECONDS)
                    .readTimeout(30, TimeUnit.SECONDS)
                    .callTimeout(2, TimeUnit.MINUTES)
                    .cache(
                        Cache(
                            directory = Files.createTempDirectory("tachidesk_network_cache").toFile(),
                            maxSize = 5L * 1024 * 1024, // 5 MiB
                        ),
                    ).addInterceptor(UncaughtExceptionInterceptor())
                    .addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))

            val tracing = SiteRequestTracing(proxyPool)
            builder.eventListenerFactory(tracing).addInterceptor(tracing)
            builder.addInterceptor(FreshAnswersInterceptor())
            builder.addInterceptor(GroupVotesInterceptor())
            builder.addInterceptor(OfflineInterceptor())
            builder.addNetworkInterceptor(RequestedWaitInterceptor())

            builder.addInterceptor { chain ->
                val pool = sourceProxies.forCall()
                val route = when {
                    pool != null -> chain.withProxy(null).withProxySelector(pool)
                        .withProxyAuthenticator(pool.passwords)
                        .withSocketFactory(SocketFactory.getDefault())
                    proxies != null -> chain.withProxy(Proxy.NO_PROXY).withSocketFactory(outsideOnly)
                    else -> chain
                }
                route.proceed(chain.request())
            }
            // Extensions find this interceptor by its class when they build their own clients.
            val protection = CloudflareInterceptor(
                userAgent = ::defaultUserAgentProvider,
                passBrowserCheck = if (network.passBrowserChecks) directCheck::pass else null,
                passProxyCheck = if (network.passBrowserChecks) proxyCheck::pass else null,
            )
            builder.addInterceptor(protection)
            builder.addNetworkInterceptor(protection.networkInterceptor)
            builder.addInterceptor(RefusedPageInterceptor())

            if (network.proxies.isNotEmpty()) letJavaAnswerSocksProxies(network.proxies)
            builder.socketFactory(outsideOnly).watchProxies()

            // when (preferences.dohProvider().get()) {
            //     PREF_DOH_CLOUDFLARE -> builder.dohCloudflare()
            //     PREF_DOH_GOOGLE -> builder.dohGoogle()
            //     PREF_DOH_ADGUARD -> builder.dohAdGuard()
            //     PREF_DOH_QUAD9 -> builder.dohQuad9()
            //     PREF_DOH_ALIDNS -> builder.dohAliDNS()
            //     PREF_DOH_DNSPOD -> builder.dohDNSPod()
            //     PREF_DOH_360 -> builder.doh360()
            //     PREF_DOH_QUAD101 -> builder.dohQuad101()
            //     PREF_DOH_MULLVAD -> builder.dohMullvad()
            //     PREF_DOH_CONTROLD -> builder.dohControlD()
            //     PREF_DOH_NJALLA -> builder.dohNajalla()
            //     PREF_DOH_SHECAN -> builder.dohShecan()
            // }

            return builder
        }

//    val client by lazy { baseClientBuilder.cache(Cache(cacheDir, cacheSize)).build() }
    val client by lazy { baseClientBuilder.build() }

    val cloudflareClient by lazy { client }
}
