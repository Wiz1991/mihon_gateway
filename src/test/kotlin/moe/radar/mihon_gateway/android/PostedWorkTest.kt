package moe.radar.mihon_gateway.android

import android.os.Handler
import android.os.HandlerThread
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val OFTEN_ENOUGH_TO_MEET_A_THREAD_FALLING_ASLEEP = 20_000

class PostedWorkTest {
    private val thread = HandlerThread("extension").apply { start() }
    private val handler = Handler(thread.looper)

    @AfterEach
    fun stop() {
        thread.quit()
    }

    @Test
    fun `work that is posted while the thread falls asleep still runs`() {
        repeat(OFTEN_ENOUGH_TO_MEET_A_THREAD_FALLING_ASLEEP) { round ->
            val done = CountDownLatch(1)
            handler.post(done::countDown)
            assertTrue(done.await(5, SECONDS), "round $round never ran")
        }
    }

    @Test
    fun `work runs in the order of its time`() {
        val order = mutableListOf<String>()
        val done = CountDownLatch(3)
        fun remember(name: String) = Runnable {
            order += name
            done.countDown()
        }

        handler.postDelayed(remember("last"), 100)
        handler.postDelayed(remember("second"), 50)
        handler.post(remember("first"))

        assertTrue(done.await(5_000, MILLISECONDS))
        assertEquals(listOf("first", "second", "last"), order)
    }
}
