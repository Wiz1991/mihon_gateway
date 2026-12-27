package moe.radar.mihon_gateway.browser

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val LIST = "/api/v1/books/3/pages"
private const val LIBRARY = """
    <!doctype html>
    <button id="approve">Approve</button>
    <script>
    document.querySelector('#approve').onclick = async function () {
        const response = await fetch('/consent', {method: 'POST'})
        if (response.ok) this.id = 'approved'
    }
    window.library = {
        read: async page => {
            const path = '/api/v1/books/3/pages' + (page ? '/' + page : '')
            const response = await fetch(path)
            await response.arrayBuffer()
        }
    }
    </script>
"""

class LibraryTabTest {
    @Test
    @Timeout(45)
    fun `the approved tab reads the same book once and keeps its session private`() {
        val approvals = AtomicInteger()
        val reads = CopyOnWriteArrayList<String>()
        val shelf = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val visit = "book=" + UUID.randomUUID()
        shelf.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            exchange.responseHeaders.set("Cache-Control", "no-store")
            val (code, body) = when {
                path == "/library" -> {
                    exchange.responseHeaders.set("Content-Type", "text/html")
                    200 to LIBRARY
                }
                path == "/consent" && exchange.requestMethod == "POST" -> {
                    approvals.incrementAndGet()
                    exchange.responseHeaders.set("Set-Cookie", "$visit; Path=$LIST; HttpOnly; SameSite=Strict")
                    200 to "Approved"
                }
                exchange.requestHeaders.getFirst("Cookie") != visit -> 428 to "Approval"
                else -> {
                    reads.add(path)
                    200 to path
                }
            }
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(code, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        shelf.start()
        try {
            LibraryTab(shelf.address.port).use { tab ->
                tab.open()
                assertEquals(428, tab.read(LIST).status)
                assertTrue(tab.approve())
                assertFalse(tab.approve())
                assertEquals(1, approvals.get())
                val expected = listOf(LIST, "$LIST/1", "$LIST/2", "$LIST/3")
                for (path in expected) {
                    val reply = tab.read(path)
                    assertEquals(200, reply.status)
                    assertEquals(path, reply.bytes.decodeToString())
                }
                assertEquals(428, tab.separateVisit())
                assertFailsWith<IllegalArgumentException> { tab.read("/api/v1/books/4/pages") }
                assertEquals(expected, reads.toList())
            }
        } finally {
            shelf.stop(0)
        }
    }
}
