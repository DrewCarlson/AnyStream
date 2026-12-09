/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.service.book

import anystream.data.UserSession
import anystream.di.ServerScope
import anystream.models.api.BookFile
import anystream.service.user.ExpiringMap
import anystream.util.secureRandom
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Duration.Companion.hours
import kotlin.time.TimeSource

private const val TOKEN_BYTES = 32
private val TIMEOUT = 24.hours

class BookSession(
    val user: UserSession,
    val file: BookFile,
)

/**
 * Books that are open. The files in a book link to each other and other apps open its file, neither can send a login, so
 * the address of an open book has a token that only works for its file.
 */
@SingleIn(ServerScope::class)
@Inject
class BookSessions {
    private val sessions = ExpiringMap<BookSession>(TIMEOUT, TimeSource.Monotonic)

    /** The token of the [session]. */
    fun open(session: BookSession): String = secureRandom.nextBytes(TOKEN_BYTES).toHexString().also { sessions.put(it, session) }

    operator fun get(token: String): BookSession? = sessions[token]
}
