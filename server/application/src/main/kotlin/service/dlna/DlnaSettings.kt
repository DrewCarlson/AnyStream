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
package anystream.service.dlna

import anystream.db.SettingsDao
import anystream.db.TrackPreferencesDao
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.UserLimitsDao
import anystream.db.tables.references.SETTING
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserStreamLimits
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext

private const val ENABLED = "dlna.enabled"
private const val USER = "dlna.user"

/** The user whose library all TVs see. */
class DlnaViewer(
    val id: UserId,
    val permissions: Set<Permission>,
    val access: ContentAccess,
    val limits: UserStreamLimits,
    val subtitleLanguages: List<String>,
)

/** TVs can't sign in, so an administrator chooses whether they get anything and as whom. */
@SingleIn(ServerScope::class)
@Inject
class DlnaSettings(
    private val db: DSLContext,
    private val settings: SettingsDao,
    private val userDao: UserDao,
    private val userAccessDao: UserAccessDao,
    private val userLimitsDao: UserLimitsDao,
    private val trackPreferencesDao: TrackPreferencesDao,
) {
    /** Adds the settings to databases that don't have them yet, and updates their texts. */
    suspend fun createSettings() {
        createSetting(
            key = ENABLED,
            type = "bool",
            title = "DLNA server",
            description = "Lets TVs and other DLNA devices on your home network play from this server. " +
                "They don't sign in, so everyone at home sees what the user below can see.",
            default = "false",
        )
        createSetting(
            key = USER,
            type = "string",
            title = "DLNA user",
            description = "The username whose libraries, age limit, and streaming limits apply to DLNA devices.",
            default = "",
        )
    }

    private suspend fun createSetting(
        key: String,
        type: String,
        title: String,
        description: String,
        default: String,
    ) {
        db
            .insertInto(SETTING)
            .set(SETTING.KEY, key)
            .set(SETTING.VALUE, default)
            .set(SETTING.TYPE, type)
            .set(SETTING.TIER, "basic")
            .set(SETTING.CATEGORY, "dlna")
            .set(SETTING.TITLE, title)
            .set(SETTING.DESCRIPTION, description)
            .set(SETTING.DEFAULT_VALUE, default)
            .set(SETTING.UPDATED_AT, System.currentTimeMillis())
            .onConflict(SETTING.KEY)
            .doUpdate()
            .set(SETTING.TITLE, title)
            .set(SETTING.DESCRIPTION, description)
            .awaitFirstOrNull()
    }

    /** Null while it is turned off, and when the chosen user can't watch anything anymore. */
    suspend fun findViewer(): DlnaViewer? = if (settings.getBoolean(ENABLED, default = false)) findViewer(settings.getText(USER)) else null

    private suspend fun findViewer(username: String): DlnaViewer? {
        val user = userDao.fetchUserByUsername(username)?.takeIf { it.disabled != true && it.householdId == null } ?: return null
        val permissions = userDao.fetchPermissions(user.id)
        if (!Permission.check(Permission.ViewCollection, permissions)) return null
        return DlnaViewer(
            id = user.id,
            permissions = permissions,
            access = userAccessDao.findAccess(user.id, permissions),
            limits = userLimitsDao.fetch(user.id),
            subtitleLanguages = trackPreferencesDao.find(user.id).subtitleLanguages,
        )
    }

    /** Why [key] can't have the [value], null when it can or is no setting of this. */
    suspend fun findRejection(
        key: String,
        value: String,
    ): String? {
        val username = value.trim().trim('"')
        return when {
            key == USER && username.isNotEmpty() && findViewer(username) == null -> "'$username' doesn't exist or can't watch anything"
            key == ENABLED && value == "true" && findViewer(settings.getText(USER)) == null -> "Choose a DLNA user first"
            else -> null
        }
    }
}
