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
package anystream.library

import anystream.commands.CommandAcceptance
import anystream.commands.LibraryCommand
import anystream.di.ServerScope
import anystream.library.jobs.JobTrigger
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.LibraryTarget
import anystream.models.MediaLinkId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.RemoteId
import anystream.models.RunCause
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * User-facing command surface. Translates each call into a [LibraryCommand]
 * and submits it through [CommandCoordinator]. Plan §2.1.
 *
 * Every method defaults to [RunCause.USER] because callers of this
 * surface are HTTP routes (a user clicked something). Startup and the
 * refresh scheduler pass their own cause.
 */
@SingleIn(ServerScope::class)
@Inject
class LibraryCoordinator(
    private val commandCoordinator: CommandCoordinator,
    private val libraryDao: anystream.db.LibraryDao,
) {
    suspend fun submit(
        command: LibraryCommand,
        requestedBy: UserId? = null,
        cause: RunCause = RunCause.USER,
    ): CommandAcceptance =
        commandCoordinator.submit(
            command,
            trigger = if (cause == RunCause.USER) JobTrigger.MANUAL else JobTrigger.AUTO,
            cause = cause,
            requestedBy = requestedBy,
        )

    suspend fun addLibraryRoot(
        libraryId: LibraryId,
        path: String,
        requestedBy: UserId? = null,
        cause: RunCause = RunCause.USER,
    ): CommandAcceptance = submit(LibraryCommand.AddLibraryRoot(libraryId, path), requestedBy, cause)

    suspend fun removeLibraryRoot(
        directoryId: DirectoryId,
        requestedBy: UserId? = null,
    ): CommandAcceptance = submit(LibraryCommand.RemoveLibraryRoot(directoryId), requestedBy)

    suspend fun rescanDirectory(
        directoryId: DirectoryId,
        requestedBy: UserId? = null,
    ): CommandAcceptance = submit(LibraryCommand.RescanDirectory(directoryId), requestedBy)

    suspend fun rescanLibrary(
        libraryId: LibraryId,
        requestedBy: UserId? = null,
    ): List<CommandAcceptance> =
        libraryDao.fetchLibraryRootDirectories(libraryId).map {
            rescanDirectory(it.id, requestedBy)
        }

    suspend fun cancelDirectory(
        directoryId: DirectoryId,
        requestedBy: UserId? = null,
    ): CommandAcceptance = submit(LibraryCommand.CancelDirectory(directoryId), requestedBy)

    suspend fun identify(
        target: LibraryTarget,
        requestedBy: UserId? = null,
    ): CommandAcceptance = submit(LibraryCommand.IdentifyTarget(target), requestedBy)

    suspend fun rematch(
        mediaLinkId: MediaLinkId,
        remoteId: RemoteId,
        requestedBy: UserId? = null,
    ): CommandAcceptance = submit(LibraryCommand.RematchMediaLink(mediaLinkId, remoteId), requestedBy)

    suspend fun removeMediaLink(
        mediaLinkId: MediaLinkId,
        requestedBy: UserId? = null,
    ): CommandAcceptance = submit(LibraryCommand.RemoveMediaLink(mediaLinkId), requestedBy)

    suspend fun refreshMetadata(
        target: MetadataTarget,
        depth: RefreshDepth,
        requestedBy: UserId? = null,
    ): CommandAcceptance = submit(LibraryCommand.RefreshMetadata(target, depth), requestedBy)

    suspend fun refetchImages(
        target: MetadataTarget,
        requestedBy: UserId? = null,
    ): CommandAcceptance = submit(LibraryCommand.RefetchImages(target), requestedBy)
}
