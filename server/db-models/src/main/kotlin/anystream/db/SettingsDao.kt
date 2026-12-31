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
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitInto
import anystream.db.util.awaitRows
import anystream.di.ServerScope
import anystream.settings.Setting
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.DSLContext
import org.jooq.impl.DSL.greatest
import org.jooq.impl.DSL.`val`

/** Which rules files were matched with. It is kept by the server and no setting to change. */
const val MATCHING_VERSION_SETTING = "libraries.matching_version"

/** Until when work in the background is paused, see [SettingsDao.savePausedUntil]. */
const val PAUSED_UNTIL_SETTING = "background.paused_until"

/** Whether the download client of the configuration was saved, see [SettingsDao.saveConfigurationTakenOver]. */
const val CONFIGURATION_TAKEN_OVER_SETTING = "downloads.configuration_taken_over"

/** Which titles were already asked for their logo, see [SettingsDao.saveLogoProgress]. */
const val LOGO_PROGRESS_SETTING = "artwork.logo_progress"

/** Whether the limits of clients for Usenet are meant as they are stored, see [SettingsDao.saveUsenetLimitsUsed]. */
const val USENET_LIMITS_SETTING = "downloads.usenet_limits_used"

/** They aren't shown with the others. */
val INTERNAL_SETTINGS = setOf(
    MATCHING_VERSION_SETTING,
    PAUSED_UNTIL_SETTING,
    CONFIGURATION_TAKEN_OVER_SETTING,
    LOGO_PROGRESS_SETTING,
    USENET_LIMITS_SETTING,
)

/** Reads the values that administrators can change, the default is used for missing and invalid ones. */
@SingleIn(ServerScope::class)
@Inject
class SettingsDao(
    private val db: DSLContext,
) {
    /** The default when it is missing or can't be read. */
    suspend fun <T : Any> get(setting: Setting<T>): T = read(setting.key)?.let(setting::read) ?: setting.default

    /** Read related options together so a concurrent settings change can't split them across two versions. */
    suspend fun readGroup(group: String): Map<String, String> =
        db
            .select(SETTING.KEY, SETTING.VALUE)
            .from(SETTING)
            .where(SETTING.KEY.startsWith("$group."))
            .awaitRows { rows -> rows.associate { (key, value) -> requireNotNull(key) to requireNotNull(value) } }

    suspend fun getMatchingVersion(): Int = read(MATCHING_VERSION_SETTING)?.toIntOrNull() ?: 0

    /** A value that the server keeps for itself. Empty when it is missing. */
    suspend fun getText(key: String): String = read(key).orEmpty().trim()

    /** Without those that the server keeps for itself. */
    suspend fun findAll(): List<StoredSetting> =
        db
            .selectFrom(SETTING)
            .where(SETTING.KEY.notIn(INTERNAL_SETTINGS))
            .orderBy(SETTING.TIER, SETTING.CATEGORY, SETTING.KEY)
            .awaitInto()

    /** Saves all [values] by their key or none. */
    suspend fun save(values: Map<String, String>) {
        if (values.isEmpty()) return
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            values.forEach { (key, value) ->
                tx
                    .update(SETTING)
                    .set(SETTING.VALUE, value)
                    // It has to be another time, as that is how clients notice the change.
                    .set(SETTING.UPDATED_AT, greatest(SETTING.UPDATED_AT.plus(1), `val`(System.currentTimeMillis())))
                    .where(SETTING.KEY.eq(key))
                    .awaitFirstOrNull()
            }
        }
    }

    /** Adds the rows of settings that the database doesn't have yet, and updates what older apps show for the others. */
    suspend fun createSettings(settings: List<Setting<*>>) {
        val now = System.currentTimeMillis()
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            settings.forEach { setting ->
                setting.formerDefault?.let { tx.replaceFormerDefault(setting, it) }
                tx
                    .insertInto(SETTING)
                    .set(SETTING.KEY, setting.key)
                    .set(SETTING.VALUE, setting.storedDefault)
                    .set(SETTING.TYPE, setting.oldType)
                    .set(SETTING.TIER, "basic")
                    .set(SETTING.CATEGORY, setting.key.substringBefore('.'))
                    .set(SETTING.TITLE, setting.field.title)
                    .set(SETTING.DESCRIPTION, setting.oldDescription())
                    .set(SETTING.DEFAULT_VALUE, setting.storedDefault)
                    .set(SETTING.CONSTRAINTS, setting.oldConstraints())
                    .set(SETTING.UPDATED_AT, now)
                    .onConflict(SETTING.KEY)
                    .doUpdate()
                    .set(SETTING.TITLE, setting.field.title)
                    .set(SETTING.DESCRIPTION, setting.oldDescription())
                    .set(SETTING.DEFAULT_VALUE, setting.storedDefault)
                    .set(SETTING.CONSTRAINTS, setting.oldConstraints())
                    .awaitFirstOrNull()
            }
        }
    }

    /** The row still has the default of the version that wrote it. */
    private suspend fun DSLContext.replaceFormerDefault(
        setting: Setting<*>,
        former: String,
    ) {
        update(SETTING)
            .set(SETTING.VALUE, setting.storedDefault)
            .set(SETTING.UPDATED_AT, greatest(SETTING.UPDATED_AT.plus(1), `val`(System.currentTimeMillis())))
            .where(SETTING.KEY.eq(setting.key), SETTING.VALUE.eq(former), SETTING.DEFAULT_VALUE.eq(former))
            .awaitFirstOrNull()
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

    suspend fun saveLogoProgress(value: String) =
        saveInternal(
            key = LOGO_PROGRESS_SETTING,
            value = value,
            type = "string",
            category = "artwork",
            title = "Logo progress",
            description = "Which titles were already asked for their logo.",
            default = "",
        )

    /** Before, clients for Usenet had limits that did nothing. */
    suspend fun saveUsenetLimitsUsed() =
        saveInternal(
            key = USENET_LIMITS_SETTING,
            value = "true",
            type = "bool",
            category = "downloads",
            title = "Limits of Usenet used",
            description = "Whether the time limits of clients for Usenet were chosen since they have an effect.",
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

    private suspend fun read(key: String): String? =
        db
            .select(SETTING.VALUE)
            .from(SETTING)
            .where(SETTING.KEY.eq(key))
            .awaitFirstOrNull()
            ?.value1()
}

/** A row of the table, with everything that older apps get. */
class StoredSetting(
    val key: String,
    val value: String,
    val type: String,
    val tier: String,
    val category: String,
    val title: String,
    val description: String,
    val defaultValue: String,
    val constraints: String?,
    val updatedAt: Long,
)
