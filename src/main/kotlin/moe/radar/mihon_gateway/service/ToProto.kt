package moe.radar.mihon_gateway.service

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SChapter.ContentAccess
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import moe.radar.mihon_gateway.extension.InstalledExtension
import moe.radar.mihon_gateway.network.VotedGroup
import moe.radar.mihon_gateway.picture.PlainPicture
import moe.radar.mihon_gateway.proto.Chapter
import moe.radar.mihon_gateway.proto.CookieData
import moe.radar.mihon_gateway.proto.Extension
import moe.radar.mihon_gateway.proto.GroupVotes
import moe.radar.mihon_gateway.proto.Manga
import moe.radar.mihon_gateway.proto.Source
import moe.radar.mihon_gateway.proto.chapter
import moe.radar.mihon_gateway.proto.cookieData
import moe.radar.mihon_gateway.proto.extension
import moe.radar.mihon_gateway.proto.externalLink
import moe.radar.mihon_gateway.proto.groupVotes
import moe.radar.mihon_gateway.proto.manga
import moe.radar.mihon_gateway.proto.page
import moe.radar.mihon_gateway.proto.source
import okhttp3.Cookie
import suwayomi.tachidesk.manga.impl.extension.github.OnlineExtension
import kotlin.time.Instant
import moe.radar.mihon_gateway.proto.Page as ProtoPage

private const val HOW_EXTENSIONS_WRITE_NO_NUMBER = "nan"
private val LOCALHOST_PLACEHOLDER = Regex("^https?://(localhost|127\\.0\\.0\\.1)(?=/)")
private val TYPES_FROM_SPECIFIC_TO_GENERIC = listOf("manhwa", "manhua", "novel", "comic", "manga")

fun toProto(offer: OnlineExtension, running: InstalledExtension?): Extension = extension {
    pkgName = offer.pkgName
    name = offer.name
    versionName = running?.release?.versionName ?: offer.versionName
    versionCode = running?.release?.versionCode ?: offer.versionCode
    lang = offer.lang
    isNsfw = offer.isNsfw
    isInstalled = running != null
    hasUpdate = running != null && running.release.versionCode < offer.versionCode
    iconUrl = offer.iconUrl
}

fun notOfferedToProto(running: InstalledExtension): Extension = extension {
    pkgName = running.release.packageName
    name = running.release.name
    versionName = running.release.versionName
    versionCode = running.release.versionCode
    lang = running.sourcesById.values.map { it.lang }.distinct().singleOrNull() ?: "all"
    isNsfw = running.release.isNsfw
    isInstalled = true
}

fun toProto(from: CatalogueSource, running: InstalledExtension, icon: String): Source = source {
    id = from.id
    name = from.name
    lang = from.lang
    supportsLatest = from.supportsLatest
    // Every source has the gateway's proxy switch, even when the extension offers no settings.
    isConfigurable = true
    isNsfw = running.release.isNsfw
    baseUrl = (from as? HttpSource)?.baseUrl.orEmpty()
    iconUrl = icon
    extension = running.release.packageName
}

fun toProto(from: SManga, source: CatalogueSource): Manga = manga {
    val genres = from.genre.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }

    sourceId = source.id
    url = from.url
    webUrl = webUrlOrEmpty(source) { it.getMangaUrl(from) }
    memo = from.memo.toString()
    title = from.title
    altTitles += from.altTitles
    author = from.author.orEmpty()
    artist = from.artist.orEmpty()
    description = from.description.orEmpty()
    genre += genres
    type = typeAmong(genres)
    status = statusName(from.status)
    contentRating = from.contentRating?.name.orEmpty().lowercase()
    language = from.language.orEmpty()
    originalLanguage = from.originalLanguage.orEmpty()
    thumbnailUrl = publicUrl(from.thumbnail_url.orEmpty(), source)
    trackerIds.putAll(from.trackers.mapKeys { (tracker) -> tracker.name.lowercase() })
    externalLinks += from.externalLinks.map {
        externalLink {
            label = it.label
            url = it.url
            language = it.language.orEmpty()
        }
    }
}

fun urlAndMemoToProto(from: SManga): Manga = manga {
    url = from.url
    memo = from.memo.toString()
}

fun toProto(from: SChapter, source: CatalogueSource, now: Instant): Chapter = chapter {
    val access = from.contentAccess

    url = from.url
    webUrl = webUrlOrEmpty(source) { it.getChapterUrl(from) }
    memo = from.memo.toString()
    name = from.name
    number = chapterNumber(from)
    volume = emptyWhenNoNumber(from.volume)
    groups += from.scanlators
    language = from.language.orEmpty()
    dateUpload = from.date_upload
    locked = access is ContentAccess.Locked || (access is ContentAccess.Scheduled && access.unlockAt > now)
    if (access is ContentAccess.Scheduled) opensAt = access.unlockAt.toEpochMilliseconds()
}

fun toProto(from: VotedGroup): GroupVotes = groupVotes {
    group = from.name
    votes = from.score
}

fun toProto(from: Page, plainPicture: PlainPicture?): ProtoPage = page {
    imageUrl = plainPicture?.address ?: from.imageUrl.orEmpty()
    pageUrl = from.url
    headers.putAll(plainPicture?.headers.orEmpty())
    needsGateway = plainPicture == null
}

fun toProto(from: Cookie): CookieData = cookieData {
    name = from.name
    value = from.value
    domain = from.domain
    path = from.path
    secure = from.secure
    httpOnly = from.httpOnly
    expiresAt = from.expiresAt
}

private fun webUrlOrEmpty(source: CatalogueSource, build: (HttpSource) -> String): String =
    if (source is HttpSource) runCatching { build(source) }.getOrDefault("") else ""

private fun publicUrl(url: String, source: CatalogueSource): String {
    val pathOnSite = url.replace(LOCALHOST_PLACEHOLDER, "")
    return if (source is HttpSource && pathOnSite.startsWith("/")) source.baseUrl + pathOnSite else url
}

private fun typeAmong(genres: List<String>): String =
    TYPES_FROM_SPECIFIC_TO_GENERIC.firstOrNull { type -> genres.any { it.equals(type, ignoreCase = true) } }.orEmpty()

private fun statusName(status: Int): String = when (status) {
    SManga.ONGOING -> "ONGOING"
    SManga.COMPLETED -> "COMPLETED"
    SManga.LICENSED -> "LICENSED"
    SManga.PUBLISHING_FINISHED -> "PUBLISHING_FINISHED"
    SManga.CANCELLED -> "CANCELLED"
    SManga.ON_HIATUS -> "ON_HIATUS"
    else -> "UNKNOWN"
}

private fun chapterNumber(chapter: SChapter): String {
    if (chapter.number != null) return emptyWhenNoNumber(chapter.number)
    return emptyWhenNegativeOrInfinite(chapter.chapter_number)
}

private fun emptyWhenNoNumber(text: String?): String =
    if (text.equals(HOW_EXTENSIONS_WRITE_NO_NUMBER, ignoreCase = true)) "" else text.orEmpty()

private fun emptyWhenNegativeOrInfinite(number: Float): String =
    if (number < 0 || !number.isFinite()) "" else number.toBigDecimal().stripTrailingZeros().toPlainString()
