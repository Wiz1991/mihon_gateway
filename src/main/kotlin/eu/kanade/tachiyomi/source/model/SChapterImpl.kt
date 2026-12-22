@file:Suppress("ktlint:standard:property-naming")

package eu.kanade.tachiyomi.source.model

import kotlinx.serialization.json.JsonObject

class SChapterImpl : SChapter {
    override var memo = JsonObject(emptyMap())

    override lateinit var url: String

    override lateinit var name: String

    override var date_upload: Long = 0

    override var chapter_number: Float = -1f

    override var number: String? = null

    override var volume: String? = null

    override var scanlators: List<String> = emptyList()

    override var scanlator: String?
        get() = scanlators.joinToString().ifEmpty { null }
        set(groups) {
            scanlators = groups.orEmpty().split(", ").filter { it.isNotBlank() }
        }

    override var language: String? = null

    override var contentAccess: SChapter.ContentAccess = SChapter.ContentAccess.Open
}
