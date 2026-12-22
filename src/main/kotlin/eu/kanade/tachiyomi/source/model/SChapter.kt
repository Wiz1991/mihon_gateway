@file:Suppress("ktlint:standard:property-naming")

package eu.kanade.tachiyomi.source.model

import java.io.Serializable
import kotlin.time.Instant
import kotlinx.serialization.json.JsonObject

interface SChapter : Serializable {
    var memo: JsonObject

    var url: String

    var name: String

    var date_upload: Long

    var chapter_number: Float

    var number: String?

    var volume: String?

    var scanlator: String?

    var scanlators: List<String>

    var language: String?

    var contentAccess: ContentAccess

    sealed interface ContentAccess {
        data object Open : ContentAccess

        data object Unlocked : ContentAccess

        data object Locked : ContentAccess

        data class Scheduled(val unlockAt: Instant) : ContentAccess
    }

    companion object {
        fun create(): SChapter = SChapterImpl()
    }
}
