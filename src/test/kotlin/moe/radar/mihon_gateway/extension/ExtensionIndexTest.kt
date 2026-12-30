package moe.radar.mihon_gateway.extension

import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.extension.Release.ASURA
import moe.radar.mihon_gateway.extension.Release.FLAME
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.hours

class ExtensionIndexTest : AndroidEnvironmentTest() {
    private val repository = FakeRepository()
    private val index = ExtensionIndex(repository.indexUrl, maxAge = 1.hours)

    @AfterEach
    fun stop() = repository.close()

    private fun offered(): List<String> = index.offers.map { it.pkgName }

    @Test
    fun `an index that is young enough is not read again`() = runBlocking<Unit> {
        repository.offer(ASURA)
        index.refreshIfStale()

        repository.offer(FLAME)
        index.refreshIfStale()

        assertEquals(listOf(ASURA.packageName), offered())
    }

    @Test
    fun `after a failure the list does not wait for the repository again, but an installation does`() = runBlocking<Unit> {
        index.refreshUnlessJustFailed()
        repository.offer(ASURA)

        index.refreshUnlessJustFailed()
        assertEquals(emptyList(), offered())

        index.refreshIfStale()
        assertEquals(listOf(ASURA.packageName), offered())
    }
}
