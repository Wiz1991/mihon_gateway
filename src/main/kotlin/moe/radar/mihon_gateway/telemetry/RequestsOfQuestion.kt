package moe.radar.mihon_gateway.telemetry

import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.context.ImplicitContextKeyed
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.TimeSource.Monotonic

private val REQUESTS_OF_THIS_QUESTION = ContextKey.named<RequestsOfQuestion>("requests of this question")

class RequestsOfQuestion : ImplicitContextKeyed {
    private val requests = ConcurrentLinkedQueue<SiteRequest>()

    val count: Int get() = requests.size
    val proxies: List<String> get() = requests.mapNotNull { it.proxy }.distinct()

    fun add(request: SiteRequest) {
        requests += request
    }

    fun timeSpentOnSite(): Duration {
        val now = Monotonic.markNow()
        return timeCoveredBy(requests.map { it.startedAt..(it.endedAt ?: now) })
    }

    override fun storeInContext(context: Context): Context = context.with(REQUESTS_OF_THIS_QUESTION, this)

    companion object {
        fun of(caller: Context): RequestsOfQuestion? = caller.get(REQUESTS_OF_THIS_QUESTION)
    }
}

fun timeCoveredBy(periods: List<ClosedRange<ComparableTimeMark>>): Duration {
    var covered = Duration.ZERO
    var coveredUntil: ComparableTimeMark? = null
    for (period in periods.sortedBy { it.start }) {
        val start = maxOf(period.start, coveredUntil ?: period.start)
        if (period.endInclusive > start) {
            covered += period.endInclusive - start
            coveredUntil = period.endInclusive
        }
    }
    return covered
}
