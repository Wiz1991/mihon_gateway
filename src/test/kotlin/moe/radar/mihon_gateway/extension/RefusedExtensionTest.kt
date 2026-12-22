package moe.radar.mihon_gateway.extension

import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.extension.Release.ASURA
import moe.radar.mihon_gateway.extension.Release.FLAME
import moe.radar.mihon_gateway.extension.Release.NEWER_TRITINIA
import moe.radar.mihon_gateway.extension.Release.TRITINIA
import moe.radar.mihon_gateway.proto.installExtensionRequest
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.failureOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

private val ANOTHER_KEY = "0".repeat(64)

class RefusedExtensionTest : AndroidEnvironmentTest() {
    @JvmField
    @RegisterExtension
    val setup = GatewayWithRepository()

    private suspend fun refusalOf(packageName: String): String {
        val failure = failureOf {
            setup.gateway.service.installExtension(installExtensionRequest { pkgName = packageName })
        }
        assertEquals("REFUSED", failure.reason)
        return failure.message
    }

    private suspend fun assertNotInstalledBecause(expected: String, packageName: String = ASURA.packageName) {
        assertEquals(expected, refusalOf(packageName))
        assertTrue(setup.gateway.installed.all().isEmpty())
        assertEquals(emptySet(), setup.files())
    }

    @Test
    fun `an extension that the repository does not offer is refused`() = runBlocking<Unit> {
        setup.repository.offer(ASURA)
        assertNotInstalledBecause("Extension example.other not found in current repository index", "example.other")
    }

    @Test
    fun `an extension without a JAR is refused`() = runBlocking<Unit> {
        setup.repository.offer(FLAME, jar = null)
        assertNotInstalledBecause(
            "Repository must publish a JVM JAR; the bundled dex converter emits bytecode the JVM rejects",
            FLAME.packageName,
        )
    }

    @Test
    fun `an APK signed with another key is refused`() = runBlocking<Unit> {
        setup.repository.offer(ASURA, signingKey = ANOTHER_KEY)
        assertNotInstalledBecause("APK is not signed by the repository signing key")
    }

    @Test
    fun `a JAR with a class that nobody signed is refused`() = runBlocking<Unit> {
        setup.repository.offer(ASURA, jar = withUnsignedClass(ASURA.jar))
        assertNotInstalledBecause(
            "Repository JAR entry keiyoushi/Smuggled.class is not signed by the repository signing key",
        )
    }

    @Test
    fun `a JAR whose manifest loads code from elsewhere is refused`() = runBlocking<Unit> {
        setup.repository.offer(ASURA, jar = withClassPathToElsewhere(ASURA.jar))
        assertNotInstalledBecause("Repository JAR manifest declares a Class-Path the signature does not cover")
    }

    @Test
    fun `a JAR with nothing but signatures is refused`() = runBlocking<Unit> {
        setup.repository.offer(ASURA, jar = withSignaturesOnly(ASURA.jar))
        assertNotInstalledBecause("Repository JAR has no signed entries")
    }

    @Test
    fun `an APK of another version than the index says is refused`() = runBlocking<Unit> {
        setup.repository.offer(ASURA, versionCode = 106070)
        assertNotInstalledBecause("APK version differs from repository index")
    }

    @Test
    fun `an APK of another extension than the index says is refused`() = runBlocking<Unit> {
        setup.repository.offer(ASURA, packageName = "example.wrong")
        assertNotInstalledBecause(
            "Package name mismatch: expected example.wrong, got ${ASURA.packageName}",
            "example.wrong",
        )
    }

    @Test
    fun `a file above 64 MiB is refused`() = runBlocking<Unit> {
        setup.repository.offer(ASURA, apk = ByteArray(64 * 1024 * 1024 + 1))
        assertNotInstalledBecause("Extension artifact exceeds 64 MiB")
    }

    @Test
    fun `a file that is offered without https is refused`() = runBlocking<Unit> {
        setup.repository.offer(ASURA, apkUrl = "http://mirror.example/a.apk")
        assertNotInstalledBecause("Extension URL must use https: http://mirror.example/a.apk")
    }

    @Test
    fun `a redirect to an address without https is refused`() = runBlocking<Unit> {
        setup.repository.offer(ASURA)
        setup.repository.redirect("/extension.apk", to = "http://mirror.example/a.apk")
        assertNotInstalledBecause("Extension URL must use https: http://mirror.example/a.apk")
    }

    @Test
    fun `an update that is refused leaves the running version alone`() = runBlocking<Unit> {
        setup.install(TRITINIA)
        val before = setup.onlySource()

        setup.repository.offer(NEWER_TRITINIA, jar = TRITINIA.jar)
        val refusal = refusalOf(TRITINIA.packageName)

        assertEquals("Repository JAR was built from a different release than the APK", refusal)
        assertSame(before, setup.onlySource())
        assertEquals(filesOf(TRITINIA), setup.files())
    }

    @Test
    fun `an update signed with another key than the running version is refused`() = runBlocking<Unit> {
        setup.install(TRITINIA)

        setup.repository.offer(NEWER_TRITINIA, signingKey = ANOTHER_KEY)
        val refusal = refusalOf(TRITINIA.packageName)

        assertEquals("Repository rotated the signing key of the installed extension", refusal)
        assertEquals(listOf("1.6.58"), setup.runningVersions())
    }
}
