package moe.radar.mihon_gateway.extension

import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.evasion.FetchesShieldCookie
import moe.radar.mihon_gateway.evasion.RendersTurnstileItself
import moe.radar.mihon_gateway.extension.Release.NEWER_TRITINIA
import moe.radar.mihon_gateway.extension.Release.TRITINIA
import moe.radar.mihon_gateway.proto.Extension
import moe.radar.mihon_gateway.proto.installExtensionRequest
import moe.radar.mihon_gateway.proto.listExtensionsRequest
import moe.radar.mihon_gateway.proto.updateExtensionRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.FailedCall
import moe.radar.mihon_gateway.test.failureOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HeldBackTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val setup = GatewayWithRepository()

    private val service get() = setup.gateway.service

    private fun offer(release: Release, vararg evasions: KClass<*>) = setup.repository.offer(
        release,
        signingKey = OwnSignature.sha256,
        apk = OwnSignature.onApk(release.apk),
        jar = OwnSignature.onJar(withClasses(release.jar, *evasions)),
    )

    private suspend fun install(accept: Boolean = false) = service.installExtension(
        installExtensionRequest {
            pkgName = TRITINIA.packageName
            acceptCheckEvasion = accept
        },
    )

    private suspend fun update(accept: Boolean = false) = service.updateExtension(
        updateExtensionRequest {
            pkgName = TRITINIA.packageName
            acceptCheckEvasion = accept
        },
    )

    private suspend fun listed(): Extension = service.listExtensions(listExtensionsRequest { }).extensionsList.single()

    @Test
    fun `an update that gets around a check is held back, and the old version goes on running`() = runBlocking<Unit> {
        offer(TRITINIA)
        install()
        val before = setup.onlySource()
        offer(NEWER_TRITINIA, RendersTurnstileItself::class, FetchesShieldCookie::class)

        val failure = failureOf { update() }

        val expected = FailedCall(
            reason = "HELD_BACK",
            message = "Version 1.6.59 gets around checks of the site: turnstile,ignored_refusal",
            metadata = mapOf("held_back_reasons" to "turnstile,ignored_refusal"),
        )
        assertEquals(expected, failure)
        assertSame(before, setup.onlySource())
        assertEquals(listOf("1.6.58"), setup.runningVersions())
        assertTrue(setup.files().containsAll(filesOf(TRITINIA)))
    }

    @Test
    fun `the list says why an update is held back, and that there still is one`() = runBlocking<Unit> {
        offer(TRITINIA)
        install()
        offer(NEWER_TRITINIA, RendersTurnstileItself::class)
        failureOf { update() }

        val tritinia = listed()

        assertEquals(listOf("turnstile"), tritinia.heldBackReasonsList)
        assertEquals(emptyList<String>(), tritinia.checkEvasionsList)
        assertEquals("1.6.58", tritinia.versionName)
        assertTrue(tritinia.hasUpdate)
    }

    @Test
    fun `a first installation is held back as well`() = runBlocking<Unit> {
        offer(TRITINIA, RendersTurnstileItself::class)

        assertEquals("HELD_BACK", failureOf { install() }.reason)

        assertFalse(listed().isInstalled)
        assertEquals(listOf("turnstile"), listed().heldBackReasonsList)
    }

    @Test
    fun `the gateway remembers over a restart what it held back`() = runBlocking<Unit> {
        offer(TRITINIA, RendersTurnstileItself::class, FetchesShieldCookie::class)
        failureOf { install() }

        setup.restart()

        assertEquals(listOf("turnstile", "ignored_refusal"), listed().heldBackReasonsList)
    }

    @Test
    fun `a person can want the version all the same, and the list says what it does`() = runBlocking<Unit> {
        offer(TRITINIA, RendersTurnstileItself::class)
        failureOf { install() }

        install(accept = true)

        assertEquals(emptyList<String>(), listed().heldBackReasonsList)
        assertEquals(listOf("turnstile"), listed().checkEvasionsList)
    }

    @Test
    fun `an update that gets around no more checks than the installed version is installed`() = runBlocking<Unit> {
        offer(TRITINIA, RendersTurnstileItself::class)
        install(accept = true)
        offer(NEWER_TRITINIA, RendersTurnstileItself::class)

        update()

        assertEquals(listOf("1.6.59"), setup.runningVersions())
        assertEquals(listOf("turnstile"), listed().checkEvasionsList)
    }

    @Test
    fun `an update that gets around one more check is held back, only for that one`() = runBlocking<Unit> {
        offer(TRITINIA, RendersTurnstileItself::class)
        install(accept = true)
        offer(NEWER_TRITINIA, RendersTurnstileItself::class, FetchesShieldCookie::class)

        assertEquals("ignored_refusal", failureOf { update() }.metadata["held_back_reasons"])

        assertEquals(listOf("1.6.58"), setup.runningVersions())
        assertEquals(listOf("ignored_refusal"), listed().heldBackReasonsList)
    }

    @Test
    fun `an update that an older gateway held back for nothing new is offered again`() = runBlocking<Unit> {
        offer(TRITINIA, RendersTurnstileItself::class)
        install(accept = true)
        offer(NEWER_TRITINIA, RendersTurnstileItself::class)
        setup.rememberAsHeldBack(NEWER_TRITINIA, "turnstile")

        setup.restart()

        assertEquals(emptyList<String>(), listed().heldBackReasonsList)
        assertTrue(listed().hasUpdate)
    }

    @Test
    fun `an installed version that gets around checks goes on running after a restart, and says so`() = runBlocking<Unit> {
        offer(TRITINIA, FetchesShieldCookie::class)
        install(accept = true)

        setup.restart()

        assertEquals(listOf("1.6.58"), setup.runningVersions())
        assertEquals(listOf("ignored_refusal"), listed().checkEvasionsList)
    }

    @Test
    fun `the next version without such code is installed as always`() = runBlocking<Unit> {
        offer(TRITINIA, RendersTurnstileItself::class)
        failureOf { install() }
        offer(NEWER_TRITINIA)

        assertEquals(emptyList<String>(), listed().heldBackReasonsList)
        install()

        assertEquals(listOf("1.6.59"), setup.runningVersions())
    }
}
