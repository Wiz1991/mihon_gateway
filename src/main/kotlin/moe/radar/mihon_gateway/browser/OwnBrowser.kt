package moe.radar.mihon_gateway.browser

import com.microsoft.playwright.Page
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
import moe.radar.mihon_gateway.network.ProxyServer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

class OwnBrowser(
    private val longestLife: Duration = 5.minutes,
    private val chooseProxy: () -> ProxyServer? = { null },
) {
    @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
    private val onlyThreadThatMayUseIt = newSingleThreadContext("browser")
    private val untilClosed = Job()

    val isClosed: Boolean get() = untilClosed.isCancelled

    fun open(use: suspend (Page) -> Unit, onFailure: suspend (Exception) -> Unit) {
        val life = CoroutineScope(onlyThreadThatMayUseIt + untilClosed).launch {
            try {
                val proxy = chooseProxy()
                withTimeoutOrNull(longestLife) {
                    Playwright.create().use { playwright ->
                        val page = playwright.chromium().openPage(proxy)
                        page.givePasswordOnlyTo(proxy) { use(page) }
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
