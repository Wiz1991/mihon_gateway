package moe.radar.mihon_gateway.network

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val START = Instant.parse("2026-12-22T12:00:00Z")

class ProxyRotationTest {
    private val proxies = readProxies(fromEnvironment = "http://a:1,http://b:1,socks5://c:1", fromConfig = emptyList())
    private val a = proxies[0]
    private val b = proxies[1]
    private val c = proxies[2]

    private fun ProxyRotation.nameOfProxyFor(host: String, minute: Int): String? =
        proxyFor(host, START + minute.minutes)?.name

    @Test
    fun `a site keeps its proxy, and a new site gets the proxy with the fewest sites`() {
        class Case(val minute: Int, val host: String, val proxy: String, val because: String)
        val rotation = ProxyRotation(proxies, rotateEvery = null)
        val cases = listOf(
            Case(0, "one.example", "a:1", "all are free, so the first"),
            Case(0, "two.example", "b:1", "a has a site"),
            Case(0, "three.example", "c:1", "a and b have a site"),
            Case(0, "four.example", "a:1", "all have one site, so the first"),
            Case(0, "five.example", "b:1", "a has two sites"),
            Case(99_999, "one.example", "a:1", "a site keeps its proxy"),
            Case(99_999, "two.example", "b:1", "a site keeps its proxy"),
            Case(99_999, "api.two.example", "b:1", "hosts of one domain share their cookies"),
        )
        for (case in cases) {
            assertEquals(case.proxy, rotation.nameOfProxyFor(case.host, case.minute), "${case.host}: ${case.because}")
        }
    }

    @Test
    fun `with rotation a site moves on to the next proxy in the list, each time that many minutes have passed`() {
        class Case(val minute: Int, val proxy: String, val because: String)
        val rotation = ProxyRotation(proxies, rotateEvery = 30.minutes)
        val cases = listOf(
            Case(0, "a:1", "this is its first"),
            Case(29, "a:1", "the time is not over yet"),
            Case(30, "b:1", "the time is over"),
            Case(59, "b:1", "it counts from its last move"),
            Case(60, "c:1", "it moves again"),
            Case(90, "a:1", "after the last comes the first"),
            Case(150, "c:1", "nobody asked in between, and time passed all the same"),
        )
        for (case in cases) {
            val proxy = rotation.nameOfProxyFor("one.example", case.minute)

            assertEquals(case.proxy, proxy, "minute ${case.minute}: ${case.because}")
        }
    }

    @Test
    fun `an unreachable proxy rests for 1, then 5, then 15 minutes, and its site is with the next one until then`() {
        class Case(val unreachableAt: Int, val restsUntil: Int)
        val rotation = ProxyRotation(proxies, rotateEvery = null)
        assertEquals("a:1", rotation.nameOfProxyFor("one.example", minute = 0))

        for (case in listOf(Case(0, 1), Case(1, 6), Case(6, 21), Case(21, 36))) {
            rotation.markUnreachable(a, START + case.unreachableAt.minutes)

            assertEquals("b:1", rotation.nameOfProxyFor("one.example", case.unreachableAt))
            assertEquals("b:1", rotation.nameOfProxyFor("one.example", case.restsUntil - 1))
            assertEquals("a:1", rotation.nameOfProxyFor("one.example", case.restsUntil))
        }
    }

    @Test
    fun `once a proxy answered, its next rest is a short one again`() {
        val rotation = ProxyRotation(proxies, rotateEvery = null)
        rotation.markUnreachable(a, START)
        rotation.markUnreachable(a, START + 1.minutes)

        rotation.markReachable(a)
        rotation.markUnreachable(a, START + 6.minutes)

        assertEquals(listOf(a), rotation.resting(START + 6.minutes))
        assertEquals(emptyList(), rotation.resting(START + 7.minutes))
    }

    @Test
    fun `many requests that find the same proxy unreachable make it rest once`() {
        val rotation = ProxyRotation(proxies, rotateEvery = null)

        repeat(10) { rotation.markUnreachable(a, START) }

        assertEquals(emptyList(), rotation.resting(START + 1.minutes))
    }

    @Test
    fun `a new site does not start with a proxy that rests`() {
        val rotation = ProxyRotation(proxies, rotateEvery = null)
        rotation.markUnreachable(a, START)

        assertEquals("b:1", rotation.nameOfProxyFor("one.example", minute = 0))
        assertEquals("b:1", rotation.nameOfProxyFor("one.example", minute = 1))
    }

    @Test
    fun `while every proxy rests there is none, also for a site that never had one`() {
        val rotation = ProxyRotation(proxies, rotateEvery = null)
        rotation.nameOfProxyFor("one.example", minute = 0)

        for (proxy in listOf(a, b, c)) rotation.markUnreachable(proxy, START)

        assertEquals(null, rotation.nameOfProxyFor("one.example", minute = 0))
        assertEquals(null, rotation.nameOfProxyFor("two.example", minute = 0))
        assertEquals("a:1", rotation.nameOfProxyFor("one.example", minute = 1))
    }
}
