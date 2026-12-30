package moe.radar.mihon_gateway.browser

import android.os.Handler
import kotlinx.coroutines.delay

suspend fun Handler.postWhenIdle(work: Runnable) {
    while (!looper.queue.isPolling) delay(1)
    post(work)
}
