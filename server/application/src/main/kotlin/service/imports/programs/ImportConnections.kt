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
package anystream.service.imports.programs

import anystream.models.ImportProgram
import anystream.models.UserId
import anystream.service.user.ExpiringMap
import anystream.util.ObjectId
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

internal val CONNECTION_TIMEOUT = 60.minutes

/** A program with its key, which isn't kept anywhere else. */
internal class ImportConnection(
    val userId: UserId,
    val program: ImportProgram,
    val address: String,
    val connection: ProgramConnection,
)

/** Only gives them to the person who has entered the key. */
internal class ImportConnections(
    timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val connections = ExpiringMap<ImportConnection>(CONNECTION_TIMEOUT, timeSource)

    /** @return the id. */
    fun add(connection: ImportConnection): String = ObjectId.next().also { connections.put(it, connection) }

    fun find(
        id: String,
        userId: UserId,
    ): ImportConnection? = connections[id]?.takeIf { it.userId == userId }

    fun remove(
        id: String,
        userId: UserId,
    ) {
        if (find(id, userId) != null) forget(id)
    }

    /** Whoever it belongs to. Expired ones would stay in memory until the next one is added. */
    fun forget(id: String) {
        connections.remove(id)
    }
}
