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
package anystream.models.api

import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.StreamEncoding
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** What takes space on the disks of the server. Sizes are those of the last scan. */
@Poko
@Serializable
class StorageOverview(
    val libraries: List<StorageLibrary>,
    val disks: List<StorageDisk>,
    /** Made for devices that download, until they have them. */
    val downloads: StorageFiles,
    val preparedVersions: StorageFiles,
    /** The pictures for seeking. */
    val previews: StorageFiles,
    /** Deleted previews are made again while this is true. */
    val arePreviewsEnabled: Boolean,
)

@Poko
@Serializable
class StorageLibrary(
    val id: LibraryId,
    val name: String,
    val mediaKind: MediaKind,
    /** With subtitles, extras and everything else that belongs to it. */
    val sizeBytes: Long,
    val files: Int,
)

@Poko
@Serializable
class StorageDisk(
    /** The folders of libraries on it. */
    val folders: List<StorageFolder>,
    /** Whether the server stores its own files on it. */
    val hasServerFiles: Boolean,
    /** Null for the folders that can't be read, because their disk is disconnected for example. */
    val totalBytes: Long? = null,
    val freeBytes: Long? = null,
)

@Poko
@Serializable
class StorageFolder(
    val libraryId: LibraryId,
    val path: String,
    val sizeBytes: Long,
)

@Poko
@Serializable
class StorageFiles(
    val sizeBytes: Long,
    val files: Int,
)

/** A movie or a show with all its videos. */
@Poko
@Serializable
class StorageTitle(
    val id: MetadataId,
    val title: String,
    val sizeBytes: Long,
    val files: Int,
    /** By anybody, null if never. */
    val lastWatchedAt: Instant? = null,
)

@Poko
@Serializable
class StorageTitles(
    /** The requested page, the largest first. */
    val titles: List<StorageTitle>,
    /** How many there are on all pages. */
    val total: Int,
)

/** A movie or an episode with more than one video. */
@Poko
@Serializable
class StorageVersions(
    val id: MetadataId,
    val title: String,
    val showTitle: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    /** The largest first. */
    val files: List<StorageVersion>,
)

@Poko
@Serializable
class StorageVersion(
    val mediaLink: MediaLink,
    val streams: List<StreamEncoding>,
)

@Poko
@Serializable
class StorageVersionsResponse(
    /** The requested page, those that take the most space first. */
    val titles: List<StorageVersions>,
    /** How many there are on all pages. */
    val total: Int,
)

/** Asks for the videos of movies and shows, only in one library if [libraryId] is set. */
@Poko
@Serializable
class StorageFilesBody(
    val titleIds: List<MetadataId>,
    val libraryId: LibraryId? = null,
) {
    companion object {
        const val MAX_TITLES = 500
    }
}

/** A video as it was at the last scan. */
@Poko
@Serializable
class StorageFile(
    val id: MediaLinkId,
    val path: String,
    val sizeBytes: Long,
    /** In milliseconds since 1970. */
    val modifiedAt: Long? = null,
) {
    constructor(link: MediaLink) : this(link.id, link.filePath.orEmpty(), link.sizeBytes ?: 0, link.modifiedAt)
}

@Poko
@Serializable
class StorageFilesResponse(
    val files: List<StorageFile>,
)

/** Removes videos from the library. */
@Poko
@Serializable
class StorageRemovalBody(
    /** As the user has seen them. */
    val files: List<StorageFile>,
    /**
     * Also from the disk, for good, except those that aren't the same as in [files] anymore.
     * Needs [anystream.models.Permission.ConfigureSystem].
     */
    val deleteFiles: Boolean = false,
) {
    companion object {
        const val MAX_FILES = 10_000
    }
}

@Poko
@Serializable
class StorageRemovalResponse(
    val removedFiles: Int,
    val failedFiles: Int = 0,
)
