package moe.radar.mihon_gateway.browser

import com.microsoft.playwright.Page
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit.SECONDS

private const val BOOK = "/api/v1/books/3/pages"
private val READING_PATHS = setOf(BOOK, "$BOOK/1", "$BOOK/2", "$BOOK/3")

class LibraryTab(port: Int) : AutoCloseable {
    private val origin = "http://127.0.0.1:$port"
    private val browser = BrowserSession()
    private val opened = CompletableFuture<Page>()
    private var accepted = false

    data class Answer(val status: Int, val bytes: ByteArray)

    fun open() {
        val allowed = (READING_PATHS + "/library" + "/consent").map { origin + it }.toSet()
        browser.open(use = { tab, _ ->
            tab.context().route("**/*") { route ->
                if (route.request().url() in allowed) route.resume() else route.abort()
            }
            tab.setViewportSize(352, 352)
            tab.setDefaultTimeout(4000.0)
            require(tab.navigate("$origin/library")?.ok() == true)
            opened.complete(tab)
        }, onFailure = { opened.completeExceptionally(it) })
        opened.get(15, SECONDS)
    }

    fun panel(): ByteArray = inLibrary { it.screenshot() }

    fun approve(): Boolean = inLibrary { tab ->
        if (accepted) return@inLibrary false
        val button = tab.locator("#approve")
        if (button.count() != 1 || !button.isEnabled) return@inLibrary false
        val reply = tab.waitForResponse("$origin/consent") { button.click() }
        if (!reply.ok()) return@inLibrary false
        tab.locator("#approved").waitFor()
        accepted = true
        true
    }

    fun read(path: String): Answer {
        require(path in READING_PATHS)
        val page = if (path == BOOK) 0 else path.last().digitToInt()
        return inLibrary { tab ->
            val response = tab.waitForResponse(origin + path) {
                tab.evaluate("page => window.library.read(page)", page)
            }
            Answer(response.status(), response.body())
        }
    }

    fun separateVisit(): Int = inLibrary { tab ->
        val fresh = requireNotNull(tab.context().browser()).newContext()
        try {
            fresh.route("**/*") { route ->
                if (route.request().url() == origin + BOOK) route.resume() else route.abort()
            }
            requireNotNull(fresh.newPage().navigate(origin + BOOK)).status()
        } finally {
            fresh.close()
        }
    }

    private fun <T> inLibrary(action: (Page) -> T): T {
        check(!browser.isClosed && opened.isDone)
        return browser.run {
            val tab = opened.join()
            check(tab.url() == "$origin/library")
            action(tab)
        }
    }

    override fun close() = browser.close()
}
