package moe.radar.mihon_gateway.extension

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import suwayomi.tachidesk.manga.impl.extension.github.ExtensionGithubApi
import suwayomi.tachidesk.manga.impl.extension.github.OnlineExtension
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val KEIYOUSHI_INDEX = "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb"
private val HOW_LONG_GITHUB_LETS_US_CACHE = 5.minutes
private val PAUSE_AFTER_A_FAILURE = 1.minutes
private val LONGEST_DOWNLOAD = 20.seconds

class ExtensionIndex(
    private val url: String = KEIYOUSHI_INDEX,
    private val maxAge: Duration = HOW_LONG_GITHUB_LETS_US_CACHE,
) {
    private val logger = KotlinLogging.logger {}

    @Volatile
    var offers: List<OnlineExtension> = emptyList()
        private set

    @Volatile
    private var readAt: TimeMark? = null

    @Volatile
    private var failedAt: TimeMark? = null

    val hasBeenRead: Boolean get() = readAt != null

    fun find(packageName: String): OnlineExtension? = offers.find { it.pkgName == packageName }

    suspend fun refreshUnlessItJustFailed() {
        if (failedAt.wasWithinTheLast(PAUSE_AFTER_A_FAILURE)) return
        refreshWhenOld()
    }

    suspend fun refreshWhenOld() {
        if (readAt.wasWithinTheLast(maxAge)) return
        try {
            offers = withTimeout(LONGEST_DOWNLOAD) { ExtensionGithubApi.findExtensions(url) }
            readAt = TimeSource.Monotonic.markNow()
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            failedAt = TimeSource.Monotonic.markNow()
            logger.warn(failure) { "Could not read the extension index, going on with the last one" }
        }
    }
}

private fun TimeMark?.wasWithinTheLast(time: Duration): Boolean = this != null && elapsedNow() < time
