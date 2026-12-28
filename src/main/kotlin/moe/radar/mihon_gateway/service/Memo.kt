package moe.radar.mihon_gateway.service

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

fun parseMemo(memo: String): JsonObject {
    if (memo.isEmpty()) return JsonObject(emptyMap())
    return try {
        Json.parseToJsonElement(memo).jsonObject
    } catch (e: IllegalArgumentException) {
        throw refused("The memo is not a JSON object", e)
    }
}

/**
 * The memo without what it says about chapters, such as XCOMIC's `chapterEditions`.
 *
 * An extension compares that with the site and, when nothing is new, returns the chapters it was given. We keep no chapters to
 * give, so the manga would come back with none. Without these notes the extension reads all chapters again.
 */
fun JsonObject.withoutChapterNotes(): JsonObject = JsonObject(filterKeys { !it.startsWith("chapter") })
