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
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * User-facing command surface. Translates each call into a [LibraryCommand]
 * and submits it through [CommandCoordinator]. Plan §2.1.
 *
 * Every method defaults to [JobTrigger.MANUAL] because callers of this
 * surface are HTTP routes (a user clicked something). The file watcher and
 * scheduler call [submit] explicitly with [JobTrigger.AUTO].
 */
@SingleIn(ServerScope::class)
@Inject
class LibraryCoordinator(
    private val commandCoordinator: CommandCoordinator,
) {
    suspend fun submit(
        command: LibraryCommand,
        trigger: JobTrigger = JobTrigger.MANUAL,
    ): CommandAcceptance = commandCoordinator.submit(command, trigger = trigger)

    suspend fun addLibraryRoot(
        libraryId: LibraryId,
        path: String,
        trigger: JobTrigger = JobTrigger.MANUAL,
    ): CommandAcceptance = submit(LibraryCommand.AddLibraryRoot(libraryId, path), trigger)

    suspend fun removeLibraryRoot(
        directoryId: DirectoryId,
        trigger: JobTrigger = JobTrigger.MANUAL,
    ): CommandAcceptance = submit(LibraryCommand.RemoveLibraryRoot(directoryId), trigger)

    suspend fun rescanDirectory(
        directoryId: DirectoryId,
        trigger: JobTrigger = JobTrigger.MANUAL,
    ): CommandAcceptance = submit(LibraryCommand.RescanDirectory(directoryId), trigger)

    suspend fun rescanLibrary(
        libraryId: LibraryId,
        trigger: JobTrigger = JobTrigger.MANUAL,
    ): CommandAcceptance = submit(LibraryCommand.RescanLibrary(libraryId), trigger)

    suspend fun cancelDirectory(
        directoryId: DirectoryId,
        trigger: JobTrigger = JobTrigger.MANUAL,
    ): CommandAcceptance = submit(LibraryCommand.CancelDirectory(directoryId), trigger)

    suspend fun identify(
        target: LibraryTarget,
        trigger: JobTrigger = JobTrigger.MANUAL,
    ): CommandAcceptance = submit(LibraryCommand.IdentifyTarget(target), trigger)

    suspend fun rematch(
        mediaLinkId: MediaLinkId,
        remoteId: RemoteId,
        trigger: JobTrigger = JobTrigger.MANUAL,
    ): CommandAcceptance = submit(LibraryCommand.RematchMediaLink(mediaLinkId, remoteId), trigger)

    suspend fun removeMediaLink(
        mediaLinkId: MediaLinkId,
        trigger: JobTrigger = JobTrigger.MANUAL,
    ): CommandAcceptance = submit(LibraryCommand.RemoveMediaLink(mediaLinkId), trigger)

    suspend fun refreshMetadata(
        target: MetadataTarget,
        depth: RefreshDepth,
        trigger: JobTrigger = JobTrigger.MANUAL,
    ): CommandAcceptance = submit(LibraryCommand.RefreshMetadata(target, depth), trigger)

    suspend fun refetchImages(
        target: MetadataTarget,
        trigger: JobTrigger = JobTrigger.MANUAL,
    ): CommandAcceptance = submit(LibraryCommand.RefetchImages(target), trigger)
}
