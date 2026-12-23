package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.source.CatalogueSource
import moe.radar.mihon_gateway.telemetry.measureQuestion
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

private const val MOST_CALLS_PER_SOURCE = 20

class SourcePlaces {
    private val freePlacesBySource = ConcurrentHashMap<Long, Semaphore>()

    suspend fun <T> askSourceUnlessBusy(
        source: CatalogueSource,
        question: String,
        reasonWhenGone: FailureReason = FailureReason.UNREADABLE,
        ask: suspend () -> T,
    ): T = measureQuestion(source, question) {
        val freePlaces = freePlacesBySource.computeIfAbsent(source.id) { Semaphore(MOST_CALLS_PER_SOURCE) }
        if (!freePlaces.tryAcquire()) throw busy("${source.name} already answers $MOST_CALLS_PER_SOURCE calls")
        try {
            askSource(source, question, reasonWhenGone, ask)
        } finally {
            freePlaces.release()
        }
    }
}
