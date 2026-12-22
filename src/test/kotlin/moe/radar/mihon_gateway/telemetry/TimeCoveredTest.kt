package moe.radar.mihon_gateway.telemetry

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource.Monotonic

class TimeCoveredTest {
    @Test
    fun `time with several requests at once counts once`() {
        class Case(val periods: List<IntRange>, val seconds: Int, val because: String)
        val cases = listOf(
            Case(emptyList(), 0, "nothing was asked"),
            Case(listOf(0..2, 5..6), 3, "the pause between two requests is not the site's"),
            Case(listOf(0..4, 1..5, 2..3), 5, "they overlap"),
            Case(listOf(3..5, 0..3), 5, "they are in no order"),
            Case(listOf(0..9, 1..2, 4..5), 9, "the first outlasts all others"),
        )
        val start: ComparableTimeMark = Monotonic.markNow()
        for (case in cases) {
            val periods = case.periods.map { start + it.first.seconds..start + it.last.seconds }

            assertEquals(case.seconds.seconds, timeCoveredBy(periods), case.because)
        }
    }
}
