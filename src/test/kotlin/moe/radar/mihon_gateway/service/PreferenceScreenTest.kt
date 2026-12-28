package moe.radar.mihon_gateway.service

import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.sourcePreferences
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.Gateway
import moe.radar.mihon_gateway.proto.getSourcePreferencesRequest
import moe.radar.mihon_gateway.proto.setSourcePreferenceRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FailedCall
import moe.radar.mihon_gateway.test.FakeSource
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.gatewayWith
import moe.radar.mihon_gateway.test.waitUntilHeldUpOrDone
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PreferenceScreenTest : AndroidEnvironmentTest() {
    class SourceWithAddress : FakeSource(), ConfigurableSource {
        override fun setupPreferenceScreen(screen: PreferenceScreen) {
            screen.addPreference(EditTextPreference(screen.context).apply {
                key = "address"
                setOnPreferenceChangeListener { _, address -> accepts(address as String) }
            })
        }

        companion object {
            lateinit var accepts: (address: String) -> Boolean
        }
    }

    private val source = SourceWithAddress()
    private val gateway = gatewayWith(source)
    private val stored = source.sourcePreferences()

    @BeforeEach
    fun forgetPreferences() = stored.edit().clear().apply()

    private suspend fun changeAddress(address: String) {
        gateway.service.setSourcePreference(
            setSourcePreferenceRequest { sourceId = source.id; key = "address"; stringValue = address },
        )
    }

    private suspend fun shownKeys(gateway: Gateway, id: Long): List<String> =
        gateway.service.getSourcePreferences(getSourcePreferencesRequest { sourceId = id })
            .preferencesList.map { it.key }

    private suspend fun failureToShow(source: FakeSource): FailedCall =
        failureOf { shownKeys(gatewayWith(source), source.id) }

    private fun sourceWhoseScreen(fill: (PreferenceScreen) -> Unit) = object : FakeSource(), ConfigurableSource {
        override fun setupPreferenceScreen(screen: PreferenceScreen) = fill(screen)
    }

    @Test
    fun `what the extension stores for itself while it refuses a value is kept`() = runBlocking<Unit> {
        SourceWithAddress.accepts = {
            stored.edit().putString("login", "secret").apply()
            false
        }

        val failure = failureOf { changeAddress("https://mirror.example") }

        assertEquals("REFUSED", failure.reason)
        assertEquals(mapOf("login" to "secret"), stored.all.toMap())
    }

    @Test
    fun `a value that is refused late does not undo one that was accepted meanwhile`() {
        val isAsked = CountDownLatch(1)
        val mayRefuse = CountDownLatch(1)
        SourceWithAddress.accepts = { address ->
            if (address == "refused") {
                isAsked.countDown()
                mayRefuse.await(20, SECONDS)
            }
            address != "refused"
        }

        val refused = thread { runBlocking { failureOf { changeAddress("refused") } } }
        assertTrue(isAsked.await(10, SECONDS))
        val accepted = thread { runBlocking { changeAddress("accepted") } }
        waitUntilHeldUpOrDone(accepted)
        mayRefuse.countDown()
        listOf(refused, accepted).forEach { it.join() }

        assertEquals(mapOf("address" to "accepted"), stored.all.toMap())
    }

    @Test
    fun `a preference of an extension that is removed meanwhile is refused`() = runBlocking<Unit> {
        SourceWithAddress.accepts = { gateway.installed.remove("example.fake") != null }

        val failure = failureOf { changeAddress("https://mirror.example") }

        assertEquals("REFUSED", failure.reason)
        assertEquals("Source ${source.id} is not installed", failure.message)
    }

    @Test
    fun `a preference that nobody could change through us is not shown`() = runBlocking<Unit> {
        val source = sourceWhoseScreen { screen ->
            screen.addPreference(SwitchPreferenceCompat(screen.context).apply { key = "hide_paid" })
            screen.addPreference(SwitchPreferenceCompat(screen.context).apply { title = "A switch without a key" })
            screen.addPreference(Preference(screen.context).apply { key = "a kind without a value" })
        }

        assertEquals(listOf("gateway_proxy_rotation", "hide_paid"), shownKeys(gatewayWith(source), source.id))
    }

    @Test
    fun `preferences that the extension cannot show here are unreadable`() = runBlocking<Unit> {
        val failure = failureToShow(sourceWhoseScreen { throw NoClassDefFoundError("android/widget/SeekBar") })

        assertEquals("UNREADABLE", failure.reason)
        assertEquals("Fake site: android/widget/SeekBar", failure.message)
    }

    @Test
    fun `a source without extension preferences still has the gateway proxy switch`() = runBlocking<Unit> {
        val source = FakeSource()
        assertEquals(listOf("gateway_proxy_rotation"), shownKeys(gatewayWith(source), source.id))
    }
}
