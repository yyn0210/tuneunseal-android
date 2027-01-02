package com.janeluo.tuneunseal.plugin.host

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** JSON envelope helpers shared by host functions. */
object PluginEnvelopes {
    fun error(code: String, message: String): String = buildJsonObject {
        put("ok", false)
        put(
            "error",
            buildJsonObject {
                put("code", code)
                put("message", message)
            },
        )
    }.toString()

    fun success(data: JsonElement): String = buildJsonObject {
        put("ok", true)
        put("data", data)
    }.toString()

    fun successData(obj: JsonObject): String = success(obj)

    fun successValue(value: JsonElement): String = success(value)

    fun stringField(obj: JsonObject, key: String): String? {
        val p = obj[key] as? JsonPrimitive ?: return null
        if (!p.isString) return null
        return p.content
    }
}
