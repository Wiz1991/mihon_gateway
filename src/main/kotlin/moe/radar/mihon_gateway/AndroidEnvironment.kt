package moe.radar.mihon_gateway

import eu.kanade.tachiyomi.App
import eu.kanade.tachiyomi.createAppModule
import moe.radar.mihon_gateway.browser.PlaywrightWebViewFallback
import moe.radar.mihon_gateway.config.NetworkConfigModule
import moe.radar.mihon_gateway.network.PublicSocketFactory
import org.koin.core.context.startKoin
import xyz.nulldev.androidcompat.AndroidCompat
import xyz.nulldev.androidcompat.AndroidCompatInitializer
import xyz.nulldev.androidcompat.androidCompatModule
import xyz.nulldev.ts.config.GlobalConfigManager
import xyz.nulldev.ts.config.configManagerModule
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

fun startAndroidEnvironment(
    publicSockets: PublicSocketFactory = PublicSocketFactory(),
    browserCheckTimeout: Duration = 30.seconds,
) {
    val app = App()
    startKoin { modules(createAppModule(app, publicSockets, browserCheckTimeout), androidCompatModule(), configManagerModule()) }
    AndroidCompatInitializer().init(::PlaywrightWebViewFallback)
    GlobalConfigManager.registerModules(NetworkConfigModule.readFrom(GlobalConfigManager.config))
    AndroidCompat().startApp(app)
}
