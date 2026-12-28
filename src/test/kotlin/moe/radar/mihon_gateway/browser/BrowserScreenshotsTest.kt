package moe.radar.mihon_gateway.browser

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createFile
import kotlin.io.path.listDirectoryEntries
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.fail

class BrowserScreenshotsTest {
    @Test
    fun `zero skips the browser and the disk`(@TempDir directory: Path) {
        assertNull(BrowserScreenshots(0, directory).capture { fail("unexpected capture") })
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    @Test
    fun `the limit counts earlier runs and leaves other files alone`(@TempDir directory: Path) {
        val other = directory.resolve("other.png").createFile()
        assertNotNull(BrowserScreenshots(1, directory).capture { byteArrayOf(1) })
        val last = assertNotNull(BrowserScreenshots(1, directory).capture { byteArrayOf(2) })
        assertEquals(setOf(other, last), directory.listDirectoryEntries().toSet())
    }

    @Test
    fun `browser and disk errors leave the original failure alone`(@TempDir directory: Path) {
        assertNull(BrowserScreenshots(1, directory).capture { error("page closed") })
        val file = directory.resolve("file").createFile()
        assertNull(BrowserScreenshots(1, file).capture { byteArrayOf(1) })
    }
}
