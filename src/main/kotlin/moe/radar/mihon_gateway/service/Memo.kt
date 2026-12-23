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
