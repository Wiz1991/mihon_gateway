package moe.radar.mihon_gateway.browser

import com.microsoft.playwright.Page
import com.microsoft.playwright.Playwright
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import moe.radar.mihon_gateway.network.ProxyServer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

private const val EVENT_INTERVAL_MS = 50.0

class BrowserSession(
    private val maxLifetime: Duration = 5.minutes,
    private val chooseProxy: () -> ProxyServer? = { null },
    private val userAgent: String? = null,
) {
    @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
    private val browserThread = newSingleThreadContext("browser")
    private val session = Job()

    val isClosed: Boolean get() = session.isCancelled

    fun open(
        use: suspend (Page, ProxyServer?) -> Unit,
        onFailure: suspend (Exception) -> Unit,
    ): Job {
        val life = CoroutineScope(browserThread + session).launch {
            try {
                val proxy = chooseProxy()
                withTimeoutOrNull(maxLifetime) {
                    Playwright.create().use { playwright ->
                        val page = playwright.chromium().openPage(proxy, userAgent)
                        use(page, proxy)
                        while (isActive && !page.isClosed) {
                            page.waitForTimeout(EVENT_INTERVAL_MS)
                            yield()
                        }
                    }
                }
            } catch (failure: Exception) {
                ensureActive()
                onFailure(failure)
            }
        }
        life.invokeOnCompletion { browserThread.close() }
        return life
    }

    fun <T> run(action: () -> T): T = runBlocking(browserThread) { action() }

    fun close() = session.cancel()
}
