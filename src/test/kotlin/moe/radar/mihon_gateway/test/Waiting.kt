package moe.radar.mihon_gateway.test

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.locks.AbstractOwnableSynchronizer
import java.util.concurrent.locks.LockSupport
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val LONGEST_WAIT = 10.seconds

suspend fun thrownWhenGivenUp(isUnderWay: Deferred<Unit>, call: suspend () -> Unit): Throwable? = coroutineScope {
    var thrown: Throwable? = null

    val running = launch(Dispatchers.IO) { thrown = runCatching { call() }.exceptionOrNull() }
    withTimeout(LONGEST_WAIT) { isUnderWay.await() }
    running.cancelAndJoin()

    thrown
}

fun waitUntilHeldUpOrDone(work: Thread) = waitUntil("the work is held up by a lock, or done") {
    !work.isAlive || LockSupport.getBlocker(work) is AbstractOwnableSynchronizer
}

fun waitUntil(expected: String, isTrue: () -> Boolean) {
    val start = TimeSource.Monotonic.markNow()
    while (!isTrue()) {
        assertTrue(start.elapsedNow() < LONGEST_WAIT, "waited in vain until $expected")
        Thread.onSpinWait()
    }
}
