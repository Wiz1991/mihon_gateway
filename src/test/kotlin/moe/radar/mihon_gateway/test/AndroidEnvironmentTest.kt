package moe.radar.mihon_gateway.test

import moe.radar.mihon_gateway.startAndroidEnvironment
import org.junit.jupiter.api.BeforeAll
import org.koin.core.context.GlobalContext
import org.koin.test.KoinTest

abstract class AndroidEnvironmentTest : KoinTest {
    companion object {
        @BeforeAll
        @JvmStatic
        fun startOnce() {
            if (GlobalContext.getOrNull() == null) startAndroidEnvironment()
        }
    }
}
