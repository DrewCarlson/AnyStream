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
package anystream.library.files

import anystream.models.AcquisitionId
import anystream.models.LibraryId
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.RecycledFileId
import anystream.models.RecycledFileRow
import anystream.models.StreamEncoding
import java.nio.file.Path
import kotlin.time.Duration

/** What others may do with the files of the libraries. Every function can be repeated after the server was stopped in between. */
interface LibraryFiles {
    /**
     * Whether the disk of a library folder is there, like a scan sees it. An empty folder only counts as disconnected when the
     * server knows files in it, and a subfolder that was a disk of its own has to be one still.
     */
    suspend fun isConnected(path: Path): Boolean

    /** The watcher ignores changes of this file until it's closed. Scans can still find the file. */
    fun hold(path: Path): AutoCloseable

    /**
     * Reads the streams of any video or subtitle file. One that isn't a video or is broken has none. Null when nobody knows, as the
     * file or `ffprobe` can't be used. Nothing is stored.
     */
    suspend fun measure(path: Path): MeasuredFile?

    /**
     * Adds a file that is at its final path, or corrects the record that is there. The old id, positions and watched state stay
     * when another file had the path. The file is analyzed afterwards, and never matched by its name.
     */
    suspend fun register(file: KnownFile): MediaLink

    /**
     * Moves a file into the recycle bin of its library folder or disk, with the same checks that apply before a file is deleted.
     * The entry is stored before the file is moved.
     *
     * Without [RecycleRequest.keepsRecord], positions move to the new file, and the record is removed. The subtitles that only belong
     * to it are moved as well, but none that somebody else has added or changed.
     */
    suspend fun recycle(request: RecycleRequest): RecycleResult

    /** Moves a file and its subtitles back to where they were and registers them. Never replaces another file. */
    suspend fun restore(id: RecycledFileId): RestoreResult

    /** Deletes a file in the recycle bin with its subtitles for good. */
    suspend fun deleteRecycled(id: RecycledFileId)

    /** Completes what was interrupted when the server stopped while it moved files. Has to run before the first scan. */
    suspend fun finishInterrupted()
}

/** The [streams] have ids that mean nothing. */
class MeasuredFile(
    val duration: Duration?,
    val streams: List<StreamEncoding>,
)

/** A video or subtitle file whose title is known without its name. */
class KnownFile(
    val path: Path,
    val libraryId: LibraryId,
    /** The movie, or the episodes in their order. */
    val titleIds: List<MetadataId>,
    /** Its media link is filled in. Null when the server hasn't imported it. */
    val release: MediaLinkReleaseRow? = null,
    /** The import whose step is saved together with it. */
    val acquisitionId: AcquisitionId? = null,
    val fileIndex: Int? = null,
)

class RecycleRequest(
    val link: MediaLink,
    /** The movie, or all episodes in the file. */
    val titleIds: List<MetadataId>,
    /** Of the movie or show. */
    val title: String,
    /** Whether a new file takes its path and its record. */
    val keepsRecord: Boolean,
    /** The new file, which gets its positions. */
    val replacedBy: MediaLinkId? = null,
    /** Subtitles that only fit to it. Without [keepsRecord], all imported ones go with it that no other file uses. */
    val subtitles: List<MediaLink> = emptyList(),
)

sealed interface RecycleResult {
    class Moved(
        val file: RecycledFileRow,
    ) : RecycleResult

    /** It was gone already. Its record is removed unless it's kept. */
    data object NotFound : RecycleResult

    /** Nothing was changed. */
    class Refused(
        val reason: RecycleRefusal,
    ) : RecycleResult
}

enum class RecycleRefusal {
    /** It isn't the file anymore that the library knows. */
    CHANGED,

    /** Another record has the same file. */
    USED_BY_OTHERS,
    DISCONNECTED,
    NOT_WRITABLE,
}

sealed interface RestoreResult {
    class Restored(
        val link: MediaLink,
    ) : RestoreResult

    /** The recycle bin doesn't have it anymore. */
    data object NotFound : RestoreResult

    /** Another file is at its path. */
    data object PathTaken : RestoreResult

    data object Disconnected : RestoreResult

    data object NotWritable : RestoreResult
}
