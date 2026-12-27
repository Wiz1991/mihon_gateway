package eu.kanade.tachiyomi.network

import android.content.Context
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.withLock
import java.net.CookieStore
import java.net.HttpCookie
import java.net.URI
import java.util.concurrent.locks.ReentrantLock
import kotlin.time.Duration.Companion.seconds

// from TachiWeb-Server
class PersistentCookieStore(
    context: Context,
) : CookieStore {
    private val cookieMap = mutableMapOf<String, List<Cookie>>()
    private val prefs = context.getSharedPreferences("cookie_store", Context.MODE_PRIVATE)

    private val lock = ReentrantLock()

    init {
        lock.withLock {
            val domains =
                prefs.all.keys
                    .map { it.substringBeforeLast(".") }
                    .toSet()
            val domainsToSave = mutableSetOf<String>()
            domains.forEach { domain ->
                val cookies = prefs.getStringSet(domain, emptySet())
                if (!cookies.isNullOrEmpty()) {
                    try {
                        val url = "https://$domain".toHttpUrlOrNull() ?: return@forEach
                        val nonExpiredCookies =
                            cookies
                                .mapNotNull { Cookie.parse(url, it) }
                                .filter { !it.hasExpired() }
                                .groupBy { it.domain }
                                .mapValues { it.value.distinctBy { it.name to it.path } }
                        nonExpiredCookies.forEach { (domain, cookies) ->
                            cookieMap[domain] = cookies
                            domainsToSave.add(domain)
                        }
                        domainsToSave.add(domain)
                    } catch (_: Exception) {
                        // Ignore
                    }
                }
            }
            saveToDisk(domainsToSave)
        }
    }

    fun addAll(
        url: HttpUrl,
        cookies: List<Cookie>,
    ) {
        store(cookies)
    }

    // Chromium can normalize cookie attributes on import. Compare its two snapshots, and
    // leave alone any cookie that a concurrent HTTP response has changed since import.
    fun applyBrowserChanges(initial: List<Cookie>, before: List<Cookie>, after: List<Cookie>) = lock.withLock {
        fun key(c: Cookie) = Triple(c.domain, c.path, c.name)
        val sent = initial.associateBy(::key)
        val old = before.associateBy(::key)
        val latest = after.associateBy(::key)
        val changes = (old.keys + latest.keys).mapNotNull { id ->
            if (old[id] == latest[id]) return@mapNotNull null
            val current = cookieMap[id.first]?.find { key(it) == id }
            if (current != sent[id]) return@mapNotNull null
            latest[id] ?: old.getValue(id).newBuilder().expiresAt(0).build()
        }
        store(changes)
    }

    private fun store(cookies: List<Cookie>) = lock.withLock {
        val byDomain = cookies.groupBy { it.domain }
        for ((domain, updates) in byDomain) {
            val current = cookieMap[domain].orEmpty().associateByTo(linkedMapOf()) { it.name to it.path }
            for (cookie in updates) {
                val key = cookie.name to cookie.path
                if (cookie.hasExpired()) current.remove(key) else current[key] = cookie
            }
            if (current.isEmpty()) cookieMap.remove(domain) else cookieMap[domain] = current.values.toList()
        }
        if (byDomain.isNotEmpty()) saveToDisk(byDomain.keys)
    }

    override fun removeAll(): Boolean =
        lock.withLock {
            val wasNotEmpty = cookieMap.isNotEmpty()
            prefs.edit().clear().apply()
            cookieMap.clear()
            wasNotEmpty
        }

    fun remove(uri: URI) {
        val url = uri.toURL()
        lock.withLock {
            prefs.edit().remove(url.host).apply()
            cookieMap.remove(url.host)
        }
    }

    override fun get(uri: URI): List<HttpCookie> {
        val url = uri.toURL()
        return get(url.toHttpUrlOrNull()!!).map {
            it.toHttpCookie()
        }
    }

    fun get(url: HttpUrl): List<Cookie> =
        forHost(url.host).filter { it.matches(url) }.sortedByDescending { it.path.length }

    // Management calls need all paths, even when the caller supplied only the site's root.
    fun forHost(host: String): List<Cookie> = lock.withLock {
        cookieMap.entries
            .filter { host == it.key || host.endsWith("." + it.key) }
            .flatMap { it.value }
            .filter { !it.hasExpired() && (!it.hostOnly || it.domain == host) }
    }

    override fun add(uri: URI?, cookie: HttpCookie) {
        cookie.toCookie(uri?.host)?.let { store(listOf(it)) }
    }

    override fun getCookies(): List<HttpCookie> = getStoredCookies().map { it.toHttpCookie() }

    fun getStoredCookies(): List<Cookie> = lock.withLock {
        cookieMap.values.flatten().filterNot { it.hasExpired() }
    }

    override fun getURIs(): List<URI> =
        lock.withLock {
            cookieMap.keys.toList().map {
                URI("http://$it")
            }
        }

    override fun remove(
        uri: URI?,
        cookie: HttpCookie,
    ): Boolean =
        lock.withLock {
            val cookie = cookie.toCookie(uri?.host) ?: return@withLock false
            val cookies = cookieMap[cookie.domain].orEmpty()
            val index =
                cookies.indexOfFirst {
                    it.name == cookie.name &&
                        it.path == cookie.path
                }
            if (index >= 0) {
                val newList = cookies.toMutableList()
                newList.removeAt(index)
                cookieMap[cookie.domain] = newList.toList()
                saveToDisk(setOf(cookie.domain))
                true
            } else {
                false
            }
        }

    private fun saveToDisk(domains: Set<String>) {
        // Get cookies to be stored in disk
        prefs
            .edit()
            .apply {
                domains.forEach { domain ->
                    val newValues =
                        cookieMap[domain]
                            .orEmpty()
                            .asSequence()
                            .filter { it.persistent && !it.hasExpired() }
                            .map(Cookie::toString)
                            .toSet()
                    if (newValues.isNotEmpty()) {
                        remove(domain)
                        putStringSet(domain, newValues)
                    } else {
                        remove(domain)
                    }
                }
            }.apply()
    }

    private fun Cookie.hasExpired() = System.currentTimeMillis() >= expiresAt

    private fun HttpCookie.toCookie(urlDomain: String?): Cookie? {
        return Cookie
            .Builder()
            .name(name)
            .value(value)
            .domain((domain ?: urlDomain ?: return null).removePrefix("."))
            .path(path ?: "/")
            .also {
                if (maxAge != -1L) {
                    it.expiresAt(System.currentTimeMillis() + maxAge.seconds.inWholeMilliseconds)
                }
                if (secure) {
                    it.secure()
                }
                if (isHttpOnly) {
                    it.httpOnly()
                }
                if (domain == null || !domain.startsWith('.')) {
                    it.hostOnlyDomain(domain ?: requireNotNull(urlDomain))
                }
            }.build()
    }

    private fun Cookie.toHttpCookie(): HttpCookie {
        val it = this
        return HttpCookie(it.name, it.value).apply {
            domain =
                if (hostOnly) {
                    it.domain
                } else {
                    "." + it.domain
                }
            path = it.path
            secure = it.secure
            maxAge =
                if (!it.persistent) {
                    -1
                } else {
                    (it.expiresAt - System.currentTimeMillis() + 999).coerceAtLeast(0) / 1000
                }

            isHttpOnly = it.httpOnly
        }
    }
}
