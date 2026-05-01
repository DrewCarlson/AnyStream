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
    data class AddLibraryRoot(
        val libraryId: LibraryId,
        val path: String,
    ) : LibraryCommand

    @Serializable
    data class RemoveLibraryRoot(
        val directoryId: DirectoryId,
    ) : LibraryCommand

    @Serializable
    data class RescanDirectory(
        val directoryId: DirectoryId,
    ) : LibraryCommand

    /**
     * Rescan the entire library: one DISCOVER job at the LIBRARY scope.
     * The discoverer iterates every root directory under one root job id so
     * the user sees a single Scan in the Activity view.
     */
    @Serializable
    data class RescanLibrary(
        val libraryId: LibraryId,
    ) : LibraryCommand

    @Serializable
    data class CancelDirectory(
        val directoryId: DirectoryId,
    ) : LibraryCommand

    @Serializable
    data class IdentifyTarget(
        val target: LibraryTarget,
    ) : LibraryCommand

    @Serializable
    data class RematchMediaLink(
        val mediaLinkId: MediaLinkId,
        val remoteId: RemoteId,
    ) : LibraryCommand

    @Serializable
    data class RemoveMediaLink(
        val mediaLinkId: MediaLinkId,
    ) : LibraryCommand

    @Serializable
    data class RefreshMetadata(
        val target: MetadataTarget,
        val depth: RefreshDepth,
    ) : LibraryCommand

    @Serializable
    data class RefetchImages(
        val target: MetadataTarget,
    ) : LibraryCommand
}
