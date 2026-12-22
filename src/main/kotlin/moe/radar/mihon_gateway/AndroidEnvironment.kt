package moe.radar.mihon_gateway

import eu.kanade.tachiyomi.App
import eu.kanade.tachiyomi.createAppModule
import moe.radar.mihon_gateway.config.NetworkConfigModule
import org.koin.core.context.startKoin
import xyz.nulldev.androidcompat.AndroidCompat
import xyz.nulldev.androidcompat.AndroidCompatInitializer
import xyz.nulldev.androidcompat.androidCompatModule
import xyz.nulldev.ts.config.GlobalConfigManager
import xyz.nulldev.ts.config.configManagerModule

fun startAndroidEnvironment() {
    val app = App()
    startKoin { modules(createAppModule(app), androidCompatModule(), configManagerModule()) }
    AndroidCompatInitializer().init()
    GlobalConfigManager.registerModules(NetworkConfigModule.readFrom(GlobalConfigManager.config))
    AndroidCompat().startApp(app)
}
