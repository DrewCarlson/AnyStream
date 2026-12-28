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
package anystream.service.imports.programs

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

internal const val FIELD_ADDRESS = "baseUrl"
internal const val FIELD_CATEGORY = "movieCategory"
internal const val FIELD_IMPORTED_CATEGORY = "movieImportedCategory"
internal const val FIELD_SHOW_CATEGORY = "tvCategory"
internal const val FIELD_IMPORTED_SHOW_CATEGORY = "tvImportedCategory"
internal const val FIELD_MINIMUM_SEEDERS = "minimumSeeders"
internal const val FIELD_RATIO = "seedCriteria.seedRatio"
internal const val FIELD_SEED_TIME = "seedCriteria.seedTime"
internal const val FIELD_PACK_GOAL = "seedCriteria.seasonPackSeedGoal"
internal const val FIELD_PACK_RATIO = "seedCriteria.seasonPackSeedRatio"
internal const val FIELD_PACK_SEED_TIME = "seedCriteria.seasonPackSeedTime"
internal const val FIELD_LANGUAGES = "multiLanguages"
internal const val FIELD_APP_MINIMUM_SEEDERS = "torrentBaseSettings.appMinimumSeeders"
internal const val FIELD_APP_RATIO = "torrentBaseSettings.seedRatio"
internal const val FIELD_APP_SEED_TIME = "torrentBaseSettings.seedTime"
internal const val FIELD_APP_PACK_SEED_TIME = "torrentBaseSettings.packSeedTime"
internal const val FIELD_SEARCH_LIMIT = "baseSettings.queryLimit"
internal const val FIELD_DOWNLOAD_LIMIT = "baseSettings.grabLimit"
internal const val FIELD_LIMIT_UNIT = "baseSettings.limitsUnit"

/** Others can be logins or cookies, some programs send them in clear text. */
private val READ_FIELDS = setOf(
    FIELD_ADDRESS,
    FIELD_CATEGORY,
    FIELD_IMPORTED_CATEGORY,
    FIELD_SHOW_CATEGORY,
    FIELD_IMPORTED_SHOW_CATEGORY,
    FIELD_MINIMUM_SEEDERS,
    FIELD_RATIO,
    FIELD_SEED_TIME,
    FIELD_PACK_GOAL,
    FIELD_PACK_RATIO,
    FIELD_PACK_SEED_TIME,
    FIELD_LANGUAGES,
    FIELD_APP_MINIMUM_SEEDERS,
    FIELD_APP_RATIO,
    FIELD_APP_SEED_TIME,
    FIELD_APP_PACK_SEED_TIME,
    FIELD_SEARCH_LIMIT,
    FIELD_DOWNLOAD_LIMIT,
    FIELD_LIMIT_UNIT,
)

/** The settings of a site or a download client. Only has those that are needed. */
@Serializable(ProgramFieldsSerializer::class)
internal class ProgramFields(
    private val values: Map<String, JsonElement> = emptyMap(),
) {
    fun text(name: String): String? = primitive(name)?.contentOrNull?.trim()?.ifEmpty { null }

    fun int(name: String): Int? = primitive(name)?.let { it.intOrNull ?: it.doubleOrNull?.toInt() }

    fun double(name: String): Double? = primitive(name)?.doubleOrNull

    fun ints(name: String): List<Int> = (values[name] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }.orEmpty()

    private fun primitive(name: String): JsonPrimitive? = values[name] as? JsonPrimitive
}

@Serializable
private class ProgramField(
    val name: String = "",
    val value: JsonElement? = null,
    val privacy: String? = null,
)

internal object ProgramFieldsSerializer : KSerializer<ProgramFields> {
    private val fields = ListSerializer(ProgramField.serializer())
    override val descriptor: SerialDescriptor = fields.descriptor

    override fun serialize(
        encoder: Encoder,
        value: ProgramFields,
    ) = error("Nothing is sent to other programs")

    override fun deserialize(decoder: Decoder): ProgramFields =
        ProgramFields(
            decoder
                .decodeSerializableValue(fields)
                .filter { it.name in READ_FIELDS && !it.isSecret() }
                .mapNotNull { field -> field.value?.let { field.name to it } }
                .toMap(),
        )

    private fun ProgramField.isSecret(): Boolean {
        val text = (value as? JsonPrimitive)?.contentOrNull
        val isMasked = !text.isNullOrEmpty() && text.all { it == '*' }
        return isMasked || !(privacy == null || privacy.equals("normal", ignoreCase = true))
    }
}
