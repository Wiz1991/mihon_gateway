package moe.radar.mihon_gateway.extension

import moe.radar.mihon_gateway.state.StatelessState
import moe.radar.mihon_gateway.test.BaseTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Repository bookkeeping that needs no network. Fetching, installing and loading extensions are
 * covered offline against captured artifacts in InstallationTest.
 */
@DisplayName("ExtensionManager Tests")
class ExtensionManagerTest : BaseTest() {

    @BeforeEach
    fun setup() {
        // Clear state before each test
        StatelessState.clear()
    }

    // ==================== Extension Repo Management ====================

    @Test
    @DisplayName("listRepos returns default keiyoushi repo")
    fun testListReposDefault() {
        val repos = ExtensionManager.listRepos()
        assertEquals(1, repos.size)
        assertEquals(
            "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb",
            repos[0]
        )
    }

    @Test
    @DisplayName("addRepo adds a new repo and returns updated list")
    fun testAddRepo() {
        val customUrl = "https://example.com/extensions/repo/index.min.json"
        val repos = ExtensionManager.addRepo(customUrl)

        assertEquals(2, repos.size)
        assertTrue(repos.contains(customUrl))
        assertTrue(repos.contains("https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb"))
    }

    @Test
    @DisplayName("addRepo is idempotent for duplicate URLs")
    fun testAddRepoDuplicate() {
        val customUrl = "https://example.com/extensions/repo/index.min.json"
        val first = ExtensionManager.addRepo(customUrl)
        val second = ExtensionManager.addRepo(customUrl)

        assertEquals(first, second)
        assertEquals(2, second.size)
    }

    @Test
    @DisplayName("addRepo invalidates extension list cache")
    fun testAddRepoInvalidatesCache() {
        // Populate cache
        StatelessState.updateExtensionListCache(emptyList())
        assertTrue(StatelessState.isExtensionListCacheValid())

        // Adding a repo should invalidate
        ExtensionManager.addRepo("https://example.com/repo/index.min.json")
        assertFalse(StatelessState.isExtensionListCacheValid())
    }

    @Test
    @DisplayName("removeRepo removes a repo")
    fun testRemoveRepo() {
        val customUrl = "https://example.com/extensions/repo/index.min.json"
        ExtensionManager.addRepo(customUrl)
        assertEquals(2, ExtensionManager.listRepos().size)

        ExtensionManager.removeRepo(customUrl)
        assertEquals(1, ExtensionManager.listRepos().size)
        assertFalse(ExtensionManager.listRepos().contains(customUrl))
    }

    @Test
    @DisplayName("removeRepo allows removing default keiyoushi repo")
    fun testRemoveDefaultRepo() {
        val defaultUrl = "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb"
        ExtensionManager.removeRepo(defaultUrl)

        assertTrue(ExtensionManager.listRepos().isEmpty())
    }

    @Test
    @DisplayName("removeRepo invalidates extension list cache")
    fun testRemoveRepoInvalidatesCache() {
        val customUrl = "https://example.com/repo/index.min.json"
        ExtensionManager.addRepo(customUrl)

        // Populate cache
        StatelessState.updateExtensionListCache(emptyList())
        assertTrue(StatelessState.isExtensionListCacheValid())

        // Removing a repo should invalidate
        ExtensionManager.removeRepo(customUrl)
        assertFalse(StatelessState.isExtensionListCacheValid())
    }

    @Test
    @DisplayName("removeRepo is no-op for non-existent URL")
    fun testRemoveRepoNonExistent() {
        val before = ExtensionManager.listRepos()
        ExtensionManager.removeRepo("https://nonexistent.example.com/index.min.json")
        assertEquals(before, ExtensionManager.listRepos())
    }

    @Test
    @DisplayName("reloadExtensionSources throws for unknown package")
    fun testReloadExtensionSourcesUnknownPackage() {
        assertFailsWith<IllegalArgumentException> {
            ExtensionManager.reloadExtensionSources("com.fake.nonexistent")
        }
    }
}
