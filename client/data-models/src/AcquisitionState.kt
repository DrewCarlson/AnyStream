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
package anystream.models

/** How far a download is that the server takes care of. */
enum class AcquisitionState {
    /** The client hasn't confirmed it yet. */
    SENDING,

    /** The files in it are checked before the data is loaded, as far as the client can tell them. */
    CHECKING,
    DOWNLOADING,
    IMPORTING,

    /** The library has everything, but it's still in the client. Usenet has no such time. */
    SEEDING,
    NEEDS_ATTENTION,
    FINISHED,
    FAILED,
    CANCELLED,
    ;

    val isFinal: Boolean get() = this == FINISHED || this == FAILED || this == CANCELLED
}

/** Why a download needs attention or failed, or its release was blocked. */
enum class AcquisitionReason {
    /** It isn't clear which file is which episode. */
    FILES_UNCLEAR,
    REMOVED_IN_CLIENT,
    CLIENT_REFUSED,
    CLIENT_ERROR,
    FOLDER_NOT_FOUND,
    NOT_WRITABLE,

    /** Another file is where the new one should go. */
    FILE_EXISTS,

    /** The list of files of a magnet link didn't arrive. */
    NO_METADATA,
    STALLED,

    /** Parts are missing on the news servers and couldn't be repaired. */
    INCOMPLETE,
    NEEDS_PASSWORD,
    UNPACKING_FAILED,

    /** Has a program or script, or a video that ends like one. */
    DANGEROUS_FILE,

    /** An archive in a torrent. */
    ARCHIVE,
    NO_VIDEO,

    /** Too short, or too small for its length. */
    SAMPLE,

    /** The video can't be read. */
    BROKEN_FILE,

    /** Has other episodes than it says. */
    WRONG_CONTENT,

    /** The measured quality isn't what the name says, and isn't wanted. */
    WRONG_QUALITY,
    WRONG_LANGUAGE,

    /** A person decided it. */
    BY_USER,
    ;

    /** Whether the release is to blame, so that it's blocked and the next one is tried. */
    val isFaultOfRelease: Boolean
        get() = when (this) {
            NO_METADATA,
            STALLED,
            INCOMPLETE,
            NEEDS_PASSWORD,
            UNPACKING_FAILED,
            DANGEROUS_FILE,
            ARCHIVE,
            NO_VIDEO,
            SAMPLE,
            BROKEN_FILE,
            WRONG_CONTENT,
            WRONG_QUALITY,
            WRONG_LANGUAGE,
            -> true

            FILES_UNCLEAR,
            REMOVED_IN_CLIENT,
            CLIENT_REFUSED,
            CLIENT_ERROR,
            FOLDER_NOT_FOUND,
            NOT_WRITABLE,
            FILE_EXISTS,
            BY_USER,
            -> false
        }
}

/** What a download waits for, it goes on by itself. */
enum class AcquisitionWaitingReason {
    CLIENT_UNREACHABLE,
    LIBRARY_DISCONNECTED,
    NOT_ENOUGH_SPACE,

    /** Somebody plays the file that is replaced. */
    FILE_IN_USE,
}

enum class AcquisitionStart {
    FEED,
    PLANNED_SEARCH,

    /** A person chose it for a title. */
    USER,

    /** A person downloaded it without a title. */
    UNLINKED,

    /** Was in the client before, and a person assigned it to a title. */
    ASSIGNED,

    /** Came over from another program. */
    TAKEN_OVER,
}

/** What still has to be removed from the client. */
enum class AcquisitionRemoval {
    KEEP_FILES,
    WITH_FILES,
}

enum class AcquisitionItemState {
    WANTED,
    IMPORTED,

    /** The download doesn't have it. */
    NOT_INCLUDED,

    /** There is a file that is as good. */
    SKIPPED,
}

enum class FileTransfer {
    /** The download and the library share the file. */
    LINK,
    COPY,

    /** The download doesn't keep the file, like all of Usenet. */
    MOVE,
}

/** How far the import of a file is, each is stored before the work on it starts. */
enum class ImportStep {
    PLANNED,
    TRANSFERRING,
    PLACED,

    /** The next three are only for a file that takes the path of the one it replaces. */
    PLACED_TEMPORARY,
    OLD_IN_BIN,
    RENAMED,
    REGISTERED,
    REPLACING,
    DONE,

    /** Isn't imported, like a sample. */
    SKIPPED,
}

enum class AcquisitionEventKind {
    STARTED,
    IMPORTED,
    REPLACED,
    FAILED,
    REMOVED,
    RESTORED,
    FILE_DELETED,
}

/** How the server knows from which release a file is. */
enum class ReleaseOrigin {
    IMPORTED,
    RADARR,
    SONARR,
    FILE_NAME,
}
