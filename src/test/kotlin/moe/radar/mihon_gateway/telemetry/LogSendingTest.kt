package moe.radar.mihon_gateway.telemetry

import android.util.Log
import io.github.oshai.kotlinlogging.KotlinLogging
import io.opentelemetry.api.common.AttributeKey.longKey
import io.opentelemetry.api.common.AttributeKey.stringKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.logs.Severity
import kotlinx.coroutines.runBlocking
import moe.radar.mihon_gateway.test.RecordedTelemetry
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.slf4j.MDC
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
    fun `a warning is sent with its source and the trace it belongs to`() {
        runBlocking {
            withSpan("read", Attributes.empty(), mapOf("sourceName" to "MangaFire")) {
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
    fun `of the questions that went well every tenth is sent, with its fields`() {
        repeat(20) { number -> MDC.putCloseable("traceId", "%032x".format(number)).use { logAnswer(number) } }

        assertEquals(listOf("read 0 ok", "read 10 ok"), telemetry.logs.map { it.bodyValue?.asString() })
        val fields = telemetry.logs.last().attributes
        assertEquals(10, fields.get(longKey("chapters")))
        assertEquals("1 of 10", fields.get(stringKey("sent")))
    }

    @Test
    fun `what an extension says about Android stays at home`() {
        Log.e("WebViewGlueBridge", "WebView support library unavailable")

        assertEquals(emptyList(), telemetry.logs)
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

    private fun logAnswer(number: Int) = logger.atInfo {
        message = "read $number ok"
        payload = mapOf("outcome" to "ok", "chapters" to number)
    }
}
