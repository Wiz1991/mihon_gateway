package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.online.HttpSource
import io.opentelemetry.extension.kotlin.asContextElement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import moe.radar.mihon_gateway.picture.Offline
import moe.radar.mihon_gateway.picture.Rehearsal
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val MORE_THAN_ANY_LIMIT_LETS_THROUGH_AT_ONCE = 60
private val LONG_ENOUGH_TO_MEASURE = 1.5.seconds

suspend fun findRequestLimit(unusedCopy: HttpSource, gatewaysClient: OkHttpClient): Int? {
    val address = findFirstAddress(unusedCopy) ?: return null
    val rehearsal = Rehearsal(unusedCopy.client, gatewaysClient)
    val request = GET(address, unusedCopy.headers)

    return rehearsedOrNull(Offline()) { measureRequestsPerMinute { rehearsal.send(request) } }
}

private suspend fun findFirstAddress(source: HttpSource): HttpUrl? {
    val offline = Offline()
    rehearsedOrNull(offline) { source.getPopularManga(page = 1) }
    return offline.firstAddress ?: rehearsedOrNull(offline) { source.baseUrl.toHttpUrlOrNull() }
}

private fun measureRequestsPerMinute(send: () -> Unit): Int? {
    send()
    val afterFirst = TimeSource.Monotonic.markNow()
    for (sent in 1..MORE_THAN_ANY_LIMIT_LETS_THROUGH_AT_ONCE) {
        send()
        val elapsed = afterFirst.elapsedNow()
        if (elapsed > LONG_ENOUGH_TO_MEASURE) return (sent * (1.minutes / elapsed)).roundToInt()
    }
    return null
}

private suspend fun <T> rehearsedOrNull(offline: Offline, attempt: suspend () -> T): T? = try {
    withContext(offline.asContextElement()) { attempt() }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (outOfMemory: OutOfMemoryError) {
    throw outOfMemory
} catch (_: Throwable) {
    null
}
