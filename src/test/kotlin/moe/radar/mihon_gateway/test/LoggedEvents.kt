package moe.radar.mihon_gateway.test

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory

suspend fun eventsLoggedDuring(work: suspend () -> Unit): List<ILoggingEvent> {
    val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
    val appender = ListAppender<ILoggingEvent>().apply { start() }
    root.addAppender(appender)
    try {
        work()
    } finally {
        root.detachAppender(appender)
    }
    return appender.list
}
