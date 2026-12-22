package moe.radar.mihon_gateway.extension

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import java.util.concurrent.ConcurrentHashMap

const val KEIYOUSHI_KEY = "9add655a78e96c4ec7a53ef89dccb557cb5d767489fac5e785d671a5a75d4da2"

enum class Release(val packageName: String, val versionName: String, val versionCode: Int, private val file: String) {
    ASURA("eu.kanade.tachiyomi.extension.en.asurascans", "1.6.69", 106069, "tachiyomi-en.asurascans-v1.6.69"),
    FLAME("eu.kanade.tachiyomi.extension.en.flamecomics", "1.4.50", 104050, "tachiyomi-en.flamecomics-v1.4.50"),
    TRITINIA("eu.kanade.tachiyomi.extension.en.tritiniascans", "1.6.58", 106058, "tachiyomi-en.tritiniascans-v1.6.58"),
    NEWER_TRITINIA("eu.kanade.tachiyomi.extension.en.tritiniascans", "1.6.59", 106059, "tachiyomi-en.tritiniascans-v1.6.59"),
    ;

    val apk: ByteArray by lazy { read("$file.apk") }
    val jar: ByteArray by lazy { read("$file.jar") }

    private fun read(name: String) = javaClass.getResourceAsStream("/extensions/$name")!!.use { it.readBytes() }
}

class FakeRepository : AutoCloseable {
    private val server = MockWebServer()
    private val files = ConcurrentHashMap<String, MockResponse>()
    private val whenAskedFor = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    val indexUrl: String get() = url("/index.json")

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                whenAskedFor[request.path]?.complete(Unit)
                return files[request.path] ?: MockResponse().setResponseCode(503)
            }
        }
        server.start()
    }

    fun url(path: String): String = server.url(path).toString()

    fun offer(
        release: Release,
        packageName: String = release.packageName,
        versionCode: Int = release.versionCode,
        signingKey: String = KEIYOUSHI_KEY,
        apk: ByteArray = release.apk,
        apkUrl: String = url("/extension.apk"),
        jar: ByteArray? = release.jar,
    ) {
        val jarUrl = if (jar == null) "" else ""","jarUrl":"${url("/extension.jar")}""""
        val index = """
            {"signingKey":"$signingKey","extensionList":{"extensions":[{
                "name":"${release.name}","packageName":"$packageName",
                "extensionLib":"${release.versionName.substringBeforeLast('.')}",
                "versionName":"${release.versionName}","versionCode":"$versionCode",
                "resources":{"apkUrl":"$apkUrl","iconUrl":"${url("/icon.png")}"$jarUrl},
                "sources":[{"id":"1","name":"${release.name}","language":"en"}]
            }]}}
        """
        serve("/index.json", index.toByteArray())
        serve("/extension.apk", apk)
        if (jar != null) serve("/extension.jar", jar)
    }

    fun serve(path: String, content: ByteArray) {
        files[path] = MockResponse().setBody(Buffer().write(content))
    }

    fun redirect(path: String, to: String) {
        files[path] = MockResponse().setResponseCode(302).setHeader("Location", to)
    }

    fun neverAnswer(path: String): Deferred<Unit> {
        files[path] = MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
        return whenAskedFor.computeIfAbsent(path) { CompletableDeferred() }
    }

    fun goDown() = files.clear()

    override fun close() = server.shutdown()
}
