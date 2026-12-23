package moe.radar.mihon_gateway.evasion

import android.app.Application
import android.webkit.WebView
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

private const val SITE = "https://site.example"

class RendersTurnstileItself(private val app: Application) {
    fun token(siteKey: String) = WebView(app).loadDataWithBaseURL(
        SITE,
        """<script src="https://challenges.cloudflare.com/turnstile/v0/api.js?onload=ready"></script>
        <script>function ready() { turnstile.render('#check', { sitekey: '$siteKey' }) }</script>""",
        "text/html",
        "utf-8",
        null,
    )
}

class SendsTurnstileAnswer {
    fun answer(token: String) = FormBody.Builder().add("cf-turnstile-response", token).build()
}

class PaysCaptchaService(private val client: OkHttpClient) {
    fun solve(task: String): Response =
        client.newCall(Request.Builder().url("https://api.capsolver.com/createTask?task=$task").build()).execute()
}

class SolvesCaptchaInOwnPage(private val app: Application) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (response.code != 403 || "captcha_required" !in response.peekBody(1000).string()) return response

        response.close()
        WebView(app).loadUrl("$SITE/solver")
        return chain.proceed(request.newBuilder().header("X-Hint", "phone").build())
    }
}

class AnswersAnubis(private val client: OkHttpClient) {
    fun pass(answer: String): Response =
        client.newCall(Request.Builder().url("$SITE/.within.website/x/cmd/anubis/api/pass-challenge?$answer").build()).execute()
}

class ProvesItsWork {
    fun answer(challenge: String, solve: (String) -> Int) =
        FormBody.Builder().add("challenge", challenge).add("nonce", solve(challenge).toString()).build()
}

class AnswersWebShield {
    fun answer(sum: Int, page: String) = FormBody.Builder().add("wsidchk", sum.toString()).add("pdata", page).build()
}

class PassesCheckInBrowser(private val app: Application) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (response.request.url.encodedPath != "/are-you-human") return response

        response.close()
        letBrowserPass()
        return chain.proceed(chain.request())
    }

    private fun letBrowserPass() = synchronized(this) { WebView(app).loadUrl(SITE) }
}

class FetchesShieldCookie : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (response.code != 403) return response

        response.close()
        chain.proceed(Request.Builder().url(SITE).build()).close()
        return chain.proceed(request)
    }
}

class KeepsAskingWhenRefused : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        repeat(5) {
            val response = chain.proceed(request)
            if (response.code != 403) return response
            response.close()
        }
        throw IOException("Refused five times")
    }
}

class DisguisesAfterRefusal : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (response.code != 403) return response

        response.close()
        return chain.proceed(request.newBuilder().header("User-Agent", "Another browser").build())
    }
}

class MakesUpClearance {
    fun cookie(value: String) = Cookie.Builder().name("cf_clearance").value(value).domain("site.example").build()
}
