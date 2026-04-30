package anystream.commands

import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.LibraryTarget
import anystream.models.MediaLinkId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.RemoteId
import kotlinx.serialization.Serializable

/**
 * Top-level command surface accepted by the library coordinator.
 *
 * See `docs/development/library-and-metadata-architecture-plan.md` §2.3.
 */
@Serializable
sealed interface LibraryCommand {

    @Serializable
    data class AddLibraryRoot(val libraryId: LibraryId, val path: String) : LibraryCommand

    @Serializable
    data class RemoveLibraryRoot(val directoryId: DirectoryId) : LibraryCommand

    @Serializable
    data class RescanDirectory(val directoryId: DirectoryId) : LibraryCommand

    @Serializable
    data class CancelDirectory(val directoryId: DirectoryId) : LibraryCommand

    @Serializable
    data class IdentifyTarget(val target: LibraryTarget) : LibraryCommand

    @Serializable
    data class RematchMediaLink(
        val mediaLinkId: MediaLinkId,
        val remoteId: RemoteId,
    ) : LibraryCommand

    @Serializable
    data class RemoveMediaLink(val mediaLinkId: MediaLinkId) : LibraryCommand

    @Serializable
    data class RefreshMetadata(
        val target: MetadataTarget,
        val depth: RefreshDepth,
    ) : LibraryCommand

    @Serializable
    data class RefetchImages(val target: MetadataTarget) : LibraryCommand
}
