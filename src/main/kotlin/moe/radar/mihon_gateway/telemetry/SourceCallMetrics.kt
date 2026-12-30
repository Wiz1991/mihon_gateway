package moe.radar.mihon_gateway.telemetry

import eu.kanade.tachiyomi.source.Source
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.oshai.kotlinlogging.Level
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.extension.kotlin.asContextElement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import moe.radar.mihon_gateway.proto.GetLatestMangaResponse
import moe.radar.mihon_gateway.proto.GetPopularMangaResponse
import moe.radar.mihon_gateway.proto.ListPagesResponse
import moe.radar.mihon_gateway.proto.ReadMangaResponse
import moe.radar.mihon_gateway.proto.SearchMangaResponse
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.TimeSource

private val logger = KotlinLogging.logger {}

suspend fun <T> measureSourceCall(source: Source, operation: String, call: suspend () -> T): T {
    val requests = SourceCallRequests()
    val start = TimeSource.Monotonic.markNow()

    val result = runCatching { withContext(requests.asContextElement()) { call() } }

    val outcome = outcomeOf(result.exceptionOrNull())
    val finished = FinishedCall(sourceKey(source), operation, outcome, start.elapsedNow())
    measure(finished)
    log(finished, requests, result)
    return result.getOrThrow()
}

private class FinishedCall(val source: String, val operation: String, val outcome: String, val duration: Duration) {
    val name = "$operation $source"
}

private fun measure(finished: FinishedCall) = Telemetry.instruments.sourceCallDuration.record(
    finished.duration,
    Attributes.of(Label.source, finished.source, Label.question, finished.operation, Label.outcome, finished.outcome),
)

private fun log(finished: FinishedCall, requests: SourceCallRequests, result: Result<Any?>) {
    val failure = result.exceptionOrNull()?.takeUnless { it is CancellationException }
    val resultCounts = countResults(result.getOrNull())

    logger.at(if (failure == null) Level.INFO else Level.WARN) {
        message = if (failure == null) describe(finished, resultCounts) else "${finished.name} failed: ${describeFailure(failure)}"
        cause = failure?.let { it.cause ?: it }
        payload = fieldsOf(finished, requests) + resultCounts
    }
}

private fun describe(finished: FinishedCall, resultCounts: Map<String, Int>): String {
    val counts = resultCounts.map { (things, count) -> "$count $things" }
    val time = finished.duration.toString(DurationUnit.SECONDS, decimals = 1)
    return "${finished.name} ${finished.outcome.lowercase()}: ${(counts + time).joinToString()}"
}

private fun fieldsOf(finished: FinishedCall, requests: SourceCallRequests): Map<String, Any> =
    mapOf(
        "source" to finished.source,
        "question" to finished.operation,
        "outcome" to finished.outcome,
        "durationMs" to finished.duration.inWholeMilliseconds,
        "requests" to requests.count,
        "siteMs" to requests.timeSpentOnSite().inWholeMilliseconds,
        "proxy" to requests.proxies.joinToString().ifEmpty { NO_PROXY },
    )

private fun countResults(response: Any?): Map<String, Int> = when (response) {
    is GetPopularMangaResponse -> mapOf("listings" to response.mangaCount)
    is GetLatestMangaResponse -> mapOf("listings" to response.mangaCount)
    is SearchMangaResponse -> mapOf("listings" to response.mangaCount)
    is ReadMangaResponse -> mapOf("chapters" to response.chaptersCount)
    is ListPagesResponse -> mapOf("pages" to response.pagesCount)
    else -> emptyMap()
}
