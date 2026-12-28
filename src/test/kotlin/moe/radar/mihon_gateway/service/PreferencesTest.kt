package moe.radar.mihon_gateway.service

import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.Gateway
import moe.radar.mihon_gateway.proto.GetSourcePreferencesResponse
import moe.radar.mihon_gateway.proto.SetSourcePreferenceRequest
import moe.radar.mihon_gateway.proto.SetSourcePreferenceRequestKt
import moe.radar.mihon_gateway.proto.SourcePreference
import moe.radar.mihon_gateway.proto.checkBoxPreference
import moe.radar.mihon_gateway.proto.editTextPreference
import moe.radar.mihon_gateway.proto.getSourcePreferencesRequest
import moe.radar.mihon_gateway.proto.listPreference
import moe.radar.mihon_gateway.proto.multiSelectListPreference
import moe.radar.mihon_gateway.proto.setSourcePreferenceRequest
import moe.radar.mihon_gateway.proto.sourcePreference
import moe.radar.mihon_gateway.proto.stringList
import moe.radar.mihon_gateway.proto.switchPreference
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.SourceWithPreferences
import moe.radar.mihon_gateway.test.failureOf
import moe.radar.mihon_gateway.test.gatewayWith
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

private val ADDRESS = sourcePreference {
    key = "address"
    title = "Address"
    visible = true
    editTextPreference = editTextPreference { currentValue = "https://example.com" }
}
private val HIDE_PAID = sourcePreference {
    key = "hide_paid"
    title = "Hide paid chapters"
    visible = true
    switchPreference = switchPreference { currentValue = false }
}
private val SMALL_COVERS = sourcePreference {
    key = "small_covers"
    title = "Small covers"
    visible = true
    checkBoxPreference = checkBoxPreference { currentValue = true }
}
private val QUALITY = sourcePreference {
    key = "quality"
    title = "Quality"
    visible = true
    listPreference = listPreference {
        currentValue = "s"
        entries += listOf("Small", "Large")
        entryValues += listOf("s", "l")
    }
}
private val LANGUAGES = sourcePreference {
    key = "languages"
    title = "Languages"
    visible = true
    multiSelectListPreference = multiSelectListPreference {
        currentValue += "en"
        entries += listOf("English", "French")
        entryValues += listOf("en", "fr")
    }
}

private val PROXY = sourcePreference {
    key = "gateway_proxy_rotation"
    title = "Proxy rotation"
    summary = "No proxies"
    visible = true
    switchPreference = switchPreference { currentValue = false }
}
private val AS_AT_THE_START = listOf(PROXY, ADDRESS, HIDE_PAID, SMALL_COVERS, QUALITY, LANGUAGES)
private val ALL_CHANGED = listOf(
    PROXY,
    ADDRESS.toBuilder().apply { editTextPreferenceBuilder.currentValue = "https://mirror.example" }.build(),
    HIDE_PAID.toBuilder().apply { switchPreferenceBuilder.currentValue = true }.build(),
    SMALL_COVERS.toBuilder().apply { checkBoxPreferenceBuilder.currentValue = false }.build(),
    QUALITY.toBuilder().apply { listPreferenceBuilder.currentValue = "l" }.build(),
    LANGUAGES.toBuilder().apply { multiSelectListPreferenceBuilder.addCurrentValue("fr") }.build(),
)

class PreferencesTest : AndroidEnvironmentTest() {
    private lateinit var gateway: Gateway
    private lateinit var source: SourceWithPreferences

    @BeforeEach
    fun startWithoutStoredPreferences() {
        SourceWithPreferences.forgetPreferences()
        source = SourceWithPreferences()
        gateway = gatewayWith(source)
    }

    private suspend fun preferences(): List<SourcePreference> =
        gateway.service.getSourcePreferences(getSourcePreferencesRequest { sourceId = source.id }).preferencesList

    private fun change(key: String, value: SetSourcePreferenceRequestKt.Dsl.() -> Unit): SetSourcePreferenceRequest =
        setSourcePreferenceRequest { sourceId = source.id; this.key = key; value() }

    @Test
    fun `every kind of preference is shown with its value and its choices`() = runBlocking<Unit> {
        assertEquals(AS_AT_THE_START, preferences())
    }

    private suspend fun changeAll(): GetSourcePreferencesResponse {
        val changes = listOf(
            change("address") { stringValue = "https://mirror.example" },
            change("hide_paid") { boolValue = true },
            change("small_covers") { boolValue = false },
            change("quality") { stringValue = "l" },
            change("languages") { stringListValue = stringList { values += listOf("en", "fr") } },
        )
        return changes.map { gateway.service.setSourcePreference(it) }.last()
    }

    @Test
    fun `changed preferences are kept`() = runBlocking<Unit> {
        val lastAnswer = changeAll()

        assertEquals(ALL_CHANGED, preferences())
        assertEquals(ALL_CHANGED, lastAnswer.preferencesList)
    }

    @Test
    fun `a source starts anew with a changed preference`() = runBlocking<Unit> {
        gateway.service.setSourcePreference(change("address") { stringValue = "https://mirror.example" })

        val restarted = gateway.installed.findSource(source.id) as SourceWithPreferences

        assertNotSame(source, restarted)
        assertEquals("https://mirror.example", restarted.baseUrl)
    }

    @Test
    fun `a value that does not fit is refused, and nothing changes`() = runBlocking<Unit> {
        class Case(val request: SetSourcePreferenceRequest, val because: String)
        val cases = listOf(
            Case(change("colour") { boolValue = true }, "there is no such preference"),
            Case(change("hide_paid") { stringValue = "yes" }, "a switch does not take text"),
            Case(change("hide_paid") { }, "no value came with it"),
            Case(change("quality") { stringValue = "xl" }, "it is not one of the choices"),
            Case(change("address") { stringValue = "https://" }, "the extension itself does not accept it"),
            Case(change("address") { stringValue = "http://example.com" }, "the extension cannot start with it"),
        )
        for (case in cases) {
            val failure = failureOf { gateway.service.setSourcePreference(case.request) }

            assertEquals("REFUSED", failure.reason, case.because)
            assertEquals(AS_AT_THE_START, preferences(), case.because)
            assertSame(source, gateway.installed.findSource(source.id), case.because)
        }
    }

    @Test
    fun `a value that the extension cannot start with is refused in its words, and nothing changes`() = runBlocking<Unit> {
        changeAll()

        val address = failureOf { gateway.service.setSourcePreference(change("address") { stringValue = "mirror" }) }
        val languages = failureOf {
            gateway.service.setSourcePreference(change("languages") { stringListValue = stringList { } })
        }

        assertEquals("The address needs https", address.message)
        assertEquals("Choose a language", languages.message)
        assertEquals(ALL_CHANGED, preferences())
    }
}
