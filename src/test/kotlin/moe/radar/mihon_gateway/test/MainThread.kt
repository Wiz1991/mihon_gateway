package moe.radar.mihon_gateway.test

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.radar.mihon_gateway.browser.postOnceItsThreadSleeps
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.time.Duration.Companion.seconds

fun <T> onMainThread(work: () -> T): T {
    val task = FutureTask(work)
    runBlocking {
        withTimeout(20.seconds) { Handler(Looper.getMainLooper()).postOnceItsThreadSleeps(task) }
    }
    try {
        return task.get(20, SECONDS)
    } catch (failure: ExecutionException) {
        throw failure.cause!!
    }
}
