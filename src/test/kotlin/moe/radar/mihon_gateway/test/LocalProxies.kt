package moe.radar.mihon_gateway.test

import okhttp3.Credentials
import okhttp3.mockwebserver.MockWebServer
import java.io.DataInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

private const val SOCKS5 = "\u0005"
private const val COME_IN = "\u0000"
private const val LOG_IN_FIRST = "\u0002"
private const val LOGIN = "\u0001"
private const val IP_ADDRESS = "\u0001"
private const val OK = "\u0000"
private const val NO = "\u0001"
private val HERE = InetAddress.getLoopbackAddress()

abstract class LocalProxy(portOrAny: Int = 0) : AutoCloseable {
    private val door = ServerSocket(portOrAny, 50, HERE)
    private val sockets = CopyOnWriteArrayList<Socket>()

    val port = door.localPort
    val name = "127.0.0.1:$port"
    val asked = CopyOnWriteArrayList<String>()

    init {
        inBackground { while (true) serve(door.accept()) }
    }

    protected abstract fun connectToSite(client: Socket): Socket?

    private fun serve(client: Socket) = inBackground {
        sockets += client
        client.use {
            val site = connectToSite(client) ?: return@inBackground
            sockets += site
            inBackground { client.use { site.getInputStream().copyTo(client.getOutputStream()) } }
            site.use { client.getInputStream().copyTo(site.getOutputStream()) }
        }
    }

    override fun close() {
        door.close()
        sockets.forEach { it.close() }
    }
}

class LocalHttpProxy(
    private val site: MockWebServer,
    private val siteWithoutTls: MockWebServer = site,
    user: String? = null,
    password: String = "",
    portOrAny: Int = 0,
) : LocalProxy(portOrAny) {
    private val expected = user?.let { "Proxy-Authorization: ${Credentials.basic(it, password)}" }

    override fun connectToSite(client: Socket): Socket? {
        val head = readHead(client.getInputStream())
        if (expected != null && expected !in head.lines()) {
            client.say("HTTP/1.1 407 No\r\nProxy-Authenticate: Basic\r\nConnection: close\r\n\r\n")
            return null
        }
        asked += head.split(" ")[1]
        if (!head.startsWith("CONNECT")) return Socket(HERE, siteWithoutTls.port).apply { say(head) }
        client.say("HTTP/1.1 200 OK\r\n\r\n")
        return Socket(HERE, site.port)
    }

    private fun readHead(input: InputStream): String {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) head.append(Char(DataInputStream(input).readUnsignedByte()))
        return head.toString()
    }
}

class LocalSocksProxy(
    private val site: MockWebServer,
    private val user: String? = null,
    private val password: String = "",
) : LocalProxy() {
    override fun connectToSite(client: Socket): Socket? {
        val input = DataInputStream(client.getInputStream())
        input.skipNBytes(1)
        input.readText()
        client.say(SOCKS5 + if (user == null) COME_IN else LOG_IN_FIRST)
        if (user != null && !logsIn(client, input)) return null

        input.skipNBytes(4)
        asked += "${input.readText()}:${input.readUnsignedShort()}"
        client.say(SOCKS5 + OK + OK + IP_ADDRESS + OK.repeat(6))
        return Socket(HERE, site.port)
    }

    private fun logsIn(client: Socket, input: DataInputStream): Boolean {
        input.skipNBytes(1)
        val isRight = input.readText() to input.readText() == user to password
        client.say(LOGIN + if (isRight) OK else NO)
        return isRight
    }

    private fun DataInputStream.readText() = String(readNBytes(readUnsignedByte()), Charsets.ISO_8859_1)
}

fun addressWhereNobodyAnswers(): String = ServerSocket(0, 50, HERE).use { "127.0.0.1:${it.localPort}" }

private fun Socket.say(words: String) = getOutputStream().write(words.toByteArray(Charsets.ISO_8859_1))

private fun inBackground(work: () -> Unit) {
    thread(isDaemon = true) { runCatching(work) }
}
