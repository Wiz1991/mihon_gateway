package moe.radar.mihon_gateway.extension

import com.google.common.io.ByteStreams
import eu.kanade.tachiyomi.network.GET
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import suwayomi.tachidesk.manga.impl.extension.github.ExtensionGithubApi.hop as requestOverHttpsOnly
import suwayomi.tachidesk.manga.impl.extension.github.ExtensionGithubApi.plain as withoutAutomaticRedirects
import java.io.File
import java.util.concurrent.TimeUnit

private const val MAX_MIB = 64L
private const val MAX_BYTES = MAX_MIB * 1024 * 1024

class ExtensionDownload(client: OkHttpClient) {
    private val client = withoutAutomaticRedirects(client.newBuilder().callTimeout(5, TimeUnit.MINUTES).build())

    suspend fun save(url: String, target: File) {
        requestOverHttpsOnly(client, GET(url, cache = CacheControl.FORCE_NETWORK)).use { response ->
            check(response.isSuccessful) { "Failed to download artifact: ${response.code}" }
            target.outputStream().use { file ->
                ByteStreams.limit(response.body.byteStream(), MAX_BYTES + 1).copyTo(file)
            }
        }
        require(target.length() <= MAX_BYTES) { "Extension artifact exceeds $MAX_MIB MiB" }
    }
}
