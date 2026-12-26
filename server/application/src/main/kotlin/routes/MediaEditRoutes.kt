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

import anystream.commands.WorkerOutcome
import anystream.commands.map
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.MusicDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.library.EpisodeOrderEditor
import anystream.library.observability.NotificationBus
import anystream.library.workers.NfoExporter
import anystream.metadata.core.EditResult
import anystream.metadata.core.ImageEditor
import anystream.metadata.core.MetadataEditor
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.ChooseEpisodeOrderBody
import anystream.models.api.ChooseImageBody
import anystream.models.api.MAX_IMAGE_BYTES
import anystream.models.api.MediaEditBody
import anystream.models.api.MediaField
import anystream.models.api.Notification
import anystream.service.stream.StreamService
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.PayloadTooLarge
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.http.HttpStatusCode.Companion.UnsupportedMediaType
import io.ktor.server.auth.authenticate
import io.ktor.server.request.acceptLanguageItems
import io.ktor.server.request.contentLength
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray
import org.drewcarlson.ktor.permissions.withPermission

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class MediaEditRoutes(
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val musicDao: MusicDao,
    private val userAccessDao: UserAccessDao,
    private val metadataEditor: MetadataEditor,
    private val imageEditor: ImageEditor,
    private val episodeOrderEditor: EpisodeOrderEditor,
    private val streamService: StreamService,
    private val notificationBus: NotificationBus,
    private val nfoExporter: NfoExporter,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/media/{metadataId}") {
            authenticate {
                withPermission(Permission.ManageCollection) {
                    route("/edit") {
                        get { getEdit() }
                        patch { edit() }
                    }
                    route("/episode-order") {
                        get { findEpisodeOrders() }
                        put { chooseEpisodeOrder() }
                        delete { resetEpisodeOrder() }
                    }
                    route("/images") {
                        get { findImages() }
                        route("/{imageType}") {
                            put { chooseImage() }
                            post { uploadImage() }
                            delete {
                                changeImage(refused = NotFound) { title, type ->
                                    imageEditor.reset(title, type)
                                    true
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun RoutingContext.getEdit() {
        val title = findTitle() ?: return
        val edit = metadataEditor.find(title.id)
        if (edit == null) call.respond(NotFound) else call.respond(edit)
    }

    private suspend fun RoutingContext.edit() {
        val title = findTitle() ?: return
        val changes = runCatching { call.receive<MediaEditBody>() }.getOrNull()?.fields ?: return call.respond(UnprocessableEntity)
        // Everyone hears about a change that was made, even when the client is gone.
        val result = withContext(NonCancellable) {
            metadataEditor.edit(title, changes).also { if (it == EditResult.Changed) publishEdit(title, changes.keys) }
        }
        when (result) {
            EditResult.Changed -> call.respond(NoContent)
            is EditResult.Invalid -> call.respond(UnprocessableEntity, result.field)
            EditResult.NotFound -> call.respond(NotFound)
        }
    }

    private suspend fun publishEdit(
        title: Metadata,
        fields: Set<MediaField>,
    ) {
        if (MediaField.CONTENT_RATING in fields) streamService.endForbiddenSessions()
        mediaLinkDao
            .findLibraryId(title.rootId ?: title.id, ContentAccess.All)
            ?.let { notificationBus.emit(Notification.MediaChanged(it)) }
        if (title.mediaKind != MediaKind.BOOK && title.mediaKind != MediaKind.AUDIOBOOK) nfoExporter.writeEdited(title)
    }

    private suspend fun RoutingContext.findEpisodeOrders() {
        val show = findShow() ?: return
        when (val orders = episodeOrderEditor.find(show)) {
            is WorkerOutcome.Success -> call.respond(orders.value)
            is WorkerOutcome.Failure -> respondProviderFailure(orders)
        }
    }

    private suspend fun RoutingContext.chooseEpisodeOrder() {
        val show = findShow() ?: return
        val choice = runCatching { call.receive<ChooseEpisodeOrderBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        changeEpisodeOrder { episodeOrderEditor.choose(show, choice, currentUserId()) }
    }

    private suspend fun RoutingContext.resetEpisodeOrder() {
        val show = findShow() ?: return
        changeEpisodeOrder { episodeOrderEditor.reset(show, currentUserId()).map { true } }
    }

    private suspend fun RoutingContext.changeEpisodeOrder(change: suspend () -> WorkerOutcome<Boolean>) {
        when (val result = withContext(NonCancellable) { change() }) {
            is WorkerOutcome.Success -> call.respond(if (result.value) NoContent else UnprocessableEntity)
            is WorkerOutcome.Failure -> respondProviderFailure(result)
        }
    }

    private suspend fun RoutingContext.findShow(): Metadata? = findTitle { it.mediaType == MediaType.TV_SHOW }

    private suspend fun RoutingContext.findImages() {
        val title = findTitleWithImages() ?: return
        val languages = call.request
            .acceptLanguageItems()
            .map { it.value }
            .filter { it != "*" }
        call.respond(imageEditor.findOptions(title, languages))
    }

    private suspend fun RoutingContext.chooseImage() {
        val choice = runCatching { call.receive<ChooseImageBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        changeImage(refused = UnprocessableEntity) { title, type -> imageEditor.choose(title, type, choice) }
    }

    /** The body is only the picture. What a client calls it doesn't matter. */
    private suspend fun RoutingContext.uploadImage() {
        changeImage(refused = UnsupportedMediaType) { title, type ->
            val isTooLarge = (call.request.contentLength() ?: 0) > MAX_IMAGE_BYTES
            val bytes = if (isTooLarge) null else call.receiveChannel().readBuffer(MAX_IMAGE_BYTES + 1L).readByteArray()
            if (bytes == null || bytes.size > MAX_IMAGE_BYTES) {
                call.respond(PayloadTooLarge)
                return
            }
            imageEditor.upload(title, type, bytes)
        }
    }

    private suspend inline fun RoutingContext.changeImage(
        refused: HttpStatusCode,
        change: (Metadata, ImageType) -> Boolean,
    ) {
        val title = findTitleWithImages() ?: return
        val type = ImageType
            .fromLegacyString(call.parameters["imageType"]!!)
            ?.takeIf { it in imageEditor.typesOf(title) } ?: return call.respond(NotFound)
        if (!change(title, type)) return call.respond(refused)
        withContext(NonCancellable) {
            notificationBus.emit(Notification.MediaImageChanged(title.id, type, System.currentTimeMillis()))
            // Their pages and lists only ask for a cover when there is one.
            if (title.mediaKind in FILE_KINDS) findLibraryId(title)?.let { notificationBus.emit(Notification.MediaChanged(it)) }
        }
        call.respond(NoContent)
    }

    private suspend fun findLibraryId(title: Metadata): LibraryId? =
        if (title.mediaType == MediaType.MUSIC_ARTIST) {
            musicDao.findArtist(title.id, ContentAccess.All)?.libraryId
        } else {
            mediaLinkDao.findLibraryId(title.id, ContentAccess.All)
        }

    /** Null when it was answered that there is no such title. */
    private suspend fun RoutingContext.findTitle(): Metadata? = findTitle { it.mediaKind != MediaKind.MUSIC }

    private suspend fun RoutingContext.findTitleWithImages(): Metadata? = findTitle { imageEditor.typesOf(it).isNotEmpty() }

    private suspend fun RoutingContext.findTitle(isUsable: (Metadata) -> Boolean): Metadata? {
        val title = metadataDao
            .find(MetadataId(call.parameters["metadataId"]!!), contentAccess(userAccessDao))
            ?.takeIf(isUsable)
        if (title == null) call.respond(NotFound)
        return title
    }

    private companion object {
        /** They have pages and lists of their own. */
        val FILE_KINDS = setOf(MediaKind.MUSIC, MediaKind.AUDIOBOOK, MediaKind.BOOK)
    }
}
