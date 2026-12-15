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
package anystream.models.api

import anystream.models.MetadataId
import anystream.models.Permission
import kotlinx.serialization.Serializable

/** What can be done with several titles at once. */
@Serializable
enum class BulkAction {
    WATCHED,
    UNWATCHED,
    ADD_TO_WATCHLIST,
    REMOVE_FROM_WATCHLIST,
    ADD_TO_PLAYLIST,
    ADD_TO_COLLECTION,
    REFRESH_METADATA,
    ;

    /** The first ones only change something of the user. */
    val permission: Permission
        get() = when (this) {
            WATCHED, UNWATCHED, ADD_TO_WATCHLIST, REMOVE_FROM_WATCHLIST, ADD_TO_PLAYLIST -> Permission.ViewCollection
            ADD_TO_COLLECTION, REFRESH_METADATA -> Permission.ManageCollection
        }
}

@Serializable
data class BulkActionBody(
    /** In the order in which they are added to a list. */
    val ids: List<MetadataId>,
    val action: BulkAction,
    /** The playlist or collection that they are added to. */
    val target: String? = null,
) {
    companion object {
        const val MAX_TITLES = 500
    }
}

@Serializable
data class BulkActionResponse(
    /** How many titles are now as requested, also if they were before. */
    val changed: Int = 0,
    /** The user can't see them, or the action doesn't fit to them. */
    val notFound: List<MetadataId> = emptyList(),
    val failed: List<MetadataId> = emptyList(),
) {
    val unchanged: Set<MetadataId> get() = (notFound + failed).toSet()
}
