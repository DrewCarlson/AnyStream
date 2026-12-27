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
package anystream.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.models.Permission
import anystream.routing.OverviewPage
import app.softwork.routingcompose.Router
import kotlinx.browser.window

/** By what is after the first part. What is behind the # of a new address wins over the one of the old address. */
private val OLD_SETTINGS = mapOf(
    "server" to overviewAddress(),
    "dashboard" to overviewAddress(),
    "activity" to overviewAddress(OverviewPage.ACTIVITY),
    "library/items" to filesAddress(),
    "library/folders" to filesAddress(),
    "library/problems" to filesAddress(),
    "library/storage" to storageAddress(),
    "conversion/hardware" to settingsAddress("transcoding", "hardware.enabled"),
    "maintenance" to overviewAddress(OverviewPage.HEALTH),
    "advanced" to SETTINGS_ADDRESS,
    "import" to settingsAddress("backups", "import"),
    "system" to SETTINGS_ADDRESS,
    "history" to HISTORY_ADDRESS,
    "history/stats" to OWN_STATISTICS_ADDRESS,
)

private val OLD_PAGES = mapOf(
    "admin/settings" to SETTINGS_ADDRESS,
    "requests" to "/downloads",
)

/**
 * Where a page of an earlier version is now, null for addresses that still exist. Bookmarks and links in messages stay
 * valid with it.
 *
 * @param search with the question mark
 * @param hash with the #
 */
fun newAddress(
    path: String,
    search: String,
    hash: String,
    permissions: Set<Permission>,
): String? {
    val parts = pathParts(path)
    val target = if (parts.firstOrNull() == "settings") {
        findSettings(parts.drop(1), hash, permissions)
    } else {
        findPage(parts, permissions)
    } ?: return null
    if (!isAllowed(target, permissions)) return SETTINGS_ADDRESS
    // Its tabs don't exist any more.
    val query = search.removePrefix("?").takeUnless { parts == listOf("settings", "library") }.orEmpty()
    // The backups have a page of their own now.
    val place = hash.removePrefix("#").takeUnless { target.startsWith(settingsAddress("backups")) }.orEmpty()
    return target.with(query, place)
}

private fun findPage(
    parts: List<String>,
    permissions: Set<Permission>,
): String? =
    when (val path = parts.joinToString("/")) {
        "problems" -> {
            val all = OverviewPage.PROBLEMS
            if (all.isAllowed(permissions)) overviewAddress(all) else settingsAddress("help")
        }

        else -> {
            OLD_PAGES[path] ?: settingsAddress("libraries").takeIf { parts.firstOrNull() == "admin" }
        }
    }

private fun findSettings(
    parts: List<String>,
    hash: String,
    permissions: Set<Permission>,
): String? {
    val id = parts.lastOrNull().orEmpty()
    return when (val area = parts.dropLast(1).joinToString("/")) {
        "server/playing", "dashboard/playing" -> playingAddress(id)

        "library/items" -> fileAddress(id)

        "library/folders" -> folderAddress(id)

        "library/problems" -> fileProblemAddress(id)

        else -> when (val path = parts.joinToString("/")) {
            "library" -> {
                settingsAddress("libraries")
            }

            "conversion", "prepared" -> {
                if (Permission.check(Permission.ConfigureSystem, permissions)) {
                    settingsAddress("transcoding")
                } else {
                    overviewAddress(OverviewPage.OPTIMIZED)
                }
            }

            "maintenance" -> {
                if (hash.contains("backup", ignoreCase = true)) settingsAddress("backups") else OLD_SETTINGS[path]
            }

            else -> {
                OLD_SETTINGS[path] ?: overviewAddress().takeIf { area == "server" || area == "dashboard" }
            }
        }
    }
}

/** None of these leads to a page that only says no. */
private fun isAllowed(
    address: String,
    permissions: Set<Permission>,
): Boolean {
    fun has(vararg allowed: Permission) = allowed.any { Permission.check(it, permissions) }
    val parts = pathParts(address)
    if (parts.firstOrNull() != "settings") return true
    return when (parts.getOrNull(1)) {
        "overview" -> {
            val page = parts.getOrNull(2)
            when {
                page == null -> OverviewPage.allowed(permissions).isNotEmpty()
                page == "playing" -> has(Permission.ConfigureSystem)
                else -> OverviewPage.find(page)?.isAllowed(permissions) == true
            }
        }

        "libraries" -> {
            has(Permission.ManageCollection, Permission.ConfigureSystem)
        }

        "transcoding" -> {
            has(Permission.ConfigureSystem)
        }

        "backups" -> {
            has(Permission.Global)
        }

        else -> {
            true
        }
    }
}

/** With one query, as the router doesn't accept a second one. */
private fun String.with(
    query: String,
    place: String,
): String {
    val ownPlace = substringAfter('#', "")
    val address = substringBefore('#')
    val ownQuery = address.substringAfter('?', "")
    val queries = listOf(ownQuery, query).filter { it.isNotEmpty() }.joinToString("&")
    val places = ownPlace.ifEmpty { place }
    return address.substringBefore('?') +
        (if (queries.isEmpty()) "" else "?$queries") +
        (if (places.isEmpty()) "" else "#$places")
}

internal fun isOldAddress(address: String): Boolean {
    val path = address.substringBefore('#')
    return newAddress(path.substringBefore('?'), path.substringAfter('?', ""), hash = "", permissions = emptySet()) != null
}

/** Leaves a page of an earlier version. True until the new one is open. */
@Composable
internal fun leaveOldAddress(): Boolean {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val address by router.getPath("/")
    val isAuthenticated by client.user.authenticated.collectAsState(client.user.isAuthenticated())
    val permissions by remember(client) { client.user.permissions }.collectAsState(client.user.userPermissions())
    LaunchedEffect(address, isAuthenticated, permissions) {
        // They aren't known before the login.
        val known = permissions
        if (!isAuthenticated || known == null) return@LaunchedEffect
        val path = address.substringBefore('#')
        newAddress(path.substringBefore('?'), path.substringAfter('?', ""), window.location.hash, known)
            ?.let { router.navigate(it, replace = true) }
    }
    return remember(address) { isOldAddress(address) }
}
