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
package anystream.routes

import anystream.books.BookException
import anystream.books.BookReader
import anystream.books.BookResource
import anystream.data.UserSession
import anystream.db.BookDao
import anystream.db.MediaLinkDao
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.di.ServerScope
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.BookChapter
import anystream.models.api.BookFormat
import anystream.models.api.MarkBookFinished
import anystream.models.api.OpenBookBody
import anystream.models.api.OpenBookResponse
import anystream.models.api.SaveReadingProgress
import anystream.service.book.BookSession
import anystream.service.book.BookSessions
import anystream.service.user.limitTo
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.http.encodeURLPathPart
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.http.content.LocalPathContent
import io.ktor.server.request.receive
import io.ktor.server.response.*
import io.ktor.server.routing.*
import org.drewcarlson.ktor.permissions.withAnyPermission
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.name

/**
 * The files of an EPUB can contain anything. They can't run scripts, load something from another server, send forms or be
 * shown by other sites, also when their address is opened without the reader around them.
 */
private const val EPUB_POLICY =
    "default-src 'none'; script-src 'none'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; font-src 'self' data:; " +
        "form-action 'none'; base-uri 'none'; frame-ancestors 'self'; sandbox allow-same-origin"

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class BookRoutes(
    private val bookDao: BookDao,
    private val userAccessDao: UserAccessDao,
    private val userDao: UserDao,
    private val mediaLinkDao: MediaLinkDao,
    private val reader: BookReader,
    private val sessions: BookSessions,
    private val fs: FileSystem,
) : RoutingController {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override fun init(parent: Route) {
        parent.route("/books") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    route("/library/{libraryId}") {
                        get { getBooks() }
                        get("/series") { getSeries() }
                    }
                    route("/{bookId}") {
                        get { getBook() }
                        post("/open") { openBook() }
                        put("/progress") { saveProgress() }
                        put("/finished") { setFinished() }
                    }
                }
            }
            // The token was only given to a user who can see the book.
            route("/content/{token}") {
                get("/file/{name}") { getFile() }
                get("/page/{page}") { getPage() }
                get("/epub/{path...}") { getResource() }
            }
        }
    }

    suspend fun RoutingContext.getBooks() {
        val libraryId = LibraryId(call.parameters["libraryId"]!!)
        val access = contentAccess(userAccessDao)
        if (!access.allowsLibrary(libraryId)) return call.respond(NotFound)
        call.respond(
            bookDao.findBooks(
                libraryId = libraryId,
                access = access,
                userId = checkNotNull(currentUserId()),
                query = call.parameters.toLibraryQuery(),
                series = call.parameters["series"],
                limit = number("limit"),
                offset = number("offset"),
            ),
        )
    }

    suspend fun RoutingContext.getSeries() {
        val libraryId = LibraryId(call.parameters["libraryId"]!!)
        val access = contentAccess(userAccessDao)
        if (!access.allowsLibrary(libraryId)) return call.respond(NotFound)
        val descending = call.parameters["descending"]?.toBooleanStrictOrNull() == true
        call.respond(bookDao.findSeries(libraryId, access, descending, number("limit"), number("offset")))
    }

    suspend fun RoutingContext.getBook() {
        call.respond(bookDao.findBook(bookId(), contentAccess(userAccessDao), checkNotNull(currentUserId())) ?: NotFound)
    }

    suspend fun RoutingContext.openBook() {
        val body = runCatching { call.receive<OpenBookBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        val user = checkNotNull(call.principal<UserSession>())
        val access = contentAccess(userAccessDao)
        val response = bookDao.findBook(bookId(), access, user.userId) ?: return call.respond(NotFound)
        val lastFileId = response.book.progress?.mediaLinkId
        val file = if (body.mediaLinkId == null) {
            response.files.find { it.mediaLinkId == lastFileId } ?: response.files.first()
        } else {
            response.files.find { it.mediaLinkId == body.mediaLinkId } ?: return call.respond(NotFound)
        }
        val path = mediaLinkDao
            .findById(file.mediaLinkId, access)
            ?.filePath
            ?.let(fs::getPath) ?: return call.respond(NotFound)
        val contents = if (file.format == BookFormat.EPUB) {
            try {
                reader.readContents(path)
            } catch (e: BookException) {
                return call.respond(UnprocessableEntity, e.message.orEmpty())
            }
        } else {
            null
        }
        val url = "/api/books/content/${sessions.open(BookSession(user, file))}"
        val titles = contents
            ?.entries
            .orEmpty()
            .asReversed()
            .associate { it.chapter to it.title }
        call.respond(
            OpenBookResponse(
                book = response.book,
                file = file,
                fileUrl = "$url/file/${file.name.encodeURLPathPart()}",
                pageUrl = "$url/page/".takeIf { file.format == BookFormat.COMIC },
                chapters = contents?.chapters.orEmpty().mapIndexed { index, chapter ->
                    BookChapter("$url/epub/${chapter.split('/').joinToString("/") { it.encodeURLPathPart() }}", titles[index])
                },
                contents = contents?.entries.orEmpty(),
            ),
        )
    }

    suspend fun RoutingContext.saveProgress() {
        val body = runCatching { call.receive<SaveReadingProgress>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        val file = bookDao.findFiles(bookId(), contentAccess(userAccessDao)).find { it.mediaLinkId == body.mediaLinkId }
            ?: return call.respond(NotFound)
        call.respond(bookDao.saveProgress(checkNotNull(currentUserId()), bookId(), file, body.position, body.part))
    }

    suspend fun RoutingContext.setFinished() {
        val body = runCatching { call.receive<MarkBookFinished>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        if (bookDao.findFiles(bookId(), contentAccess(userAccessDao)).isEmpty()) return call.respond(NotFound)
        bookDao.setFinished(checkNotNull(currentUserId()), bookId(), body.isFinished)
        call.respond(OK)
    }

    /** The whole file, for the PDF viewer of a browser and for other apps. */
    suspend fun RoutingContext.getFile() {
        val (session, path) = findContent() ?: return call.respond(NotFound)
        val (type, disposition) = when (session.file.format) {
            BookFormat.PDF -> ContentType.Application.Pdf to ContentDisposition.Inline
            BookFormat.EPUB -> ContentType("application", "epub+zip") to ContentDisposition.Attachment
            BookFormat.COMIC -> ContentType("application", "vnd.comicbook+zip") to ContentDisposition.Attachment
        }
        // A header can't contain every letter of a name, this one is encoded.
        val name = disposition.withParameter(ContentDisposition.Parameters.FileNameAsterisk, path.name)
        call.response.header(HttpHeaders.ContentDisposition, name.toString())
        protect()
        call.respond(LocalPathContent(path, type))
    }

    suspend fun RoutingContext.getPage() {
        val (session, path) = findContent()?.takeIf { (session, _) -> session.file.format == BookFormat.COMIC }
            ?: return call.respond(NotFound)
        val page = call.parameters["page"]?.toIntOrNull()?.takeIf { it in 0 until session.file.length } ?: return call.respond(NotFound)
        respondResource { reader.readPage(path, page) }
    }

    suspend fun RoutingContext.getResource() {
        val (_, path) = findContent()?.takeIf { (session, _) -> session.file.format == BookFormat.EPUB }
            ?: return call.respond(NotFound)
        call.response.header("Content-Security-Policy", EPUB_POLICY)
        respondResource {
            reader.readResource(
                path,
                call.parameters
                    .getAll("path")
                    .orEmpty()
                    .joinToString("/"),
            )
        }
    }

    private suspend fun RoutingContext.respondResource(read: suspend () -> BookResource?) {
        val resource = try {
            read()
        } catch (e: BookException) {
            logger.debug("Failed to read a part of a book", e)
            null
        } ?: return call.respond(NotFound)
        protect()
        call.response.header(HttpHeaders.CacheControl, "private, max-age=86400")
        call.respondBytes(resource.bytes, ContentType.parse(resource.contentType))
    }

    /** The address contains the token, and the type of a file is never guessed. */
    private fun RoutingContext.protect() {
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header("Referrer-Policy", "no-referrer")
    }

    /** The open book and its file. What the user can see may have changed since it was opened. */
    private suspend fun RoutingContext.findContent(): Pair<BookSession, Path>? {
        val session = sessions[call.parameters["token"]!!] ?: return null
        val user = session.user
        if (!canLogin(user.userId)) return null
        // The session has a copy of them.
        val permissions = userDao.fetchPermissions(user.userId).limitTo(user.permissions)
        if (Permission.Global !in permissions && Permission.ViewCollection !in permissions) return null
        val access = userAccessDao.findAccess(user.userId, permissions)
        val link = mediaLinkDao.findById(session.file.mediaLinkId, access) ?: return null
        return link.filePath
            ?.let(fs::getPath)
            ?.takeIf(Path::exists)
            ?.let { session to it }
    }

    /** A profile can't be used without the account that it belongs to. */
    private suspend fun canLogin(userId: UserId): Boolean {
        val user = userDao.fetchUser(userId)?.takeIf { it.disabled != true } ?: return false
        return user.householdId?.let { userDao.fetchUser(it)?.disabled != true } ?: true
    }

    private fun RoutingContext.bookId() = MetadataId(call.parameters["bookId"]!!)

    private fun RoutingContext.number(name: String): Int = call.parameters[name]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
}
