package moe.radar.mihon_gateway.telemetry

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import io.opentelemetry.api.common.AttributeKey.longKey
import io.opentelemetry.api.common.AttributeKey.stringKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.logs.Severity
import net.logstash.logback.stacktrace.ShortenedThrowableConverter

private const val MAX_STACK_TRACE_DEPTH = 20
private const val SUCCESSES_PER_SENT_ONE = 10

class LogSending : AppenderBase<ILoggingEvent>() {
    private val stackTraces = ShortenedThrowableConverter().apply {
        maxDepthPerThrowable = MAX_STACK_TRACE_DEPTH
        isRootCauseFirst = true
    }

    override fun start() {
        stackTraces.start()
        super.start()
    }

    override fun append(event: ILoggingEvent) {
        if (isSuccess(event) && !isSampled(event.mdcPropertyMap["traceId"])) return

        Telemetry.openTelemetry.logsBridge.get(event.loggerName).logRecordBuilder()
            .setTimestamp(event.instant)
            .setSeverity(severityOf(event.level))
            .setSeverityText(event.level.levelStr)
            .setBody(stripQueries(event.formattedMessage))
            .setAllAttributes(attributesOf(event))
            .emit()
    }

    private fun attributesOf(event: ILoggingEvent): Attributes = Attributes.builder().run {
        event.mdcPropertyMap["sourceId"]?.let { put(stringKey("sourceId"), it) }
        event.mdcPropertyMap["sourceName"]?.let { put(stringKey("sourceName"), it) }
        event.keyValuePairs.orEmpty().forEach {
            val value = it.value
            if (value is Number) put(longKey(it.key), value.toLong()) else put(stringKey(it.key), value.toString())
        }
        if (isSuccess(event)) put(stringKey("sent"), "1 of $SUCCESSES_PER_SENT_ONE")
        event.throwableProxy?.let {
            put(stringKey("exception.type"), it.className)
            put(stringKey("exception.message"), stripQueries(it.message.orEmpty()))
            put(stringKey("exception.stacktrace"), stripQueries(stackTraces.convert(event)))
        }
        build()
    }
}

private fun isSuccess(event: ILoggingEvent): Boolean =
    event.keyValuePairs.orEmpty().any { it.key == Label.outcome.key && it.value == OK }

/** Moe Radar chooses by the same digits, so the line of its job and ours are both sent or both not. */
private fun isSampled(traceId: String?): Boolean =
    traceId == null || traceId.takeLast(8).toLong(radix = 16) % SUCCESSES_PER_SENT_ONE == 0L

private fun severityOf(level: Level): Severity = when (level) {
    Level.ERROR -> Severity.ERROR
    Level.WARN -> Severity.WARN
    Level.INFO -> Severity.INFO
    else -> Severity.DEBUG
}
