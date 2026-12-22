package moe.radar.mihon_gateway.test

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertNotNull

suspend fun askAndCountDownOnceQueued(client: OkHttpClient, url: HttpUrl, latch: CountDownLatch) = coroutineScope {
    val answer = async(start = UNDISPATCHED) { client.newCall(GET(url)).await() }
    latch.countDown()
    answer.await().close()
}

fun MockWebServer.nextRequest(): RecordedRequest = assertNotNull(takeRequest(10, SECONDS), "the site was not asked")
