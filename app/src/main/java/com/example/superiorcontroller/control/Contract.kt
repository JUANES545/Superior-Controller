package com.example.superiorcontroller.control

import org.json.JSONArray
import org.json.JSONObject

internal class Action(
    val name: String,
    val description: String,
    val schema: JSONObject,
    val run: suspend ControlSession.(JSONObject) -> JSONObject
)

internal fun capabilities() = JSONObject().put("version", VERSION).put("tools",
    JSONArray(catalog.values.map {
        JSONObject().put("name", it.name).put("description", it.description).put("inputSchema", it.schema)
    })
)

internal fun fields(vararg entries: Pair<String, JSONObject>, required: Boolean = true) =
    JSONObject().put("type", "object").put("additionalProperties", false)
        .put("properties", JSONObject(entries.toMap()))
        .put("required", JSONArray(if (required) entries.map { it.first } else emptyList()))

internal fun type(type: String) = JSONObject().put("type", type)
internal fun choices(vararg values: String) = type("string").put("enum", JSONArray(values.toList()))
internal fun range(min: Int, max: Int, integer: Boolean = false) =
    type(if (integer) "integer" else "number").put("minimum", min).put("maximum", max)
internal fun array(items: JSONObject, max: Int) =
    type("array").put("minItems", 1).put("maxItems", max).put("items", items)

internal fun validate(schema: JSONObject, value: Any, path: String = "arguments") {
    val error = "invalid:$path"
    when (schema.getString("type")) {
        "object" -> {
            val obj = value as? JSONObject ?: throw CommandError(error)
            val properties = schema.getJSONObject("properties")
            val required = schema.getJSONArray("required")
            for (i in 0 until required.length()) {
                val name = required.getString(i)
                ensure(obj.has(name), "missing:$path.$name")
            }
            ensure(obj.length() >= schema.optInt("minProperties", 0), error)
            for (key in obj.keys()) {
                ensure(properties.has(key), "unknown_field:$path")
                validate(properties.getJSONObject(key), obj.get(key), "$path.$key")
            }
        }
        "array" -> {
            val list = value as? JSONArray ?: throw CommandError(error)
            ensure(list.length() in schema.getInt("minItems")..schema.getInt("maxItems"), error)
            for (i in 0 until list.length()) validate(schema.getJSONObject("items"), list.get(i), "$path[$i]")
            if (schema.optBoolean("uniqueItems")) {
                ensure((0 until list.length()).map { list.get(it) }.distinct().size == list.length(), error)
            }
        }
        "string" -> {
            val text = value as? String ?: throw CommandError(error)
            ensure(text.isNotBlank() && text.length <= schema.optInt("maxLength", 80) &&
                text.none { it.isISOControl() }, error)
            schema.optJSONArray("enum")?.let { allowed ->
                ensure((0 until allowed.length()).any { allowed.getString(it) == text }, error)
            }
            if (schema.has("pattern")) ensure(Regex(schema.getString("pattern")).matches(text), error)
        }
        "integer", "number" -> {
            val number = (value as? Number)?.toDouble() ?: throw CommandError(error)
            ensure(number in schema.getDouble("minimum")..schema.getDouble("maximum"), error)
            if (schema.getString("type") == "integer") ensure(number % 1.0 == 0.0, error)
        }
        "boolean" -> ensure(value is Boolean && (!schema.has("const") || value == schema.getBoolean("const")), error)
        else -> throw CommandError("invalid_schema")
    }
}
