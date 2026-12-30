package moe.radar.mihon_gateway.image

import okhttp3.OkHttpClient
import okhttp3.Request

class DryRun(client: OkHttpClient, gatewayClient: OkHttpClient) {
    private val stage = OkHttpClient.Builder().apply {
        interceptors() += client.interceptors - gatewayClient.interceptors.toSet()
        interceptors() += client.networkInterceptors - gatewayClient.networkInterceptors.toSet()
    }.build()

    fun send(request: Request) = stage.newBuilder().addInterceptor(FakeSite()).build().newCall(request).execute().close()

    fun findRequestForUnchangedImage(request: Request): Request? {
        val site = FakeSite()
        val call = stage.newBuilder().addInterceptor(site).build().newCall(request)

        val isFinished = call.execute().use(site::isUnchanged)

        return site.onlyRequest.takeIf { isFinished }
    }
}
