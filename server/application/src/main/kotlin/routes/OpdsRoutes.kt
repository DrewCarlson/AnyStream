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

import anystream.books.BookException
import anystream.books.BookReader
import anystream.db.BookDao
import anystream.db.MediaLinkDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.metadata.core.ImageScaler
import anystream.metadata.core.MetadataImageStore
import anystream.models.ImageType
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.BookFile
import anystream.models.api.BookFormat
import anystream.service.opds.ACQUISITION_TYPE
import anystream.service.opds.NAVIGATION_TYPE
import anystream.service.opds.OPDS_PATH
import anystream.service.opds.OpdsCatalog
import anystream.service.opds.OpdsFeed
import anystream.service.opds.OpdsViewer
import anystream.service.opds.SEARCH_TYPE
import anystream.service.opds.contentType
import anystream.service.opds.createSearchDescription
import anystream.service.opds.toXml
import anystream.util.READING_APPS
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.server.auth.authenticate
import io.ktor.server.http.content.LocalPathContent
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.util.getOrFail
import org.drewcarlson.ktor.permissions.withAnyPermission
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.name

private const val IMAGE_CACHING = "private, max-age=600"
private const val PAGE_CACHING = "private, max-age=86400"

/** An OPDS catalog, with which reading apps find and download books and comics. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class OpdsRoutes(
    private val catalog: OpdsCatalog,
    private val bookDao: BookDao,
    private val mediaLinkDao: MediaLinkDao,
    private val userAccessDao: UserAccessDao,
    private val reader: BookReader,
    private val imageStore: MetadataImageStore,
    private val imageScaler: ImageScaler,
    private val fs: FileSystem,
) : RoutingController {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override fun init(parent: Route) {
        // The address is typed by hand, so it is not below /api.
        (parent.parent ?: parent).route(OPDS_PATH) {
            authenticate(READING_APPS) {
                withAnyPermission(Permission.ViewCollection) {
                    get { getRoot() }
                    get("/") { getRoot() }
                    get("/new") { respondFeed(catalog.findNew(viewer())) }
                    get("/reading") { respondFeed(catalog.findReading(viewer())) }
                    get("/search.xml") { respondXml(createSearchDescription(), SEARCH_TYPE) }
                    get("/search") { respondFeed(catalog.search(call.parameters["q"].orEmpty(), viewer())) }
                    route("/libraries/{libraryId}") {
                        get { respondFeed(catalog.findLibrary(libraryId(), contentAccess(userAccessDao))) }
                        get("/books") { getBooks() }
                        get("/authors") { respondFeed(catalog.findAuthors(libraryId(), viewer(), page())) }
                        get("/series") { respondFeed(catalog.findSeries(libraryId(), viewer(), page())) }
                    }
                    route("/books/{bookId}") {
                        get("/cover") { getCover() }
                        get("/files/{mediaLinkId}/{name}") { getFile() }
                        get("/pages/{mediaLinkId}/{page}") { getPage() }
                    }
                }
            }
        }
    }

    suspend fun RoutingContext.getRoot() = respondFeed(catalog.findRoot(viewer()))

    suspend fun RoutingContext.getBooks() =
        respondFeed(catalog.findBooks(libraryId(), viewer(), page(), call.parameters["author"], call.parameters["series"]))

    suspend fun RoutingContext.getCover() {
        val bookId = bookId()
        if (bookDao.findFiles(bookId, contentAccess(userAccessDao)).isEmpty()) return call.respond(NotFound)
        val image = imageStore.get(bookId, ImageType.POSTER) ?: return call.respond(NotFound)
        val file = imageScaler.scale(image.path, call.parameters["width"]?.toIntOrNull() ?: 0)
        val type = when {
            file == image.path -> ContentType.parse(image.mimeType)
            file.extension == "png" -> ContentType.Image.PNG
            else -> ContentType.Image.JPEG
        }
        call.response.header(HttpHeaders.CacheControl, IMAGE_CACHING)
        respondFile(file, type)
    }

    suspend fun RoutingContext.getFile() {
        val (file, path) = findFile() ?: return call.respond(NotFound)
        // A header can't contain every letter of a name, this one is encoded.
        val name = ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileNameAsterisk, path.name)
        call.response.header(HttpHeaders.ContentDisposition, name.toString())
        respondFile(path, ContentType.parse(file.format.contentType))
    }

    /** One page of a comic, from 0. Apps also load pages in advance, so this doesn't tell what was read. */
    suspend fun RoutingContext.getPage() {
        val (file, path) = findFile()?.takeIf { (file) -> file.format == BookFormat.COMIC } ?: return call.respond(NotFound)
        val number = call.parameters["page"]?.toIntOrNull()?.takeIf { it in 0 until file.length } ?: return call.respond(NotFound)
        val page = try {
            reader.readPage(path, number)
        } catch (e: BookException) {
            logger.debug("Failed to read a page", e)
            null
        } ?: return call.respond(NotFound)
        call.response.header(HttpHeaders.CacheControl, PAGE_CACHING)
        call.response.header("X-Content-Type-Options", "nosniff")
        call.respondBytes(page.bytes, ContentType.parse(page.contentType))
    }

    private suspend fun RoutingContext.findFile(): Pair<BookFile, Path>? {
        val access = contentAccess(userAccessDao)
        val file = bookDao.findFiles(bookId(), access).find { it.mediaLinkId.value == call.parameters["mediaLinkId"] } ?: return null
        return mediaLinkDao
            .findById(file.mediaLinkId, access)
            ?.filePath
            ?.let(fs::getPath)
            ?.takeIf(Path::exists)
            ?.let { file to it }
    }

    private suspend fun RoutingContext.respondFile(
        path: Path,
        type: ContentType,
    ) {
        call.response.header("X-Content-Type-Options", "nosniff")
        call.respond(LocalPathContent(path, type))
    }

    private suspend fun RoutingContext.respondFeed(feed: OpdsFeed?) {
        if (feed == null) return call.respond(NotFound)
        respondXml(feed.toXml(), if (feed.hasBooks) ACQUISITION_TYPE else NAVIGATION_TYPE)
    }

    private suspend fun RoutingContext.respondXml(
        text: String,
        type: String,
    ) {
        call.response.header(HttpHeaders.CacheControl, "private, no-cache")
        call.respondBytes(text.encodeToByteArray(), ContentType.parse(type))
    }

    private suspend fun RoutingContext.viewer() = OpdsViewer(checkNotNull(currentUserId()), contentAccess(userAccessDao))

    private fun RoutingContext.libraryId() = LibraryId(call.parameters.getOrFail("libraryId"))

    private fun RoutingContext.bookId() = MetadataId(call.parameters.getOrFail("bookId"))

    private fun RoutingContext.page(): Int = call.parameters["page"]?.toIntOrNull() ?: 1
}
