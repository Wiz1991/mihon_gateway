package moe.radar.mihon_gateway.test

import moe.radar.mihon_gateway.network.PublicSocketFactory
import moe.radar.mihon_gateway.network.isPrivateAddress
import moe.radar.mihon_gateway.startAndroidEnvironment
import org.junit.jupiter.api.BeforeAll
import org.koin.core.context.GlobalContext
import org.koin.test.KoinTest
import kotlin.time.Duration.Companion.seconds

val publicOrLocalSockets = PublicSocketFactory { isPrivateAddress(it) && !it.isLoopbackAddress }

abstract class AndroidEnvironmentTest : KoinTest {
    companion object {
        @BeforeAll
        @JvmStatic
        fun startOnce() {
            if (GlobalContext.getOrNull() == null) startAndroidEnvironment(publicOrLocalSockets, browserCheckTimeout = 2.seconds)
        }
    }
}
