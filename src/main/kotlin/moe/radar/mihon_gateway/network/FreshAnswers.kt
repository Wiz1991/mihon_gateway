package moe.radar.mihon_gateway.network

import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.context.ImplicitContextKeyed
import okhttp3.CacheControl
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.TimeUnit.SECONDS

private val ONLY_IF_THE_SITE_SAYS_IT_IS_UNCHANGED = CacheControl.Builder().maxAge(0, SECONDS).build()
private val FRESH_ANSWERS = ContextKey.named<FreshAnswers>("fresh answers")

object FreshAnswers : ImplicitContextKeyed {
    override fun storeInContext(context: Context): Context = context.with(FRESH_ANSWERS, this)
}

class FreshAnswersInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (Context.current().get(FRESH_ANSWERS) == null) return chain.proceed(request)
        return chain.proceed(request.newBuilder().cacheControl(ONLY_IF_THE_SITE_SAYS_IT_IS_UNCHANGED).build())
    }
}
