package moe.radar.mihon_gateway.picture

import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.context.ImplicitContextKeyed
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

private val OFFLINE = ContextKey.named<Offline>("offline")

fun <T> nullWhenItAsksTheSite(attempt: () -> T?): T? {
    val offline = Offline()
    val result = offline.makeCurrent().use { attempt() }
    return result.takeUnless { offline.refusedRequests }
}

class Offline : ImplicitContextKeyed {
    @Volatile
    var firstAddress: HttpUrl? = null
        private set

    val refusedRequests: Boolean get() = firstAddress != null

    override fun storeInContext(context: Context): Context = context.with(OFFLINE, this)

    fun refuse(request: Request): Nothing {
        if (firstAddress == null) firstAddress = request.url
        throw IOException("Only a rehearsal, so the site is not asked")
    }
}

class OfflineInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        Context.current().get(OFFLINE)?.refuse(chain.request())
        return chain.proceed(chain.request())
    }
}
