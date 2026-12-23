package moe.radar.mihon_gateway.test

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import moe.radar.mihon_gateway.Gateway
import moe.radar.mihon_gateway.extension.ExtensionRelease
import moe.radar.mihon_gateway.extension.InstalledExtension
import moe.radar.mihon_gateway.proto.GetPopularMangaResponse
import moe.radar.mihon_gateway.proto.getPopularMangaRequest
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

open class FakeSource(
    override val name: String = "Fake site",
    override val baseUrl: String = "https://example.com",
    override val supportsLatest: Boolean = true,
    private val filters: FilterList = FilterList(),
    private val list: suspend (page: Int) -> MangasPage = { MangasPage(emptyList(), false) },
    private val read: suspend (asked: SManga) -> SMangaUpdate = { SMangaUpdate(it, emptyList()) },
    private val pages: suspend (asked: SChapter) -> List<Page> = { emptyList() },
) : HttpSource() {
    override val lang: String = "en"

    var filtersOfLastSearch: FilterList? = null
        private set
    val detailsAskedFor = CopyOnWriteArrayList<Boolean>()

    override fun getFilterList() = filters

    override fun headersBuilder() = super.headersBuilder().add("Referer", "$baseUrl/")

    override suspend fun getPopularManga(page: Int) = list(page)

    override suspend fun getLatestUpdates(page: Int) = list(page)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        filtersOfLastSearch = filters
        return list(page)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        check(fetchChapters)
        detailsAskedFor += fetchDetails
        return read(manga)
    }

    override suspend fun getPageList(chapter: SChapter) = pages(chapter)

    override fun getMangaUrl(manga: SManga) = baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter) = baseUrl + chapter.url
}

fun manga(url: String, fill: SManga.() -> Unit = {}): SManga = SManga.create().apply {
    this.url = url
    title = "Title of $url"
    fill()
}

fun chapter(url: String, fill: SChapter.() -> Unit = {}): SChapter = SChapter.create().apply {
    this.url = url
    name = "Name of $url"
    fill()
}

fun gatewayWith(
    vararg sources: CatalogueSource,
    isNsfw: Boolean = false,
    folder: File = File("not used"),
): Gateway = Gateway(network = GlobalContext.get().get(), extensionsFolder = folder)
    .apply { installFake(*sources, isNsfw = isNsfw) }

fun Gateway.installFake(
    vararg sources: CatalogueSource,
    isNsfw: Boolean = false,
    sourceOrFactory: Class<*> = sources.first().javaClass,
) {
    val release = ExtensionRelease(
        packageName = "example.fake",
        name = "Fake",
        versionName = "1.6.1",
        versionCode = 1,
        isNsfw = isNsfw,
        sourceOrFactoryClass = sourceOrFactory.name,
        signingKeySha256 = "key",
    )
    installed.putOrReplace(InstalledExtension(release, File("not used"), sources.toList()))
}

suspend fun popular(source: CatalogueSource, page: Int = 1): GetPopularMangaResponse =
    gatewayWith(source).service.getPopularManga(getPopularMangaRequest { sourceId = source.id; this.page = page })
