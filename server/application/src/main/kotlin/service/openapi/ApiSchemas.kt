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
package anystream.service.openapi

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.descriptors.nonNullOriginal
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.serializer

private val PACKAGES = listOf("anystream.models.api.", "anystream.models.", "anystream.commands.", "")
private val GENERIC = Regex("""(List|Map)<(.+)>""")
private val TEXT_FORMATS = mapOf(
    "kotlin.time.Instant" to "date-time",
    "kotlin.time.Duration" to "duration",
    "kotlinx.datetime.LocalDate" to "date",
)
private const val SCHEMAS = "#/components/schemas/"

/** Describes models as JSON schemas, from what kotlinx.serialization knows about them. */
@OptIn(ExperimentalSerializationApi::class)
internal class ApiSchemas {
    private val descriptors = sortedMapOf<String, SerialDescriptor>()
    private val schemas = sortedMapOf<String, JsonObject>()

    /** What the schemas refer to, complete once all types were described. */
    val components: JsonObject get() = JsonObject(schemas)

    /** The schema of `Model`, `Parent$Model`, `List<Model>`, `Map<Model>` with text as keys, or `Model | Other`. */
    fun typeOf(name: String): JsonObject {
        val types = name.split(" | ").map { describe(serializerOf(it).descriptor) }
        return types.singleOrNull() ?: buildJsonObject { putJsonArray("oneOf") { types.forEach { add(it) } } }
    }

    fun fieldsOf(name: String): Map<String, JsonObject> {
        val descriptor = serializerOf(name).descriptor
        return descriptor.elementNames.withIndex().associate { (index, field) ->
            field to describe(descriptor.getElementDescriptor(index).nonNullOriginal)
        }
    }

    private fun serializerOf(name: String): KSerializer<*> {
        val (container, content) = GENERIC.matchEntire(name)?.destructured
            ?: return when (name) {
                "String" -> String.serializer()
                "Boolean" -> Boolean.serializer()
                "Int" -> Int.serializer()
                else -> serializer(classOf(name))
            }
        return if (container == "List") ListSerializer(serializerOf(content)) else MapSerializer(String.serializer(), serializerOf(content))
    }

    private fun classOf(name: String): Class<*> =
        PACKAGES.firstNotNullOfOrNull { runCatching { Class.forName(it + name) }.getOrNull() }
            ?: throw IllegalArgumentException("There is no model $name")

    private fun describe(descriptor: SerialDescriptor): JsonObject {
        if (!descriptor.isNullable) return describeValue(descriptor)
        val value = describeValue(descriptor.nonNullOriginal)
        val type = value["type"] ?: return buildJsonObject {
            putJsonArray("anyOf") {
                add(value)
                addJsonObject { put("type", "null") }
            }
        }
        val types = buildJsonArray {
            add(type)
            add("null")
        }
        return JsonObject(value + ("type" to types))
    }

    private fun describeValue(descriptor: SerialDescriptor): JsonObject {
        val kind = descriptor.kind
        return when {
            kind is PrimitiveKind -> primitive(kind, descriptor.serialName)

            kind == StructureKind.LIST -> list(descriptor.getElementDescriptor(0))

            kind == StructureKind.MAP -> map(descriptor)

            // They can be anything.
            kind == SerialKind.CONTEXTUAL || kind == PolymorphicKind.OPEN -> JsonObject(emptyMap())

            descriptor.isInline -> describe(descriptor.getElementDescriptor(0))

            // The name of generic classes doesn't tell what is in them.
            descriptor.serialName.startsWith("kotlin.") -> fields(descriptor)

            else -> reference(descriptor)
        }
    }

    private fun primitive(
        kind: PrimitiveKind,
        name: String,
    ): JsonObject {
        val (type, format) = when (kind) {
            PrimitiveKind.BOOLEAN -> "boolean" to null
            PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT -> "integer" to null
            PrimitiveKind.LONG -> "integer" to "int64"
            PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> "number" to null
            PrimitiveKind.CHAR, PrimitiveKind.STRING -> "string" to TEXT_FORMATS[name]
        }
        return buildJsonObject {
            put("type", type)
            if (format != null) put("format", format)
        }
    }

    private fun list(item: SerialDescriptor): JsonObject =
        buildJsonObject {
            put("type", "array")
            put("items", describe(item))
        }

    private fun map(descriptor: SerialDescriptor): JsonObject {
        val key = descriptor.getElementDescriptor(0).let { if (it.isInline) it.getElementDescriptor(0) else it }
        val value = descriptor.getElementDescriptor(1)
        return buildJsonObject {
            if (key.kind is PrimitiveKind || key.kind == SerialKind.ENUM) {
                put("type", "object")
                put("additionalProperties", describe(value))
            } else {
                put("type", "array")
                put("description", "Each key is followed by its value.")
                putJsonObject("items") {
                    putJsonArray("anyOf") {
                        add(describe(key))
                        add(describe(value))
                    }
                }
            }
        }
    }

    private fun reference(descriptor: SerialDescriptor): JsonObject {
        val name = nameOf(descriptor)
        if (descriptors.putIfAbsent(name, descriptor) == null) {
            schemas[name] = when (descriptor.kind) {
                SerialKind.ENUM -> enumOf(descriptor)
                PolymorphicKind.SEALED -> subclasses(descriptor)
                else -> fields(descriptor)
            }
        }
        return buildJsonObject { put("\$ref", SCHEMAS + name) }
    }

    private fun enumOf(descriptor: SerialDescriptor): JsonObject =
        buildJsonObject {
            put("type", "string")
            putJsonArray("enum") { descriptor.elementNames.forEach { add(it) } }
        }

    /** Without the package, unless another model has the same name. */
    private fun nameOf(descriptor: SerialDescriptor): String {
        val name = descriptor.serialName
        val short = name
            .split('.')
            .dropWhile { it.first().isLowerCase() }
            .joinToString(".")
            .ifEmpty { name }
        return if (descriptors[short].let { it == null || it.serialName == name }) short else name
    }

    private fun fields(descriptor: SerialDescriptor): JsonObject =
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                descriptor.elementNames.forEachIndexed { index, field -> put(field, describe(descriptor.getElementDescriptor(index))) }
            }
            val required = descriptor.elementNames.filterIndexed { index, _ -> !descriptor.isElementOptional(index) }
            if (required.isNotEmpty()) putJsonArray("required") { required.forEach { add(it) } }
        }

    /** The field `type` tells which one it is. */
    private fun subclasses(descriptor: SerialDescriptor): JsonObject {
        val classes = descriptor.getElementDescriptor(1)
        return buildJsonObject {
            putJsonArray("oneOf") {
                classes.elementNames.forEachIndexed { index, type ->
                    addJsonObject {
                        putJsonArray("allOf") {
                            add(describe(classes.getElementDescriptor(index)))
                            addJsonObject {
                                put("type", "object")
                                putJsonObject("properties") { putJsonObject("type") { put("const", type) } }
                                putJsonArray("required") { add("type") }
                            }
                        }
                    }
                }
            }
        }
    }
}
