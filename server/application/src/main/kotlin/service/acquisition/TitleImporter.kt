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
package anystream.service.acquisition

import anystream.acquisition.AcquisitionException
import anystream.commands.CommandAcceptance
import anystream.commands.WorkerOutcome
import anystream.di.ServerScope
import anystream.library.LibraryCoordinator
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.MetadataMutation
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.RemoteId
import anystream.models.UserId
import anystream.models.api.AcquisitionProblem
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.plugins.ResponseException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger(TitleImporter::class.java)

/** Adds movies and shows that the server has no files of. */
@SingleIn(ServerScope::class)
@Inject
class TitleImporter(
    private val metadata: CoreMetadataService,
    private val coordinator: LibraryCoordinator,
) {
    /**
     * Throws an [AcquisitionException] when the metadata provider doesn't answer or doesn't have it.
     *
     * @param store adds the title, which can also be there already, to a library. Its pictures can only be loaded afterwards.
     */
    suspend fun <T> import(
        remoteId: RemoteId,
        userId: UserId?,
        store: suspend (MetadataId) -> T,
    ): T {
        val mutation = metadata.import(remoteId).getTitleOrThrow()
        val target = when (mutation) {
            is MetadataMutation.Movie -> MetadataTarget.Movie(mutation.metadataId).takeIf { mutation.inserted }
            is MetadataMutation.TvShow -> MetadataTarget.Show(mutation.metadataId).takeIf { mutation.inserted }
        }
        try {
            return store(mutation.metadataId)
        } finally {
            // The title stays when it couldn't be added to the library.
            if (target != null) loadPictures(target, remoteId, userId)
        }
    }

    private suspend fun loadPictures(
        target: MetadataTarget,
        remoteId: RemoteId,
        userId: UserId?,
    ) {
        try {
            val answer = coordinator.refetchImages(target, userId)
            if (answer is CommandAcceptance.Rejected) logger.warn("The pictures of {} can't be loaded: {}", remoteId, answer.reason)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.warn("Couldn't load the pictures of {}", remoteId, e)
        }
    }
}

internal fun titleNotFound() = AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND)

internal fun <T> WorkerOutcome<T>.getTitleOrThrow(): T {
    if (this is WorkerOutcome.Failure && saysTitleIsMissing) throw titleNotFound()
    return getOrThrow()
}

internal fun <T> WorkerOutcome<T>.getOrThrow(): T =
    when (this) {
        is WorkerOutcome.Success -> {
            value
        }

        is WorkerOutcome.Failure -> {
            logger.info("The metadata provider didn't answer: {}", this::class.simpleName)
            throw AcquisitionException(AcquisitionProblem.PROVIDER_UNREACHABLE)
        }
    }

/** The provider could be asked and doesn't have it, or nobody knows this kind of id. */
private val WorkerOutcome.Failure.saysTitleIsMissing: Boolean
    get() = when (this) {
        is WorkerOutcome.Failure.ProviderFailure -> {
            val cause = cause
            // An unreadable answer is an illegal argument as well.
            (cause is ResponseException && cause.response.status == HttpStatusCode.NotFound) ||
                (cause is IllegalArgumentException && cause !is SerializationException) ||
                // No provider has this name.
                cause is NoSuchElementException
        }

        is WorkerOutcome.Failure.ParserFailure, WorkerOutcome.Failure.UnsupportedMediaKind -> {
            true
        }

        else -> {
            false
        }
    }
