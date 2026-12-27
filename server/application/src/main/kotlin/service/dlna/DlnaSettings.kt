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
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.settings.ServerSettings
import anystream.settings.Setting
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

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
    private val settings: SettingsDao,
    private val userDao: UserDao,
    private val userAccessDao: UserAccessDao,
    private val userLimitsDao: UserLimitsDao,
    private val trackPreferencesDao: TrackPreferencesDao,
) {
    /** Null while it is turned off, and when the chosen user can't watch anything anymore. */
    suspend fun findViewer(): DlnaViewer? =
        if (settings.get(ServerSettings.DlnaEnabled)) findViewer(settings.get(ServerSettings.DlnaUser)) else null

    suspend fun canWatch(username: String): Boolean = findViewer(username) != null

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

    /** For apps that change both one after the other. Null when it is fine or no [setting] of this. */
    internal suspend fun findRejection(
        setting: Setting<*>,
        values: List<String>,
    ): String? {
        val value = values.firstOrNull().orEmpty()
        return when {
            setting == ServerSettings.DlnaUser && value.isNotEmpty() && !canWatch(value) -> "'$value' doesn't exist or can't watch anything"

            setting == ServerSettings.DlnaEnabled && value == "true" && !canWatch(
                settings.get(ServerSettings.DlnaUser),
            ) -> "Choose a DLNA user first"

            else -> null
        }
    }
}
