package tv.telvy.data.youtube.innertube

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** Lenient navigation over untrusted JSON: wrong types read as absent, never throw. */
internal fun JsonElement?.obj(key: String): JsonObject? = (this as? JsonObject)?.get(key) as? JsonObject

internal fun JsonElement?.arr(key: String): JsonArray? = (this as? JsonObject)?.get(key) as? JsonArray

internal fun JsonElement?.str(key: String): String? =
    ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonElement?.bool(key: String): Boolean? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.let {
    it.booleanOrNull ?: it.content.toBooleanStrictOrNull()
}

internal fun JsonElement?.number(key: String): Double? =
    ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.let { it.doubleOrNull ?: it.content.toDoubleOrNull() }

/** `{"simpleText": …}` or `{"runs": [{"text": …}, …]}`. */
internal fun JsonElement?.text(): String? {
    val obj = this as? JsonObject ?: return null
    return obj.str("simpleText")
        ?: obj.arr("runs")?.joinToString("") { it.str("text").orEmpty() }?.takeIf { it.isNotEmpty() }
}

/** Objects stored under [key] anywhere below [root], in document order; [skip] keys are not descended into. */
internal fun findAll(root: JsonElement?, key: String, skip: Set<String> = emptySet()): List<JsonObject> =
    findAll(root, key) { it in skip }

/** Objects stored under [key] anywhere below [root], in document order; keys matching [skip] are not descended into. */
internal fun findAll(root: JsonElement?, key: String, skip: (String) -> Boolean): List<JsonObject> {
    val found = mutableListOf<JsonObject>()
    fun visit(element: JsonElement) {
        when (element) {
            is JsonObject -> element.forEach { (name, value) ->
                if (name == key && value is JsonObject) found += value
                if (name != key && !skip(name)) visit(value)
            }
            is JsonArray -> element.forEach(::visit)
            is JsonPrimitive -> Unit
        }
    }
    root?.let(::visit)
    return found
}

internal fun findFirst(root: JsonElement?, key: String, skip: Set<String> = emptySet()): JsonObject? =
    findAll(root, key, skip).firstOrNull()

/** Breadth-first: `(key, object)` pairs whose key is in [keys], shallowest first. */
internal fun findShallow(root: JsonElement?, keys: Set<String>): List<Pair<String, JsonObject>> {
    val found = mutableListOf<Pair<String, JsonObject>>()
    val queue = ArrayDeque<JsonElement>()
    root?.let(queue::add)
    while (queue.isNotEmpty()) {
        val element = queue.removeFirst()
        if (element is JsonObject) {
            element.filter { (name, value) -> name in keys && value is JsonObject }
                .forEach { (name, value) -> found += name to (value as JsonObject) }
            queue.addAll(element.values)
        } else if (element is JsonArray) {
            queue.addAll(element)
        }
    }
    return found
}
