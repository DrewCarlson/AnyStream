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
package anystream.db

import anystream.db.tables.references.SETTING
import anystream.di.ServerScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import kotlin.time.Duration

/** Which rules files were matched with. It is kept by the server and no setting to change. */
const val MATCHING_VERSION_SETTING = "libraries.matching_version"

/** Until when work in the background is paused, see [SettingsDao.savePausedUntil]. */
const val PAUSED_UNTIL_SETTING = "background.paused_until"

/** Whether the download client of the configuration was saved, see [SettingsDao.saveConfigurationTakenOver]. */
const val CONFIGURATION_TAKEN_OVER_SETTING = "downloads.configuration_taken_over"

/** They aren't shown with the others. */
val INTERNAL_SETTINGS = setOf(MATCHING_VERSION_SETTING, PAUSED_UNTIL_SETTING, CONFIGURATION_TAKEN_OVER_SETTING)

/** Reads the values that administrators can change, the default is used for missing and invalid ones. */
@SingleIn(ServerScope::class)
@Inject
class SettingsDao(
    private val db: DSLContext,
) {
    suspend fun getBoolean(
        key: String,
        default: Boolean,
    ): Boolean = find(key) ?: default

    suspend fun getInt(
        key: String,
        default: Int,
    ): Int = find(key) ?: default

    suspend fun getString(
        key: String,
        default: String,
    ): String = find(key) ?: default

    /** What the user entered, with or without quotes. Empty when it is missing. */
    suspend fun getText(key: String): String = (find<String>(key) ?: read(key)).orEmpty().trim()

    /** Reads values like `24h`, and `0`. */
    suspend fun getDuration(
        key: String,
        default: Duration,
    ): Duration {
        val value = read(key)?.trim()?.trim('"') ?: return default
        return if (value == "0") Duration.ZERO else Duration.parseOrNull(value) ?: default
    }

    suspend fun saveMatchingVersion(version: Int) =
        saveInternal(
            key = MATCHING_VERSION_SETTING,
            value = version.toString(),
            type = "int",
            category = "libraries",
            title = "Matching version",
            description = "The rules that files were matched with.",
            default = "0",
        )

    /** Empty when it isn't paused. */
    suspend fun savePausedUntil(value: String) =
        saveInternal(
            key = PAUSED_UNTIL_SETTING,
            value = value,
            type = "string",
            category = "background",
            title = "Background work paused until",
            description = "Until when work that isn't urgent is paused.",
            default = "",
        )

    /** A client that was changed or deleted in the settings must not come back with the next start. */
    suspend fun saveConfigurationTakenOver() =
        saveInternal(
            key = CONFIGURATION_TAKEN_OVER_SETTING,
            value = "true",
            type = "bool",
            category = "downloads",
            title = "Configuration taken over",
            description = "Whether the download client of the configuration was added to the settings.",
            default = "false",
        )

    private suspend fun saveInternal(
        key: String,
        value: String,
        type: String,
        category: String,
        title: String,
        description: String,
        default: String,
    ) {
        db
            .insertInto(SETTING)
            .set(SETTING.KEY, key)
            .set(SETTING.VALUE, value)
            .set(SETTING.TYPE, type)
            .set(SETTING.TIER, "advanced")
            .set(SETTING.CATEGORY, category)
            .set(SETTING.TITLE, title)
            .set(SETTING.DESCRIPTION, description)
            .set(SETTING.DEFAULT_VALUE, default)
            .set(SETTING.UPDATED_AT, System.currentTimeMillis())
            .onConflict(SETTING.KEY)
            .doUpdate()
            .set(SETTING.VALUE, value)
            .set(SETTING.UPDATED_AT, System.currentTimeMillis())
            .awaitFirstOrNull()
    }

    private suspend inline fun <reified T> find(key: String): T? =
        read(key)?.let { runCatching { Json.decodeFromString<T>(it) }.getOrNull() }

    private suspend fun read(key: String): String? =
        db
            .select(SETTING.VALUE)
            .from(SETTING)
            .where(SETTING.KEY.eq(key))
            .awaitFirstOrNull()
            ?.value1()
}
