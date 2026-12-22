package moe.radar.mihon_gateway.network

import okhttp3.Headers
import okhttp3.Headers.Companion.headersOf
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Date
import kotlin.test.assertContains
import kotlin.test.assertEquals

class RequestedWaitTest {
    private fun secondsIn(headers: Headers): Long? {
        val refusal = Response.Builder()
            .request(Request.Builder().url("https://example.com").build())
            .protocol(Protocol.HTTP_2)
            .code(429)
            .message("")
            .headers(headers)
            .build()
        return RequestedWait().apply { note(refusal) }.seconds
    }

    @Test
    fun `a site says how long to wait in seconds`() {
        class Case(val header: String, val seconds: Long?, val because: String)
        val cases = listOf(
            Case("120", 120, "that is how long"),
            Case("0", null, "there is nothing to wait for"),
            Case("-5", null, "nobody can wait backwards"),
            Case("86400", 86_400, "a day is the longest we pass on"),
            Case("2147483647", 86_400, "no site means 68 years"),
            Case("soon", null, "it is neither a number nor a date"),
        )
        for (case in cases) {
            assertEquals(case.seconds, secondsIn(headersOf("Retry-After", case.header)), "${case.header}: ${case.because}")
        }
    }

    @Test
    fun `a site says until when to wait`() {
        val inNinetySeconds = Date.from(Instant.now().plusSeconds(90))

        val seconds = secondsIn(Headers.Builder().set("Retry-After", inNinetySeconds).build())

        assertContains(80L..90L, seconds)
    }
}
