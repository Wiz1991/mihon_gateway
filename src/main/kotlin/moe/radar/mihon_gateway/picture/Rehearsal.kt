package moe.radar.mihon_gateway.picture

import okhttp3.OkHttpClient
import okhttp3.Request

class Rehearsal(client: OkHttpClient, gatewaysClient: OkHttpClient) {
    private val stage = OkHttpClient.Builder().apply {
        interceptors() += client.interceptors - gatewaysClient.interceptors.toSet()
        interceptors() += client.networkInterceptors - gatewaysClient.networkInterceptors.toSet()
    }.build()

    fun send(asked: Request) = stage.newBuilder().addInterceptor(InventedSite()).build().newCall(asked).execute().close()

    fun requestThatGivesTheFinishedPicture(asked: Request): Request? {
        val site = InventedSite()
        val call = stage.newBuilder().addInterceptor(site).build().newCall(asked)

        val isFinished = call.execute().use(site::arrivedUntouched)

        return site.onlyRequest.takeIf { isFinished }
    }
}
