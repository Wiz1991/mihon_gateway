package moe.radar.mihon_gateway.network

import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.context.ImplicitContextKeyed
import okhttp3.CacheControl
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.TimeUnit.SECONDS

private val ALWAYS_REVALIDATE = CacheControl.Builder().maxAge(0, SECONDS).build()
private val REVALIDATE_CACHE = ContextKey.named<RevalidateCache>("revalidate cache")

object RevalidateCache : ImplicitContextKeyed {
    override fun storeInContext(context: Context): Context = context.with(REVALIDATE_CACHE, this)
}

class RevalidateCacheInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (Context.current().get(REVALIDATE_CACHE) == null) return chain.proceed(request)
        return chain.proceed(request.newBuilder().cacheControl(ALWAYS_REVALIDATE).build())
    }
}
