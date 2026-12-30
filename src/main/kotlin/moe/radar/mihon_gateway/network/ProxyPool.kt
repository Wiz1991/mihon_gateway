package moe.radar.mihon_gateway.network

import moe.radar.mihon_gateway.telemetry.ProxyUse
import java.net.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.time.Duration

private const val MAX_PROXIES = 500
private const val MAX_IMPORT_LENGTH = 65_536
private val WEBSHARE = Regex("""([0-9]{1,3}(?:\.[0-9]{1,3}){3}):([0-9]{1,5})(?::([^:\s]{1,128}):(\S{1,256}))?""")

class ProxyPool(
    private val configured: List<ProxyServer>,
    private val rotateEvery: Duration?,
    private val publicSockets: PublicSocketFactory,
    private val file: Path,
) : ProxyUse {
    private var imported = readFile()

    @Volatile
    var current = selector(imported.values)
        private set

    @Synchronized
    fun addresses() = imported.keys.toList()

    @Synchronized
    fun add(text: String): List<String> {
        require(text.length <= MAX_IMPORT_LENGTH) { "List too large" }
        val additions = parse(text)
        require(additions.isNotEmpty()) { "Empty list" }
        return save(imported + additions)
    }

    @Synchronized
    fun remove(address: String): List<String> {
        require(address in imported) { "Unknown proxy" }
        return save(imported - address)
    }

    override fun nameOf(proxy: Proxy) = current?.nameOf(proxy)

    override fun restingByName() = current?.restingByName().orEmpty()

    private fun selector(additions: Collection<ProxyServer>): SiteProxySelector? {
        val all = configured + additions
        return if (all.isEmpty()) null else SiteProxySelector(ProxyRotation(all, rotateEvery), publicSockets)
    }

    private fun readFile(): Map<String, ProxyServer> {
        if (Files.notExists(file)) return emptyMap()
        val notInTheSettings = Files.readAllLines(file).filter { line -> configured.none { "$line:".startsWith("${it.name}:") } }
        return parse(notInTheSettings.joinToString("\n"))
    }

    private fun save(next: Map<String, ProxyServer>): List<String> {
        require(next.size <= MAX_PROXIES) { "Proxy limit" }
        val updated = selector(next.values)
        Files.createDirectories(file.parent)
        val temporary = Files.createTempFile(file.parent, ".webshare-", ".tmp")
        try {
            Files.write(temporary, next.values.map { proxy ->
                proxy.name + (proxy.login?.let { ":${it.user}:${it.password}" } ?: "")
            })
            Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
        imported = next
        current = updated
        return addresses()
    }

    private fun parse(text: String): Map<String, ProxyServer> = buildMap {
        text.removePrefix("\uFEFF").lineSequence().forEachIndexed { index, raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEachIndexed
            val proxy = parseProxy(line, index + 1)
            require(configured.none { it.name == proxy.name }) { "Configured proxy on line ${index + 1}" }
            put(proxy.name, proxy)
            require(size <= MAX_PROXIES) { "Proxy limit" }
        }
    }

    private fun parseProxy(line: String, number: Int): ProxyServer {
        val error = "Invalid proxy on line $number"
        require(line.all { it in '!'..'~' }) { error }
        val (host, port, user, password) = requireNotNull(WEBSHARE.matchEntire(line)) { error }.destructured
        require(host.split('.').all { it.toInt() <= 255 && it.toInt().toString() == it }) { error }
        require(port.toInt() in 1..65535) { error }
        try {
            publicSockets.requirePublic(host)
        } catch (_: PrivateAddressException) {
            throw IllegalArgumentException(error)
        }
        val login = if (user.isEmpty()) null else Login(user, password)
        return ProxyServer(Proxy.Type.HTTP, host, port.toInt(), login)
    }
}
