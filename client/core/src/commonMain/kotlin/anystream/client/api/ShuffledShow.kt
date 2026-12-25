/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.client.api

import anystream.models.MetadataId
import anystream.models.UserListId
import kotlin.random.Random

private val LIST_ID = Regex("shuffle-([0-9]{1,10})-(.+)")

/**
 * The episodes of a show by chance. The server returns the same order again for the same [seed], so players go through it
 * like through a playlist with the id [listId].
 */
data class ShuffledShow(
    val showId: MetadataId,
    val seed: Int = Random.nextInt(0, Int.MAX_VALUE),
) {
    val listId: UserListId get() = UserListId("shuffle-$seed-${showId.value}")

    companion object {
        /** Null for the playlists of users. */
        fun parse(listId: UserListId): ShuffledShow? {
            val (seed, showId) = LIST_ID.matchEntire(listId.value)?.destructured ?: return null
            return ShuffledShow(MetadataId(showId), seed.toIntOrNull() ?: return null)
        }
    }
}
