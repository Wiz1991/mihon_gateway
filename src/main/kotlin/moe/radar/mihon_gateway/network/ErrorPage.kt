package moe.radar.mihon_gateway.network

import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.context.ImplicitContextKeyed
import okhttp3.Interceptor
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.IOException

private const val MAX_BYTES_READ = 64L * 1024
private const val MAX_TITLE_LENGTH = 200
private const val MAX_TEXT_LENGTH = 1_000
private val READABLE_TYPES = listOf("html", "xml", "json", "plain")
private val INTERNET_ADDRESS = Regex("""\b\d{1,3}(\.\d{1,3}){3}\b|\b(?:[0-9a-fA-F]{1,4}:){2,7}(?::?[0-9a-fA-F]{1,4}){1,7}\b""")
private val ERROR_PAGE_OF_SOURCE_CALL = ContextKey.named<ErrorPage>("refused page")

class ErrorPage : ImplicitContextKeyed {
    private data class Page(val httpStatus: Int, val title: String, val text: String)

    @Volatile
    private var latest: Page? = null

    override fun storeInContext(context: Context): Context = context.with(ERROR_PAGE_OF_SOURCE_CALL, this)

    fun note(refusal: Response) {
        val page = readStart(refusal)?.let(Jsoup::parse)
        latest = Page(refusal.code, shorten(page?.title(), MAX_TITLE_LENGTH), shorten(page?.body()?.text(), MAX_TEXT_LENGTH))
    }

    fun describe(httpStatus: Int?): Map<String, String> {
        val page = latest?.takeIf { it.httpStatus == httpStatus } ?: return emptyMap()
        return mapOf("page_title" to page.title, "page_text" to page.text).filterValues(String::isNotEmpty)
    }

    private fun readStart(refusal: Response): String? {
        val isCompressed = refusal.header("Content-Encoding") != null
        val type = refusal.body.contentType()?.subtype.orEmpty()
        if (isCompressed || READABLE_TYPES.none(type::contains)) return null
        return try {
            refusal.peekBody(MAX_BYTES_READ).string()
        } catch (_: IOException) {
            null
        }
    }

    private fun shorten(words: String?, longest: Int): String =
        words.orEmpty().replace(INTERNET_ADDRESS, "…").take(longest)
}

class ErrorPageInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(chain.request()).also(::noteErrorPage)
}

// A response that is thrown away before it reaches ErrorPageInterceptor, such as a challenge that CloudflareInterceptor closes.
fun noteErrorPage(response: Response) {
    if (!response.isSuccessful) Context.current().get(ERROR_PAGE_OF_SOURCE_CALL)?.note(response)
}
