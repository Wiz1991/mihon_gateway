package moe.radar.mihon_gateway.evasion

import android.app.Application
import android.webkit.WebView
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import java.io.IOException

class ExplainsTheRefusal : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (response.code != 403) return response

        response.close()
        throw IOException("Cloudflare Turnstile or a captcha stopped us, open the site in WebView and solve it")
    }
}

class ShowsTheCheckToThePerson(private val app: Application) {
    fun open(show: (WebView, String) -> Unit) = WebView(app).let {
        it.loadUrl("https://site.example/chapter")
        show(it, "div:has(> input[name=\"cf-turnstile-response\"])")
    }
}

class NoticesTheCheck {
    fun isCheck(page: Document) =
        page.selectFirst("script#anubis_challenge") != null || "wsidchk" in page.html() || page.title() == "vShield"
}

class SignsPicturesAgain(private val sign: (Request) -> Request) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.fragment == null) return chain.proceed(request)

        val response = chain.proceed(request)
        if (response.code != 403) return response

        response.close()
        return chain.proceed(sign(request))
    }
}

class RenewsLogin(private val newToken: () -> String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (response.code != 401 && response.code != 403) return response

        response.close()
        return chain.proceed(request.newBuilder().header("Authorization", newToken()).build())
    }
}

class WaitsWhenAskedTo : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (response.code != 429) return response

        response.close()
        Thread.sleep(1000)
        return chain.proceed(request)
    }
}

class ReadsPagesInBrowser(private val app: Application) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        WebView(app).loadUrl(chain.request().url.toString())
        return chain.proceed(chain.request())
    }
}
