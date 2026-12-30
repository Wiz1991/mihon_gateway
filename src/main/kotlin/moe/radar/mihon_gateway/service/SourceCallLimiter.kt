package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.source.CatalogueSource
import moe.radar.mihon_gateway.telemetry.measureSourceCall
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

private const val MAX_CALLS_PER_SOURCE = 20

class SourceCallLimiter {
    private val permitsBySource = ConcurrentHashMap<Long, Semaphore>()

    suspend fun <T> callSourceUnlessBusy(
        source: CatalogueSource,
        operation: String,
        notFoundReason: FailureReason = FailureReason.UNREADABLE,
        call: suspend () -> T,
    ): T = measureSourceCall(source, operation) {
        val permits = permitsBySource.computeIfAbsent(source.id) { Semaphore(MAX_CALLS_PER_SOURCE) }
        if (!permits.tryAcquire()) throw busy("${source.name} already answers $MAX_CALLS_PER_SOURCE calls")
        try {
            callSource(source, operation, notFoundReason, call)
        } finally {
            permits.release()
        }
    }
}
