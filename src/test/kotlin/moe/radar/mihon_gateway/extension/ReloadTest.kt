package moe.radar.mihon_gateway.extension

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.radar.mihon_gateway.proto.listSourcesRequest
import moe.radar.mihon_gateway.proto.uninstallExtensionRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.RunningServer
import moe.radar.mihon_gateway.test.gatewayWith
import moe.radar.mihon_gateway.test.installFake
import moe.radar.mihon_gateway.test.waitUntilHeldUpOrDone
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class ReloadTest : AndroidEnvironmentTest() {
    @TempDir
    lateinit var folder: File

    private val isStarting = CountDownLatch(1)
    private val mayGoOn = CountDownLatch(1)

    class SourceWithSlowStart : FakeSource() {
        init {
            whileStarting()
        }

        companion object {
            var whileStarting: () -> Unit = {}
        }
    }

    class FactoryWithoutSources : SourceFactory {
        override fun createSources(): List<Source> = emptyList()
    }

    @AfterEach
    fun startFastAgain() {
        SourceWithSlowStart.whileStarting = {}
    }

    private fun startSlowly(source: FakeSource, installer: ExtensionInstaller): Thread {
        SourceWithSlowStart.whileStarting = {
            isStarting.countDown()
            mayGoOn.await(20, SECONDS)
        }
        val reload = thread { installer.recreateSourcesWithNewPreferences(source.id) }
        assertTrue(isStarting.await(10, SECONDS))
        return reload
    }

    @Test
    fun `an extension that is removed while it starts anew stays removed`() {
        val source = SourceWithSlowStart()
        val gateway = gatewayWith(source, folder = folder)

        val reload = startSlowly(source, gateway.installer)
        val removal = thread { gateway.installer.uninstallIfPresent("example.fake") }
        waitUntilHeldUpOrDone(removal)
        mayGoOn.countDown()
        listOf(reload, removal).forEach { it.join() }

        assertEquals(0, gateway.installed.all().size)
    }

    @Test
    fun `while an extension starts anew its removal waits, and other calls are answered`() = runBlocking<Unit> {
        val source = SourceWithSlowStart()
        val gateway = gatewayWith(source, folder = folder)

        RunningServer(gateway).use { server ->
            val reload = startSlowly(source, gateway.installer)
            val removal = async(start = UNDISPATCHED) {
                server.calls.uninstallExtension(uninstallExtensionRequest { pkgName = "example.fake" })
            }
            val listed = withTimeout(10.seconds) { server.calls.listSources(listSourcesRequest { }) }
            assertEquals(1, listed.sourcesCount)
            assertFalse(removal.isCompleted)

            mayGoOn.countDown()
            removal.await()
            reload.join()
        }
    }

    @Test
    fun `an extension that offers no source any more goes on with those it had`() {
        val source = FakeSource()
        val gateway = gatewayWith(source, folder = folder)
        gateway.installFake(source, sourceOrFactory = FactoryWithoutSources::class.java)

        val failure = assertFailsWith<IllegalArgumentException> {
            gateway.installer.recreateSourcesWithNewPreferences(source.id)
        }

        assertEquals("Extension has no sources", failure.message)
        assertSame(source, gateway.installed.findSource(source.id))
    }
}
