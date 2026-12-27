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
package anystream.routing

import anystream.models.Permission

/** What is below the overview of the server. */
enum class OverviewPage(
    val title: String,
    /** In addresses. */
    val path: String,
    /** One of them is enough. Without any the server refuses what the page needs. */
    vararg val permissions: Permission,
) {
    ACTIVITY("Activity", "activity", Permission.ManageCollection, Permission.ConfigureSystem),
    FILES("Files", "files", Permission.ManageCollection),
    STORAGE("Storage", "storage", Permission.ManageCollection),
    OPTIMIZED("Optimized versions", "optimized", Permission.ManageCollection),
    PROBLEMS("Problem reports", "problems", Permission.ManageCollection),
    HEALTH("Health and log", "health", Permission.ConfigureSystem),
    ;

    fun isAllowed(permissions: Set<Permission>): Boolean = this.permissions.any { Permission.check(it, permissions) }

    companion object {
        fun allowed(permissions: Set<Permission>): List<OverviewPage> = entries.filter { it.isAllowed(permissions) }

        fun find(path: String): OverviewPage? = entries.find { it.path == path }
    }
}
