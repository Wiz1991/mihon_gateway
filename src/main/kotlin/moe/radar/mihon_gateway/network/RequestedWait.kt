package moe.radar.mihon_gateway.network

import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.context.ImplicitContextKeyed
import okhttp3.Interceptor
import okhttp3.Response
import java.time.Duration
import java.time.Instant

private const val RETRY_AFTER = "Retry-After"
private const val LONGEST_WAIT_SECONDS = 24L * 60 * 60
private val WAIT_OF_THIS_CALL = ContextKey.named<RequestedWait>("requested wait")

class RequestedWait : ImplicitContextKeyed {
    @Volatile
    var seconds: Long? = null
        private set

    override fun storeInContext(context: Context): Context = context.with(WAIT_OF_THIS_CALL, this)

    fun note(refusal: Response) {
        val wait = refusal.header(RETRY_AFTER)?.toLongOrNull() ?: secondsUntilDate(refusal) ?: return
        if (wait > 0) seconds = minOf(wait, LONGEST_WAIT_SECONDS)
    }

    private fun secondsUntilDate(refusal: Response): Long? {
        val end = refusal.headers.getDate(RETRY_AFTER)?.toInstant() ?: return null
        return Duration.between(Instant.now(), end).toSeconds() + 1
    }
}

class RequestedWaitInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (!response.isSuccessful) Context.current().get(WAIT_OF_THIS_CALL)?.note(response)
        return response
    }
}
