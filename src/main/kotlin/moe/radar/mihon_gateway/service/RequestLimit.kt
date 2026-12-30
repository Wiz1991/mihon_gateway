package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.online.HttpSource
import io.opentelemetry.extension.kotlin.asContextElement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import moe.radar.mihon_gateway.image.Offline
import moe.radar.mihon_gateway.image.DryRun
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val MAX_TRIAL_REQUESTS = 60
private val MIN_MEASURED_TIME = 1.5.seconds

suspend fun findRequestLimit(unusedCopy: HttpSource, gatewayClient: OkHttpClient): Int? {
    val address = findFirstAddress(unusedCopy) ?: return null
    val dryRun = DryRun(unusedCopy.client, gatewayClient)
    val request = GET(address, unusedCopy.headers)

    return dryRunOrNull(Offline()) { measureRequestsPerMinute { dryRun.send(request) } }
}

private suspend fun findFirstAddress(source: HttpSource): HttpUrl? {
    val offline = Offline()
    dryRunOrNull(offline) { source.getPopularManga(page = 1) }
    return offline.firstAddress ?: dryRunOrNull(offline) { source.baseUrl.toHttpUrlOrNull() }
}

private fun measureRequestsPerMinute(send: () -> Unit): Int? {
    send()
    val afterFirst = TimeSource.Monotonic.markNow()
    for (sent in 1..MAX_TRIAL_REQUESTS) {
        send()
        val elapsed = afterFirst.elapsedNow()
        if (elapsed > MIN_MEASURED_TIME) return (sent * (1.minutes / elapsed)).roundToInt()
    }
    return null
}

private suspend fun <T> dryRunOrNull(offline: Offline, attempt: suspend () -> T): T? = try {
    withContext(offline.asContextElement()) { attempt() }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (outOfMemory: OutOfMemoryError) {
    throw outOfMemory
} catch (_: Throwable) {
    null
}
