package moe.radar.mihon_gateway.telemetry

import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.RecordedTelemetry
import moe.radar.mihon_gateway.test.gatewayWith
import moe.radar.mihon_gateway.test.waitUntil
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import kotlin.test.assertContains
import kotlin.test.assertEquals

class GaugesTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val telemetry = RecordedTelemetry()

    private val gateway = gatewayWith(FakeSource())

    @Test
    fun `every installed extension shows its version, until it is gone`() {
        startGauges(gateway.installed, NoProxies)
        val whileInstalled = telemetry.countsOf("extension.installed")

        gateway.installed.remove("example.fake")

        assertEquals(mapOf(mapOf("extension" to "example.fake", "version" to "1.6.1") to 1L), whileInstalled)
        assertEquals(emptyMap(), telemetry.countsOf("extension.installed"))
    }

    @Test
    fun `every proxy says whether it rests`() {
        val oneRests = object : ProxyUse by NoProxies {
            override fun restsNowByName() = mapOf("a.test:1" to true, "b.test:2" to false)
        }

        startGauges(gateway.installed, oneRests)

        assertEquals(
            mapOf(mapOf("proxy" to "a.test:1") to 1L, mapOf("proxy" to "b.test:2") to 0L),
            telemetry.countsOf("proxy.resting"),
        )
    }

    @Test
    fun `failures to reach a proxy are counted by proxy`() {
        repeat(2) { countFailedProxyConnect("a.test:1") }

        assertEquals(mapOf(mapOf("proxy" to "a.test:1") to 2L), telemetry.countsOf("proxy.connect.failures"))
    }

    @Test
    fun `memory, garbage collection and threads of the JVM are measured`() {
        startGauges(gateway.installed, NoProxies)
        System.gc()

        waitUntil("the garbage collection was measured") { "jvm.gc.duration" in telemetry.metrics.map { it.name } }
        val names = telemetry.metrics.map { it.name }
        val memoryTypes = telemetry.countsOf("jvm.memory.used").keys.map { it["jvm.memory.type"] }.toSet()

        assertContains(names, "jvm.memory.limit")
        assertContains(names, "jvm.thread.count")
        assertEquals(setOf<String?>("heap", "non_heap"), memoryTypes)
    }
}
