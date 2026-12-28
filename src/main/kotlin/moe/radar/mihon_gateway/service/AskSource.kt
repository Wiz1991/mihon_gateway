package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.context.Context
import io.opentelemetry.extension.kotlin.asContextElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.radar.mihon_gateway.extension.InstalledExtensions
import moe.radar.mihon_gateway.network.CALLING_SOURCE
import moe.radar.mihon_gateway.network.RefusedPage
import moe.radar.mihon_gateway.network.RequestedWait
import moe.radar.mihon_gateway.telemetry.withSpan

private val threadsThatExtensionsMayBlock = Dispatchers.IO.limitedParallelism(Int.MAX_VALUE)

fun InstalledExtensions.requireSource(sourceId: Long): CatalogueSource =
    findSource(sourceId) ?: throw refused("Source $sourceId is not installed")

suspend fun <T> askSource(
    source: Source,
    question: String,
    reasonWhenGone: FailureReason = FailureReason.UNREADABLE,
    ask: suspend () -> T,
): T {
    val requestedWait = RequestedWait()
    val refusedPage = RefusedPage()
    return withSpan(
        name = "source.$question",
        attributes = Attributes.builder().put("source.id", source.id).put("source.name", source.name).build(),
        logFields = mapOf("sourceId" to source.id.toString(), "sourceName" to source.name),
    ) {
        explainFailure(explain = { siteFailure(it, source, reasonWhenGone, requestedWait, refusedPage) }) {
            val context = Context.current().with(CALLING_SOURCE, source.id).with(requestedWait).with(refusedPage)
            withContext(threadsThatExtensionsMayBlock + context.asContextElement()) { ask() }
        }
    }
}
