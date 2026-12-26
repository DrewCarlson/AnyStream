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

import anystream.books.BookDetailsUpdater
import anystream.db.BookDetailsDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.library.observability.NotificationBus
import anystream.metadata.providers.openlibrary.OpenLibraryMatch
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.BookMatch
import anystream.models.api.BookMatchesResponse
import anystream.models.api.ChooseBookMatchBody
import anystream.models.api.Notification
import anystream.music.MatchResult
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.Accepted
import io.ktor.http.HttpStatusCode.Companion.BadGateway
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.drewcarlson.ktor.permissions.withPermission
import org.slf4j.LoggerFactory

private const val MAX_NAME_LENGTH = 300
private val WORK_ID = Regex("OL\\d{1,12}W")

/** Lets users say which work a book or audiobook is, when it wasn't found or another one was. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class BookMatchRoutes(
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val userAccessDao: UserAccessDao,
    private val bookDetailsDao: BookDetailsDao,
    private val bookDetails: BookDetailsUpdater,
    private val notificationBus: NotificationBus,
) : RoutingController {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override fun init(parent: Route) {
        parent.authenticate {
            withPermission(Permission.ManageCollection) {
                route("/media/{metadataId}/book-matches") {
                    get { findMatches() }
                    put { chooseMatch() }
                }
            }
        }
    }

    private suspend fun RoutingContext.findMatches() {
        val book = findBook() ?: return
        val title = call.parameters["title"]
            ?.trim()
            .orEmpty()
            .take(MAX_NAME_LENGTH)
        val author = call.parameters["author"]
            ?.trim()
            .orEmpty()
            .take(MAX_NAME_LENGTH)
        if (title.isEmpty()) return call.respond(UnprocessableEntity)
        val matches = online { bookDetails.findMatches(title, author) } ?: return call.respond(BadGateway)
        call.respond(BookMatchesResponse(matches.map(OpenLibraryMatch::toBookMatch), bookDetailsDao.find(book.id)?.workId))
    }

    private suspend fun RoutingContext.chooseMatch() {
        val book = findBook() ?: return
        val body = runCatching { call.receive<ChooseBookMatchBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        val match = body.match
        if (match != null && !WORK_ID.matches(match.workId)) return call.respond(UnprocessableEntity)
        // A part of it would leave the text of one book with the cover of another one.
        val result = withContext(NonCancellable) {
            online { bookDetails.choose(book, match) }.also { if (it != null && it != MatchResult.GONE) publishChange(book.id) }
        } ?: return call.respond(BadGateway)
        val status = when (result) {
            MatchResult.DONE -> NoContent
            MatchResult.LATER -> Accepted
            MatchResult.GONE -> NotFound
        }
        call.respond(status)
    }

    /** Null when nobody answered. */
    private suspend fun <T : Any> online(question: suspend () -> T): T? =
        try {
            question()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("Looking up a book failed", e)
            null
        }

    private suspend fun publishChange(bookId: MetadataId) {
        mediaLinkDao.findLibraryId(bookId, ContentAccess.All)?.let { notificationBus.emit(Notification.MediaChanged(it)) }
        notificationBus.emit(Notification.MediaImageChanged(bookId, ImageType.POSTER, System.currentTimeMillis()))
    }

    /** Null when it was answered that there is no such book. */
    private suspend fun RoutingContext.findBook(): Metadata? {
        val book = metadataDao
            .find(MetadataId(call.parameters["metadataId"]!!), contentAccess(userAccessDao))
            ?.takeIf { it.mediaKind == MediaKind.BOOK || it.mediaKind == MediaKind.AUDIOBOOK }
        if (book == null) call.respond(NotFound)
        return book
    }
}

private fun OpenLibraryMatch.toBookMatch() = BookMatch(workId, title, authors, year, coverUrl)
