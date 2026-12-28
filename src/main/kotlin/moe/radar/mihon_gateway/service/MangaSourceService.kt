package moe.radar.mihon_gateway.service

import moe.radar.mihon_gateway.network.ProxyPool
import moe.radar.mihon_gateway.proto.ClearCookiesRequest
import moe.radar.mihon_gateway.proto.Empty
import moe.radar.mihon_gateway.proto.GetCookiesRequest
import moe.radar.mihon_gateway.proto.GetImageRequest
import moe.radar.mihon_gateway.proto.GetLatestMangaRequest
import moe.radar.mihon_gateway.proto.GetPopularMangaRequest
import moe.radar.mihon_gateway.proto.GetRequestLimitRequest
import moe.radar.mihon_gateway.proto.GetSourcePreferencesRequest
import moe.radar.mihon_gateway.proto.ImportWebshareProxiesRequest
import moe.radar.mihon_gateway.proto.InstallExtensionRequest
import moe.radar.mihon_gateway.proto.ListExtensionsRequest
import moe.radar.mihon_gateway.proto.ListPagesRequest
import moe.radar.mihon_gateway.proto.ListSourcesRequest
import moe.radar.mihon_gateway.proto.MangaSourceServiceGrpcKt.MangaSourceServiceCoroutineImplBase
import moe.radar.mihon_gateway.proto.ReadMangaRequest
import moe.radar.mihon_gateway.proto.RemoveWebshareProxyRequest
import moe.radar.mihon_gateway.proto.SearchMangaRequest
import moe.radar.mihon_gateway.proto.SetCookiesRequest
import moe.radar.mihon_gateway.proto.SetSourcePreferenceRequest
import moe.radar.mihon_gateway.proto.UninstallExtensionRequest
import moe.radar.mihon_gateway.proto.UpdateExtensionRequest
import moe.radar.mihon_gateway.proto.webshareProxies
import java.io.IOException

class MangaSourceService(
    private val extensions: ExtensionCalls,
    private val sources: SourceCalls,
    private val manga: MangaCalls,
    private val pages: PageCalls,
    private val cookies: CookieCalls,
    private val proxies: ProxyPool,
) : MangaSourceServiceCoroutineImplBase() {
    override suspend fun listExtensions(request: ListExtensionsRequest) = extensions.list()
    override suspend fun installExtension(request: InstallExtensionRequest) = done { extensions.install(request) }
    override suspend fun updateExtension(request: UpdateExtensionRequest) = done { extensions.update(request) }
    override suspend fun uninstallExtension(request: UninstallExtensionRequest) = done { extensions.uninstall(request) }

    override suspend fun listSources(request: ListSourcesRequest) = sources.list()
    override suspend fun getSourcePreferences(request: GetSourcePreferencesRequest) = sources.preferences(request.sourceId)
    override suspend fun setSourcePreference(request: SetSourcePreferenceRequest) = sources.changePreference(request)
    override suspend fun getRequestLimit(request: GetRequestLimitRequest) = sources.requestLimit(request.sourceId)

    override suspend fun getPopularManga(request: GetPopularMangaRequest) = manga.popular(request)
    override suspend fun getLatestManga(request: GetLatestMangaRequest) = manga.latest(request)
    override suspend fun searchManga(request: SearchMangaRequest) = manga.search(request)
    override suspend fun readManga(request: ReadMangaRequest) = manga.read(request)
    override suspend fun listPages(request: ListPagesRequest) = pages.list(request)
    override suspend fun getImage(request: GetImageRequest) = pages.image(request)

    override suspend fun getWebshareProxies(request: Empty) = webshareProxies { addresses += proxies.addresses() }

    override suspend fun importWebshareProxies(request: ImportWebshareProxiesRequest) =
        updateProxies { proxies.add(request.text) }

    override suspend fun removeWebshareProxy(request: RemoveWebshareProxyRequest) =
        updateProxies { proxies.remove(request.address) }

    private inline fun updateProxies(change: () -> List<String>) = try {
        webshareProxies { addresses += change() }
    } catch (failure: IllegalArgumentException) {
        throw refused(failure.message ?: "Invalid proxy")
    } catch (_: IOException) {
        throw refused("Proxy storage unavailable")
    }

    override suspend fun setCookies(request: SetCookiesRequest) = done { cookies.setCookies(request) }
    override suspend fun getCookies(request: GetCookiesRequest) = cookies.getCookies(request)
    override suspend fun clearCookies(request: ClearCookiesRequest) = done { cookies.clearCookies(request) }

    private inline fun done(change: () -> Unit): Empty {
        change()
        return Empty.getDefaultInstance()
    }
}
