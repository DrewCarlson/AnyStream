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
package anystream.metadata.core

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** An import first reads what a user has locked and then writes the rest, no edit of the title may come in between. */
class TitleLocks {
    private val mutexes = Array(64) { Mutex() }

    /** @param titleId always the same kind of id, like the remote one of movies and shows, which is known before another one. */
    suspend fun <T> withLock(
        titleId: String,
        block: suspend () -> T,
    ): T = mutexes[Math.floorMod(titleId.hashCode(), mutexes.size)].withLock { block() }
}
