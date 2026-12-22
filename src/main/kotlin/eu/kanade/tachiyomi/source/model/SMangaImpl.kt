@file:Suppress("ktlint:standard:property-naming")

package eu.kanade.tachiyomi.source.model

import kotlinx.serialization.json.JsonObject

class SMangaImpl : SManga {
    override var memo = JsonObject(emptyMap())

    override lateinit var url: String

    override lateinit var title: String

    override var altTitles: List<String> = emptyList()

    override var artist: String? = null

    override var author: String? = null

    override var description: String? = null

    override var genre: String? = null

    override var status: Int = 0

    override var thumbnail_url: String? = null

    override var language: String? = null

    override var originalLanguage: String? = null

    override var contentRating: SManga.ContentRating? = null

    override var externalLinks: List<SManga.ExternalLink> = emptyList()

    override var trackers: Map<SManga.Tracker, String> = emptyMap()

    override var update_strategy: UpdateStrategy = UpdateStrategy.ALWAYS_UPDATE

    override var initialized: Boolean = false
}
