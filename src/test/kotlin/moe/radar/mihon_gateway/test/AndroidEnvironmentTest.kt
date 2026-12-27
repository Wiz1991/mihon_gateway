package moe.radar.mihon_gateway.test

import moe.radar.mihon_gateway.network.OutsideOnly
import moe.radar.mihon_gateway.network.isInside
import moe.radar.mihon_gateway.startAndroidEnvironment
import org.junit.jupiter.api.BeforeAll
import org.koin.core.context.GlobalContext
import org.koin.test.KoinTest
import kotlin.time.Duration.Companion.seconds

val outsideExceptThisMachine = OutsideOnly { isInside(it) && !it.isLoopbackAddress }

abstract class AndroidEnvironmentTest : KoinTest {
    companion object {
        @BeforeAll
        @JvmStatic
        fun startOnce() {
            if (GlobalContext.getOrNull() == null) startAndroidEnvironment(outsideExceptThisMachine, longestWaitForABrowserCheck = 2.seconds)
        }
    }
}
