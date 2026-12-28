package moe.radar.mihon_gateway.browser

import io.github.oshai.kotlinlogging.KotlinLogging
import xyz.nulldev.ts.config.ApplicationRootDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.listDirectoryEntries

private val logger = KotlinLogging.logger {}

class BrowserScreenshots(
    private val keep: Int,
    private val directory: Path = Path.of(ApplicationRootDir, "browser-checks"),
) {
    // Only the path goes to the log collector. The page itself may contain personal information.
    fun capture(screenshot: () -> ByteArray): Path? {
        if (keep <= 0) return null
        return try {
            save(screenshot())
        } catch (failure: Exception) {
            logger.warn { "Browser screenshot unavailable (${failure.javaClass.simpleName})" }
            null
        }
    }

    @Synchronized
    private fun save(png: ByteArray): Path {
        Files.createDirectories(directory)
        directory.listDirectoryEntries("check-*.png")
            .sortedByDescending { it.getLastModifiedTime() }
            .drop(keep - 1)
            .forEach { Files.deleteIfExists(it) }

        val file = Files.createTempFile(directory, "check-", ".png")
        try {
            return Files.write(file, png)
        } catch (failure: Exception) {
            Files.deleteIfExists(file)
            throw failure
        }
    }
}
