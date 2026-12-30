package moe.radar.mihon_gateway.network

import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.context.ImplicitContextKeyed
import okhttp3.Interceptor
import okhttp3.Response
import java.time.Duration
import java.time.Instant

private const val RETRY_AFTER = "Retry-After"
private const val MAX_WAIT_SECONDS = 24L * 60 * 60
private val RETRY_AFTER_OF_SOURCE_CALL = ContextKey.named<RetryAfter>("requested wait")

class RetryAfter : ImplicitContextKeyed {
    @Volatile
    var seconds: Long? = null
        private set

    override fun storeInContext(context: Context): Context = context.with(RETRY_AFTER_OF_SOURCE_CALL, this)

    fun note(refusal: Response) {
        val wait = refusal.header(RETRY_AFTER)?.toLongOrNull() ?: secondsUntilDate(refusal) ?: return
        if (wait > 0) seconds = minOf(wait, MAX_WAIT_SECONDS)
    }

    private fun secondsUntilDate(refusal: Response): Long? {
        val end = refusal.headers.getDate(RETRY_AFTER)?.toInstant() ?: return null
        return Duration.between(Instant.now(), end).toSeconds() + 1
    }
}

class RetryAfterInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (!response.isSuccessful) Context.current().get(RETRY_AFTER_OF_SOURCE_CALL)?.note(response)
        return response
    }
}
