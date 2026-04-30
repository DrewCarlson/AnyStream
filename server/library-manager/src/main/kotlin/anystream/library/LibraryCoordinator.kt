package anystream.library

import anystream.commands.CommandAcceptance
import anystream.commands.LibraryCommand
import anystream.db.LibraryDao
import anystream.di.ServerScope
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.LibraryTarget
import anystream.models.MediaLinkId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.RemoteId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * User-facing command surface. Translates each call into a [LibraryCommand]
 * and submits it through [CommandCoordinator]. Plan §2.1.
 */
@SingleIn(ServerScope::class)
@Inject
class LibraryCoordinator(
    private val commandCoordinator: CommandCoordinator,
) {
    suspend fun submit(command: LibraryCommand): CommandAcceptance = commandCoordinator.submit(command)

    suspend fun addLibraryRoot(
        libraryId: LibraryId,
        path: String,
    ): CommandAcceptance = submit(LibraryCommand.AddLibraryRoot(libraryId, path))

    suspend fun removeLibraryRoot(directoryId: DirectoryId): CommandAcceptance = submit(LibraryCommand.RemoveLibraryRoot(directoryId))

    suspend fun rescanDirectory(directoryId: DirectoryId): CommandAcceptance = submit(LibraryCommand.RescanDirectory(directoryId))

    suspend fun cancelDirectory(directoryId: DirectoryId): CommandAcceptance = submit(LibraryCommand.CancelDirectory(directoryId))

    suspend fun identify(target: LibraryTarget): CommandAcceptance = submit(LibraryCommand.IdentifyTarget(target))

    suspend fun rematch(
        mediaLinkId: MediaLinkId,
        remoteId: RemoteId,
    ): CommandAcceptance = submit(LibraryCommand.RematchMediaLink(mediaLinkId, remoteId))

    suspend fun removeMediaLink(mediaLinkId: MediaLinkId): CommandAcceptance = submit(LibraryCommand.RemoveMediaLink(mediaLinkId))

    suspend fun refreshMetadata(
        target: MetadataTarget,
        depth: RefreshDepth,
    ): CommandAcceptance = submit(LibraryCommand.RefreshMetadata(target, depth))

    suspend fun refetchImages(target: MetadataTarget): CommandAcceptance = submit(LibraryCommand.RefetchImages(target))
}
