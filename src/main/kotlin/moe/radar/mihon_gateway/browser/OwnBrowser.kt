package moe.radar.mihon_gateway.browser

import com.microsoft.playwright.BrowserContext
import com.microsoft.playwright.BrowserType.LaunchOptions
import com.microsoft.playwright.Playwright
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

private val HEADLESS = LaunchOptions()
    .setHeadless(true)
    .setArgs(listOf("--disable-gpu", "--no-sandbox", "--disable-dev-shm-usage"))

class OwnBrowser(private val longestLife: Duration = 5.minutes) {
    @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
    private val onlyThreadThatMayUseIt = newSingleThreadContext("browser")
    private val untilClosed = Job()

    val isClosed: Boolean get() = untilClosed.isCancelled

    fun open(use: suspend (BrowserContext) -> Unit, onFailure: suspend (Exception) -> Unit) {
        val life = CoroutineScope(onlyThreadThatMayUseIt + untilClosed).launch {
            try {
                withTimeoutOrNull(longestLife) {
                    Playwright.create().use { playwright ->
                        use(playwright.chromium().launch(HEADLESS).newContext())
                        awaitCancellation()
                    }
                }
            } catch (failure: Exception) {
                ensureActive()
                onFailure(failure)
            }
        }
        life.invokeOnCompletion { onlyThreadThatMayUseIt.close() }
    }

    fun <T> ask(question: () -> T): T = runBlocking(onlyThreadThatMayUseIt) { question() }

    fun close() = untilClosed.cancel()
}
