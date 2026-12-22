package moe.radar.mihon_gateway

import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.RunningServer
import moe.radar.mihon_gateway.test.gatewayWith
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals

private const val PORT_WHERE_NOBODY_LISTENS = 1
private const val WELL = 0
private const val NOT_WELL = 1

class HealthcheckScriptTest : AndroidEnvironmentTest() {
    @TempDir
    lateinit var folder: File

    private val kills get() = File(folder, "kills").takeIf { it.exists() }?.readLines().orEmpty()

    @BeforeEach
    fun writeDownKillsInsteadOfKilling() {
        File(folder, "pkill").apply {
            writeText("#!/bin/sh\necho \"\$@\" >> '$folder/kills'\n")
            setExecutable(true)
        }
    }

    private fun check(port: Int): Int = ProcessBuilder("sh", "healthcheck.sh")
        .apply {
            environment()["GRPC_PORT"] = port.toString()
            environment()["TMPDIR"] = folder.path
            environment()["PATH"] = "$folder:${System.getenv("PATH")}"
        }
        .start()
        .waitFor()

    @Test
    fun `a gateway is well once it serves`() {
        val gateway = gatewayWith(FakeSource(), folder = File(folder, "extensions").apply { mkdirs() })

        RunningServer(gateway).use { server ->
            val whileItLoads = check(server.port)
            gateway.loadExtensions()

            assertEquals(listOf(NOT_WELL, WELL), listOf(whileItLoads, check(server.port)))
        }
    }

    @Test
    fun `after ten silent checks in a row the gateway is ended, once`() {
        repeat(9) { check(PORT_WHERE_NOBODY_LISTENS) }
        assertEquals(emptyList(), kills)

        repeat(2) { assertEquals(NOT_WELL, check(PORT_WHERE_NOBODY_LISTENS)) }

        assertEquals(listOf("-KILL -f /lib/mihon_gateway-"), kills)
    }

    @Test
    fun `one good answer forgives the silent checks before it`() {
        val gateway = gatewayWith(FakeSource(), folder = File(folder, "extensions").apply { mkdirs() })
        gateway.loadExtensions()

        repeat(9) { check(PORT_WHERE_NOBODY_LISTENS) }
        RunningServer(gateway).use { check(it.port) }
        repeat(9) { check(PORT_WHERE_NOBODY_LISTENS) }

        assertEquals(emptyList(), kills)
    }
}
