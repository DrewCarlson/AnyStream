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
package anystream.service.settings

import anystream.db.UserDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.api.SettingOption
import anystream.models.api.SettingProblem
import anystream.models.api.SettingProblemReason
import anystream.models.api.SettingProblemReason.INVALID
import anystream.models.api.SettingProblemReason.NOT_AVAILABLE
import anystream.service.dlna.DlnaSettings
import anystream.service.stream.encoding.hardware.HardwareConversions
import anystream.settings.ServerSettings
import anystream.util.parseNetwork
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.nio.file.FileSystem
import kotlin.io.path.isDirectory

private const val MAX_NAME_BYTES = 63

/** What the present state of the server means for the settings. */
@SingleIn(ServerScope::class)
@Inject
class SettingFacts(
    private val userDao: UserDao,
    private val dlnaSettings: DlnaSettings,
    private val hardware: HardwareConversions,
    private val fs: FileSystem,
) {
    /** Why nobody can change the setting, null when they can. */
    internal fun findLock(id: String): String? =
        "Turned off in the server configuration".takeIf {
            when (id) {
                ServerSettings.UseHardware.key -> !hardware.isAllowed
                ServerSettings.EfficientCodecs.key -> !hardware.isAllowed || !hardware.allowsEfficientCodecs
                else -> false
            }
        }

    /** What it does have when it is locked. */
    internal fun findLockedValue(id: String): String? = if (findLock(id) == null) null else "false"

    /** Null when the field has them. */
    internal suspend fun findOptions(
        id: String,
        value: String,
    ): List<SettingOption>? =
        when (id) {
            DlnaRow.field.id -> findViewers(value)
            ServerSettings.PreferredCard.key -> findCards(value)
            else -> null
        }

    private suspend fun findViewers(value: String): List<SettingOption> {
        val permissions = userDao.fetchPermissions()
        val users = userDao
            .fetchUsers()
            .filter { it.disabled != true && it.householdId == null }
            .filter { Permission.check(Permission.ViewCollection, permissions[it.id].orEmpty()) }
            .sortedBy { it.displayName.lowercase() }
        val sameNames = users.groupingBy { it.displayName }.eachCount()
        val options = users.map { user ->
            val name = if (sameNames.getValue(user.displayName) > 1) "${user.displayName} (${user.username})" else user.displayName
            SettingOption(user.username, "On, as $name")
        }
        return options.withPresent(value, "On, as $value")
    }

    private fun findCards(value: String): List<SettingOption> =
        hardware.workingDevices
            .orEmpty()
            .map { (id, name) -> SettingOption(id, name) }
            .withPresent(value, value)

    private fun List<SettingOption>.withPresent(
        value: String,
        title: String,
    ) = if (value.isEmpty() || any { it.value == value }) this else this + SettingOption(value, title)

    /** Cards can also be chosen by their name, clients only know the ids. */
    internal fun findCardId(value: String): String =
        hardware.workingDevices
            .orEmpty()
            .entries
            .find { (id, name) -> id.equals(value, ignoreCase = true) || name.equals(value, ignoreCase = true) }
            ?.key ?: value

    /** What administrators should know about the present [value]. */
    internal suspend fun findNote(
        id: String,
        value: String,
    ): String? =
        when {
            value.isEmpty() -> null
            id == DlnaRow.field.id && !dlnaSettings.canWatch(value) -> "This user doesn't exist or can't watch anything, so it's off."
            id == ServerSettings.PreferredCard.key && isMissingCard(value) -> "This video accelerator isn't available."
            else -> null
        }

    private fun isMissingCard(value: String): Boolean {
        val devices = hardware.workingDevices ?: return false
        return value.isNotEmpty() && findCardId(value) !in devices
    }

    /** Why the setting can't have these [values], which fit its type and limits. */
    internal suspend fun findProblem(
        id: String,
        values: List<String>,
    ): SettingProblem? {
        fun problem(
            reason: SettingProblemReason,
            text: String,
        ) = SettingProblem(id, reason, text)
        val value = values.firstOrNull().orEmpty()
        return when (id) {
            ServerSettings.HomeNetworks.key -> {
                values
                    .firstOrNull { parseNetwork(it) == null }
                    ?.let { problem(INVALID, "'$it' isn't a valid address or network. Use a format like 10.0.0.2 or 10.0.0.0/8.") }
            }

            ServerSettings.PreRollFolder.key -> {
                problem(
                    NOT_AVAILABLE,
                    "The server can't find this folder. Check the path.",
                ).takeUnless { value.isEmpty() || isFolder(value) }
            }

            ServerSettings.ServerName.key -> {
                problem(INVALID, "This name is too long.").takeIf { value.encodeToByteArray().size > MAX_NAME_BYTES }
            }

            ServerSettings.PreferredCard.key -> {
                problem(NOT_AVAILABLE, "The server doesn't have this video accelerator.").takeIf { isMissingCard(value) }
            }

            DlnaRow.field.id -> {
                problem(NOT_AVAILABLE, "'$value' doesn't exist or can't watch anything").takeUnless {
                    value.isEmpty() ||
                        dlnaSettings.canWatch(value)
                }
            }

            else -> {
                null
            }
        }
    }

    private fun isFolder(path: String) = runCatching { fs.getPath(path).isDirectory() }.getOrDefault(false)
}
