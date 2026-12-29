/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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

import anystream.books.BookAuthorImages
import anystream.data.UserSession
import anystream.db.BookDetailsDao
import anystream.db.MediaLinkDao
import anystream.db.MusicDao
import anystream.db.TagsDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.jobs.PreviewStore
import anystream.library.workers.LocalPictures
import anystream.metadata.core.ImageScaler
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.PersonImageStore
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.MediaLinkId
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.SessionId
import anystream.models.TagId
import anystream.service.podcast.PodcastCovers
import anystream.service.user.ApiKeys
import anystream.util.SqlSessionStorage
import anystream.util.apiKey
import anystream.util.findAccess
import anystream.util.readBifFrame
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.http.content.EntityTagVersion
import io.ktor.http.content.versions
import io.ktor.server.http.content.LocalPathContent
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.sessions.*
import io.ktor.utils.io.ClosedByteChannelException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.nameWithoutExtension
import kotlin.time.Duration.Companion.milliseconds

/** Changes are noticed after ten minutes, meanwhile lists of posters need no requests. */
private const val SHOWN_IMAGE_CACHING = "private, max-age=600, stale-while-revalidate=86400"

/** For addresses with the hash of a picture, whose content never changes. */
private const val EXACT_IMAGE_CACHING = "private, max-age=31536000, immutable"

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ImageRoutes(
    val previewStore: PreviewStore,
    val imageStore: MetadataImageStore,
    val personImages: PersonImageStore,
    private val imageScaler: ImageScaler,
    private val mediaLinkDao: MediaLinkDao,
    private val tagsDao: TagsDao,
    private val userAccessDao: UserAccessDao,
    private val sessionStorage: SqlSessionStorage,
    private val apiKeys: ApiKeys,
    private val bookDetailsDao: BookDetailsDao,
    private val authorImages: BookAuthorImages,
    private val podcastCovers: PodcastCovers,
    private val musicDao: MusicDao,
    private val localPictures: LocalPictures,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/image") {
            get("/previews/{mediaLinkId}") {
                getPreviewBif()
            }
            get("/previews/{mediaLinkId}/{position}.jpg") {
                getPreviewPicture()
            }
            get("/{imageKey}/{imageType}.jpg") {
                getImage()
            }
        }
    }

    /**
     * What the user can see, or each of the users who are signed in in the same browser.
     *
     * Apps from before access could be limited load pictures without a session.
     */
    private suspend fun RoutingContext.findAccesses(): List<ContentAccess> {
        val key = call.apiKey()
        if (key != null) return listOfNotNull(apiKeys.authenticate(key)).map { userAccessDao.findAccess(it.session) }
        val sessions = call.sessions.get<UserSession>()?.let(::listOf) ?: findCookieSessions()
        return sessions.map { userAccessDao.findAccess(it) }.ifEmpty { listOf(userAccessDao.findCommonAccess()) }
    }

    /**
     * Browsers load pictures without the header. Ports share their cookies, so there can be some of other
     * servers and users.
     * No other route may accept them, because other sites could make a browser send them.
     */
    private suspend fun RoutingContext.findCookieSessions(): List<UserSession> =
        call.request.cookies.rawCookies
            .filterKeys { it.startsWith(UserSession.KEY) }
            .values
            .mapNotNull { sessionStorage.find(SessionId(it)) }

    suspend fun RoutingContext.getPreviewBif() {
        val mediaLinkId = MediaLinkId(call.parameters["mediaLinkId"] ?: return call.respond(NotFound))
        if (findAccesses().none { mediaLinkDao.findById(mediaLinkId, it) != null }) return call.respond(NotFound)
        val imagePath = previewStore.file(mediaLinkId)
        call.response.header(HttpHeaders.CacheControl, "private")
        if (imagePath.exists()) {
            call.respondPath(imagePath)
        } else {
            call.respond(NotFound)
        }
    }

    /** One of the pictures for seeking, for a scene that starts at a position in milliseconds. */
    suspend fun RoutingContext.getPreviewPicture() {
        val mediaLinkId = MediaLinkId(call.parameters["mediaLinkId"]!!)
        val position = call.parameters["position"]?.toLongOrNull()?.milliseconds ?: return respondNotFound()
        if (findAccesses().none { mediaLinkDao.findById(mediaLinkId, it) != null }) return respondNotFound()
        val picture = withContext(Dispatchers.IO) {
            previewStore.file(mediaLinkId).takeIf { it.exists() }?.let { readBifFrame(it, position) }
        } ?: return respondNotFound()
        call.response.header(HttpHeaders.CacheControl, SHOWN_IMAGE_CACHING)
        call.respondBytes(picture, ContentType.Image.JPEG)
    }

    suspend fun RoutingContext.getImage() {
        val imageKey = call.parameters["imageKey"] ?: return call.respond(NotFound)
        val imageTypeRaw = call.parameters["imageType"]
            ?: return call.respond(UnprocessableEntity, "url param 'imageType' is required")
        val width = call.parameters["width"]?.toIntOrNull() ?: 0

        val accesses = findAccesses()
        if (imageTypeRaw == "people") {
            val personId = TagId(imageKey)
            if (accesses.none { tagsDao.isPersonVisible(personId, it) }) return respondNotFound()
            val imagePath = personImages.get(personId) ?: return respondNotFound()
            call.response.header(HttpHeaders.CacheControl, SHOWN_IMAGE_CACHING)
            return call.respondPath(imageScaler.scale(imagePath, width))
        }
        if (imageTypeRaw == "authors") {
            val pictureId = accesses.firstNotNullOfOrNull { bookDetailsDao.findVisiblePicture(imageKey, it) } ?: return respondNotFound()
            val imagePath = authorImages.find(imageKey, pictureId) ?: return respondNotFound()
            call.response.header(HttpHeaders.CacheControl, SHOWN_IMAGE_CACHING)
            return call.respondPath(imageScaler.scale(imagePath, width))
        }
        val imageType = ImageType.fromLegacyString(imageTypeRaw)
            ?: return call.respond(UnprocessableEntity, "unknown imageType '$imageTypeRaw'")
        // The path has either the id or the remote id, but `metadata_image` only the id.
        val title = accesses.firstNotNullOfOrNull { musicDao.findTitle(MetadataId(imageKey), it) }
            ?: return if (imageType == ImageType.POSTER) respondPodcastCover(MetadataId(imageKey), accesses, width) else respondNotFound()
        call.parameters["file"]?.let { return respondLocalPicture(title, it, width) }
        val hash = call.parameters["image"]
        val image = imageStore.get(title.id, imageType, hash) ?: return respondNotFound()
        val file = imageScaler.scale(image.path, width)
        val type = when {
            file == image.path -> ContentType.parse(image.mimeType)
            file.extension == "png" -> ContentType.Image.PNG
            else -> ContentType.Image.JPEG
        }
        call.response.header(HttpHeaders.CacheControl, if (hash == null) SHOWN_IMAGE_CACHING else EXACT_IMAGE_CACHING)
        call.response.header("X-Content-Type-Options", "nosniff")
        val content = LocalPathContent(file, type).apply {
            // The time of the file says nothing, because users can choose an older picture again.
            versions = listOf(EntityTagVersion(file.nameWithoutExtension))
        }
        try {
            call.respond(content)
        } catch (_: ClosedByteChannelException) {
            // request was cancelled while reading file
        }
    }

    /** One of those that can be chosen for a title. The [key] changes together with the file. */
    private suspend fun RoutingContext.respondLocalPicture(
        title: Metadata,
        key: String,
        width: Int,
    ) {
        val picture = localPictures.load(title, key)?.let { imageScaler.scale(it, width) } ?: return respondNotFound()
        call.response.header(HttpHeaders.CacheControl, EXACT_IMAGE_CACHING)
        call.response.header("X-Content-Type-Options", "nosniff")
        call.respondBytes(picture.bytes, ContentType.parse(picture.mimeType))
    }

    private suspend fun RoutingContext.respondPodcastCover(
        podcastId: MetadataId,
        accesses: List<ContentAccess>,
        width: Int,
    ) {
        val cover = podcastCovers.get(podcastId, accesses) ?: return respondNotFound()
        call.response.header(HttpHeaders.CacheControl, SHOWN_IMAGE_CACHING)
        call.response.header("X-Content-Type-Options", "nosniff")
        call.respondPath(imageScaler.scale(cover, width))
    }

    /** Other users can have access, and the picture of a new title comes a moment later. */
    private suspend fun RoutingContext.respondNotFound() {
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respond(NotFound)
    }
}
