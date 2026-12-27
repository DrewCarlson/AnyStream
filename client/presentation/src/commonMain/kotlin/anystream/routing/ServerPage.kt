/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.routing

import anystream.models.Permission

/** What administrators can do in the apps. The web client has everything else. */
enum class ServerPage(
    val title: String,
    /** One of them is enough. Without any the server refuses what the page needs. */
    vararg val permissions: Permission,
) {
    ACTIVITY("Activity", Permission.ManageCollection, Permission.ConfigureSystem),
    CONVERSION("Transcoding", Permission.ConfigureSystem),
    LIBRARIES("Libraries", Permission.ManageCollection),
    STORAGE("Storage", Permission.ManageCollection),
    PROBLEMS("Problem reports", Permission.ManageCollection),
    STATISTICS("Statistics", Permission.Global),
    TASKS("Scheduled tasks", Permission.ConfigureSystem),
    USERS("Users", Permission.Global),
    SETTINGS("Settings", Permission.ConfigureSystem),
    ;

    companion object {
        fun allowed(permissions: Set<Permission>): List<ServerPage> =
            entries.filter { page -> page.permissions.any { Permission.check(it, permissions) } }
    }
}
