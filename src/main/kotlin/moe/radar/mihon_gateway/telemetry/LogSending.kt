package moe.radar.mihon_gateway.telemetry

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import io.opentelemetry.api.common.AttributeKey.stringKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.logs.Severity
import net.logstash.logback.stacktrace.ShortenedThrowableConverter

private const val LONGEST_STACK_TRACE = 20

class LogSending : AppenderBase<ILoggingEvent>() {
    private val stackTraces = ShortenedThrowableConverter().apply {
        maxDepthPerThrowable = LONGEST_STACK_TRACE
        isRootCauseFirst = true
    }

    override fun start() {
        stackTraces.start()
        super.start()
    }

    override fun append(event: ILoggingEvent) =
        Telemetry.openTelemetry.logsBridge.get(event.loggerName).logRecordBuilder()
            .setTimestamp(event.instant)
            .setSeverity(severityOf(event.level))
            .setSeverityText(event.level.levelStr)
            .setBody(withoutQueries(event.formattedMessage))
            .setAllAttributes(attributesOf(event))
            .emit()

    private fun attributesOf(event: ILoggingEvent): Attributes = Attributes.builder().run {
        event.mdcPropertyMap["sourceId"]?.let { put(stringKey("sourceId"), it) }
        event.mdcPropertyMap["sourceName"]?.let { put(stringKey("sourceName"), it) }
        event.throwableProxy?.let {
            put(stringKey("exception.type"), it.className)
            put(stringKey("exception.message"), withoutQueries(it.message.orEmpty()))
            put(stringKey("exception.stacktrace"), withoutQueries(stackTraces.convert(event)))
        }
        build()
    }
}

private fun severityOf(level: Level): Severity = when (level) {
    Level.ERROR -> Severity.ERROR
    Level.WARN -> Severity.WARN
    Level.INFO -> Severity.INFO
    else -> Severity.DEBUG
}
