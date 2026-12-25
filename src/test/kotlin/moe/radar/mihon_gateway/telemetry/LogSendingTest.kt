package moe.radar.mihon_gateway.telemetry

import io.github.oshai.kotlinlogging.KotlinLogging
import io.opentelemetry.api.common.AttributeKey.stringKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.logs.Severity
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.test.RecordedTelemetry
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.io.IOException
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

private const val TOKEN = "s3cret"
private val logger = KotlinLogging.logger {}

class LogSendingTest {
    @JvmField
    @RegisterExtension
    val telemetry = RecordedTelemetry()

    @Test
    fun `a warning is sent with its source and the trace it belongs to, what went well stays home`() {
        runBlocking {
            withSpan("read", Attributes.empty(), mapOf("sourceName" to "MangaFire")) {
                logger.info { "read ok" }
                logger.warn { "MangaFire: timeout" }
            }
        }

        val sent = telemetry.logs.single()
        assertEquals("MangaFire: timeout", sent.bodyValue?.asString())
        assertEquals(Severity.WARN, sent.severity)
        assertEquals("MangaFire", sent.attributes.get(stringKey("sourceName")))
        assertEquals(telemetry.span("read").traceId, sent.spanContext.traceId)
    }

    @Test
    fun `an error is sent with its stack trace, and no address in it has a query`() {
        val refused = IOException("https://a.test/list?token=$TOKEN refused")

        logger.error(refused) { "GET https://a.test/list?token=$TOKEN failed" }

        val sent = telemetry.logs.single()
        assertEquals("GET https://a.test/list failed", sent.bodyValue?.asString())
        assertContains(sent.attributes.get(stringKey("exception.stacktrace")).orEmpty(), "LogSendingTest")
        assertFalse(TOKEN in sent.toString())
    }
}
