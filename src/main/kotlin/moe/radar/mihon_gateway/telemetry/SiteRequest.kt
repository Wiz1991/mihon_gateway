package moe.radar.mihon_gateway.telemetry

import okhttp3.HttpUrl
import okhttp3.Request
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.TimeSource.Monotonic

class SiteRequest(val site: HttpUrl, @Volatile var sent: Request) {
    val startedAt: ComparableTimeMark = Monotonic.markNow()

    @Volatile
    var endedAt: ComparableTimeMark? = null
        private set

    @Volatile
    var httpStatus: Int? = null
        private set

    @Volatile
    var failure: String? = null
        private set

    @Volatile
    var proxy: String? = null

    val duration: Duration get() = (endedAt ?: Monotonic.markNow()) - startedAt

    fun noteAnswer(status: Int) {
        httpStatus = status
        endedAt = Monotonic.markNow()
    }

    fun noteThatItsBodyIsRead() {
        endedAt = null
    }

    fun end(failure: String?) {
        val nobodyReadItsBody = endedAt != null
        if (nobodyReadItsBody) return
        this.failure = failure
        endedAt = Monotonic.markNow()
    }
}
