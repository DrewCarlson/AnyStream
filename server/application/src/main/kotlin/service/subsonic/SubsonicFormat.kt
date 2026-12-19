/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.service.subsonic

import anystream.service.dlna.escapeXml
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val API_VERSION = "1.16.1"
private const val NAMESPACE = "http://subsonic.org/restapi"
private const val ROOT = "subsonic-response"

/** The content of an element, which is no attribute. */
private const val TEXT = "value"

/** The codes that apps know. */
internal enum class SubsonicError(
    val code: Int,
) {
    GENERIC(0),
    MISSING_PARAMETER(10),
    WRONG_LOGIN(40),
    UNSUPPORTED_LOGIN(42),
    CONFLICTING_LOGIN(43),
    INVALID_KEY(44),
    NOT_ALLOWED(50),
    NOT_FOUND(70),
}

internal class SubsonicException(
    val error: SubsonicError,
    override val message: String,
) : Exception(message)

internal fun notFound(): Nothing = throw SubsonicException(SubsonicError.NOT_FOUND, "Not found")

/** An object of a response with texts, numbers, booleans, other objects and lists of them. Those that are null are left out. */
internal fun subsonicObject(vararg values: Pair<String, Any?>): JsonObject =
    JsonObject(values.mapNotNull { (name, value) -> value?.let { name to it.toJson() } }.toMap())

private fun Any.toJson(): JsonElement =
    when (this) {
        is JsonElement -> this
        is String -> JsonPrimitive(this)
        is Number -> JsonPrimitive(this)
        is Boolean -> JsonPrimitive(this)
        is List<*> -> JsonArray(map { checkNotNull(it).toJson() })
        else -> error("${this::class} has no form in a response")
    }

private val serverVersion: String = SubsonicException::class.java.`package`?.implementationVersion ?: "unknown"

private fun createResponse(
    status: String,
    content: JsonObject,
): JsonObject {
    val head = subsonicObject(
        "status" to status,
        "version" to API_VERSION,
        "type" to "AnyStream",
        "serverVersion" to serverVersion,
        "openSubsonic" to true,
    )
    return JsonObject(head + content)
}

internal fun subsonicResponse(content: JsonObject = subsonicObject()): JsonObject = createResponse("ok", content)

internal fun subsonicFailure(e: SubsonicException): JsonObject =
    createResponse("failed", subsonicObject("error" to subsonicObject("code" to e.error.code, "message" to e.message)))

internal fun JsonObject.toSubsonicJson(): String = JsonObject(mapOf(ROOT to this)).toString()

/** Texts and numbers become attributes, objects and lists become elements. */
internal fun JsonObject.toSubsonicXml(): String =
    buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
        appendElement(ROOT, JsonObject(mapOf("xmlns" to JsonPrimitive(NAMESPACE)) + this@toSubsonicXml))
    }

private fun StringBuilder.appendElement(
    name: String,
    element: JsonElement,
) {
    when (element) {
        is JsonArray -> {
            element.forEach { appendElement(name, it) }
        }

        is JsonPrimitive -> {
            append("<$name>${escapeXml(element.content)}</$name>")
        }

        is JsonObject -> {
            append("<$name")
            element.forEach { (key, value) ->
                if (value is JsonPrimitive && key != TEXT) append(" $key=\"${escapeXml(value.content)}\"")
            }
            append('>')
            element.forEach { (key, value) ->
                when {
                    value !is JsonPrimitive -> appendElement(key, value)
                    key == TEXT -> append(escapeXml(value.content))
                }
            }
            append("</$name>")
        }
    }
}
