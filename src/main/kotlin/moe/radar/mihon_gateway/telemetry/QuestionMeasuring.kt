package moe.radar.mihon_gateway.telemetry

import eu.kanade.tachiyomi.source.Source
import io.github.oshai.kotlinlogging.KotlinLogging
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.extension.kotlin.asContextElement
import kotlinx.coroutines.withContext
import moe.radar.mihon_gateway.proto.GetLatestMangaResponse
import moe.radar.mihon_gateway.proto.GetPopularMangaResponse
import moe.radar.mihon_gateway.proto.ListPagesResponse
import moe.radar.mihon_gateway.proto.ReadMangaResponse
import moe.radar.mihon_gateway.proto.SearchMangaResponse
import kotlin.time.Duration
import kotlin.time.TimeSource

private val logger = KotlinLogging.logger {}

suspend fun <Answer> measureQuestion(source: Source, question: String, ask: suspend () -> Answer): Answer {
    val requests = RequestsOfQuestion()
    val start = TimeSource.Monotonic.markNow()

    val answer = runCatching { withContext(requests.asContextElement()) { ask() } }

    val outcome = outcomeOf(answer.exceptionOrNull())
    val ended = EndedQuestion(sourceKey(source), question, outcome, start.elapsedNow())
    measure(ended)
    log(ended, requests, whatCameBack(answer.getOrNull()))
    return answer.getOrThrow()
}

private class EndedQuestion(val source: String, val question: String, val outcome: String, val duration: Duration)

private fun measure(ended: EndedQuestion) = Telemetry.instruments.questionDuration.record(
    ended.duration,
    Attributes.of(Label.source, ended.source, Label.question, ended.question, Label.outcome, ended.outcome),
)

private fun log(ended: EndedQuestion, requests: RequestsOfQuestion, whatCameBack: Map<String, Int>) = logger.atInfo {
    message = "${ended.question} ${ended.outcome}"
    payload = mapOf(
        "source" to ended.source,
        "question" to ended.question,
        "outcome" to ended.outcome,
        "durationMs" to ended.duration.inWholeMilliseconds,
        "requests" to requests.count,
        "siteMs" to requests.timeSpentOnSite().inWholeMilliseconds,
        "proxy" to requests.proxies.joinToString().ifEmpty { NO_PROXY },
    ) + whatCameBack
}

private fun whatCameBack(answer: Any?): Map<String, Int> = when (answer) {
    is GetPopularMangaResponse -> mapOf("listings" to answer.mangaCount)
    is GetLatestMangaResponse -> mapOf("listings" to answer.mangaCount)
    is SearchMangaResponse -> mapOf("listings" to answer.mangaCount)
    is ReadMangaResponse -> mapOf("chapters" to answer.chaptersCount)
    is ListPagesResponse -> mapOf("pages" to answer.pagesCount)
    else -> emptyMap()
}
