package moe.radar.mihon_gateway.browser

import android.webkit.WebView
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.Bridge
import moe.radar.mihon_gateway.test.onMainThread
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import xyz.nulldev.androidcompat.androidimpl.CustomContext
import xyz.nulldev.androidcompat.webkit.LocalStorageManager
import kotlin.test.assertEquals

private const val SITE = "https://example.com"
private const val OTHER_SITE = "https://other.com"

class WebViewWithoutPageTest : AndroidEnvironmentTest() {
    @AfterEach
    fun forgetWhatIsStored() = listOf(SITE, OTHER_SITE).forEach(LocalStorageManager::clear)

    private fun webViewAt(site: String) =
        WebView(CustomContext()).apply { loadDataWithBaseURL("$site/page?q=1", "", "text/html", "utf-8", null) }

    private fun WebView.answerTo(script: String): String {
        lateinit var answer: String
        evaluateJavascript(script) { answer = it }
        return answer
    }

    private fun inFunction(script: String) = "(function() { return $script; })()"

    @Test
    fun `a script in the page reads what was stored for its site`() = onMainThread {
        class Case(val script: String, val answer: String, val because: String)
        val cases = listOf(
            Case("localStorage.getItem('token')", "\"abc\"", "this is how most extensions ask"),
            Case("window.localStorage.getItem('token')", "\"abc\"", "window is the same thing"),
            Case(inFunction("localStorage.getItem('token')"), "\"abc\"", "a whole script can ask too"),
            Case("localStorage.getItem('missing')", "null", "nothing was stored"),
            Case(inFunction("localStorage.getItem('missing')"), "null", "nothing was stored"),
        )
        LocalStorageManager.setItem(SITE, "token", "abc")
        for (case in cases) {
            assertEquals(case.answer, webViewAt(SITE).answerTo(case.script), "${case.script}: ${case.because}")
        }
    }

    @Test
    fun `a script in the page stores and removes`() = onMainThread {
        val direct = { script: String -> script }
        for (form in listOf(direct, ::inFunction)) {
            val webView = webViewAt(SITE)

            webView.answerTo(form("localStorage.setItem('token', 'abc')"))
            assertEquals(mapOf("token" to "abc"), LocalStorageManager.getAllItems(SITE))

            webView.answerTo(form("localStorage.removeItem('token')"))
            assertEquals(emptyMap(), LocalStorageManager.getAllItems(SITE))
        }
    }

    @Test
    fun `a script that clears the storage clears it for its own site only`() = onMainThread {
        LocalStorageManager.setItem(SITE, "token", "abc")
        LocalStorageManager.setItem(OTHER_SITE, "token", "xyz")

        webViewAt(SITE).answerTo("localStorage.clear()")

        assertEquals(emptyMap(), LocalStorageManager.getAllItems(SITE))
        assertEquals(mapOf("token" to "xyz"), LocalStorageManager.getAllItems(OTHER_SITE))
    }

    @Test
    fun `the answer to a script is JSON`() = onMainThread {
        class Case(val script: String, val answer: String, val because: String)
        val cases = listOf(
            Case("40 + 2", "42", "a number stands for itself"),
            Case("'hello'", "\"hello\"", "text has quotes"),
            Case("'a\\n\\t\"\\\\'", "\"a\\n\\t\\\"\\\\\"", "special characters are escaped"),
            Case("true", "true", "a boolean stands for itself"),
            Case("null", "null", "nothing is null"),
            Case("this is not a script", "null", "a broken script has no answer"),
        )
        for (case in cases) {
            assertEquals(case.answer, webViewAt(SITE).answerTo(case.script), "${case.script}: ${case.because}")
        }
    }

    @Test
    fun `a script can call the extension and gets its answer`() = onMainThread {
        val bridge = Bridge()
        val webView = webViewAt(SITE).apply { addJavascriptInterface(bridge, "Android") }

        webView.answerTo("Android.remember('chapter', 7, true)")

        assertEquals("\"chapter 7 true\"", webView.answerTo("Android.lastRemembered()"))
    }
}
