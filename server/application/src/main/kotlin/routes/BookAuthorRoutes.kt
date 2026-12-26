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
package anystream.routes

import anystream.db.AudiobookDao
import anystream.db.BookDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.api.Audiobook
import anystream.models.api.Book
import anystream.models.api.BookAuthorResponse
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import org.drewcarlson.ktor.permissions.withAnyPermission

/** The ebooks and audiobooks of an author together. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class BookAuthorRoutes(
    private val bookDao: BookDao,
    private val audiobookDao: AudiobookDao,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withAnyPermission(Permission.ViewCollection) {
                get("/books/author") { getAuthor() }
            }
        }
    }

    private suspend fun RoutingContext.getAuthor() {
        val name = call.parameters["name"]?.trim()?.ifEmpty { null } ?: return call.respond(NotFound)
        val access = contentAccess(userAccessDao)
        val userId = checkNotNull(currentUserId())
        val books = bookDao.findByAuthor(name, access, userId)
        val audiobooks = audiobookDao.findByAuthor(name, access, userId)
        if (books.isEmpty() && audiobooks.isEmpty()) return call.respond(NotFound)
        val about = bookDao.findAuthor(name, books.map(Book::id) + audiobooks.map(Audiobook::id))
        call.respond(BookAuthorResponse(about?.name ?: name, about, books, audiobooks))
    }
}
