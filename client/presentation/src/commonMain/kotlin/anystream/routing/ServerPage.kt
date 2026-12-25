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
    /** Without it the server refuses what the page needs. */
    val permission: Permission,
) {
    CONVERSION("Transcoding", Permission.ConfigureSystem),
    LIBRARIES("Libraries", Permission.ManageCollection),
    STORAGE("Storage", Permission.ManageCollection),
    PROBLEMS("Problem reports", Permission.ManageCollection),
    TASKS("Scheduled tasks", Permission.ConfigureSystem),
    USERS("Users", Permission.Global),
    SETTINGS("Settings", Permission.ConfigureSystem),
    ;

    companion object {
        fun allowed(permissions: Set<Permission>): List<ServerPage> = entries.filter { Permission.check(it.permission, permissions) }
    }
}
