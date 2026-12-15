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
package anystream.state

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClient
import anystream.client.LibrarySelection
import anystream.models.LibraryId
import anystream.util.toAddressQuery
import app.softwork.routingcompose.Router

/**
 * The address of a library. Without parameters it gets those of what the user chose last.
 *
 * @param groupsView how the address calls the list of artists or series.
 */
@Composable
internal fun rememberLibraryAddress(
    libraryId: LibraryId,
    groupsView: String? = null,
): String {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val address by router.getPath("/")
    val userId = client.user.authedUser()?.id
    val restored = remember(address, libraryId, userId) {
        if (address.trimEnd('/') != "/library/$libraryId") return@remember null
        val query = client.librarySelections.find(userId, libraryId).toAddressQuery(groupsView)
        if (query.isEmpty()) null else "/library/$libraryId$query"
    }
    LaunchedEffect(restored) {
        if (restored != null) router.navigate(restored, replace = true)
    }
    return restored ?: address
}

private fun LibrarySelection.toAddressQuery(groupsView: String?): String =
    when {
        !showsGroups || groupsView == null -> query.toAddressQuery()
        areGroupsDescending -> "?view=$groupsView&descending=true"
        else -> "?view=$groupsView"
    }

/** Has to be called before the address changes. */
internal fun AnyStreamClient.keepSelection(
    libraryId: LibraryId,
    selection: LibrarySelection,
) = librarySelections.save(user.authedUser()?.id, libraryId, selection)
