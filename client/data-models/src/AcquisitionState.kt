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

    /** The client was deleted from the settings, and may still have the download. */
    CLIENT_DELETED,
    CLIENT_REFUSED,

    /** The disk that the client saves to is full. */
    CLIENT_DISK_FULL,

    /** The client may not write into its own folder. */
    CLIENT_NO_ACCESS,
    CLIENT_ERROR,
    FOLDER_NOT_FOUND,
    NOT_WRITABLE,

    /** Two copies weren't the same as the downloaded file, so a disk or the memory of the server may be broken. */
    COPY_DIFFERS,

    /** Another file is where the new one should go. */
    FILE_EXISTS,

    /** The client saves it where the library should have its own file, which would be gone when the download is removed. */
    SAVED_IN_LIBRARY,

    /** Nobody has set how files of the library are named. */
    IMPORT_NOT_SET_UP,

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

    /** A disc, or an image of one. */
    DISC_IMAGE,
    NO_VIDEO,

    /** Too short, or too small for its length. */
    SAMPLE,

    /** The video can't be read. */
    BROKEN_FILE,

    /** The video can be read, but has no sound. Silent movies don't have any either. */
    NO_SOUND,

    /** The server couldn't look into the video, which says nothing about it. */
    NOT_CHECKED,

    /** Another file of the download has the same. */
    DUPLICATE,

    /** Bonus material, like a trailer. */
    EXTRA,

    /** The library can't have this kind of file. */
    NOT_SUPPORTED,

    /** Has other episodes than it says. */
    WRONG_CONTENT,

    /** The measured quality isn't what the name says, and isn't wanted. */
    WRONG_QUALITY,
    WRONG_LANGUAGE,

    /** A person decided it. */
    BY_USER,

    /** Another program had blocked it. */
    BLOCKED_BEFORE,

    /** Another program takes care of the title by now. */
    MANAGED_ELSEWHERE,

    /** Somebody has deleted the file that it should replace. */
    FILE_DELETED,

    /** A backup of the server was restored before the download was in the client, a person decides whether it's still wanted. */
    BACKUP_RESTORED,

    /** Only for files: they are of an episode that the server left out on purpose. */
    NOT_NEEDED,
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
            DISC_IMAGE,
            NO_VIDEO,
            SAMPLE,
            BROKEN_FILE,
            WRONG_CONTENT,
            WRONG_QUALITY,
            WRONG_LANGUAGE,
            -> true

            FILES_UNCLEAR,
            REMOVED_IN_CLIENT,
            CLIENT_DELETED,
            CLIENT_REFUSED,
            CLIENT_DISK_FULL,
            CLIENT_NO_ACCESS,
            CLIENT_ERROR,
            FOLDER_NOT_FOUND,
            NOT_WRITABLE,
            COPY_DIFFERS,
            FILE_EXISTS,
            SAVED_IN_LIBRARY,
            IMPORT_NOT_SET_UP,
            NO_SOUND,
            NOT_CHECKED,
            DUPLICATE,
            EXTRA,
            NOT_SUPPORTED,
            BY_USER,
            BLOCKED_BEFORE,
            MANAGED_ELSEWHERE,
            FILE_DELETED,
            BACKUP_RESTORED,
            NOT_NEEDED,
            -> false
        }
}

/** What a download waits for, it goes on by itself. */
enum class AcquisitionWaitingReason {
    CLIENT_UNREACHABLE,

    /** A person or the client itself has paused all of its downloads. */
    CLIENT_PAUSED,
    LIBRARY_DISCONNECTED,
    NOT_ENOUGH_SPACE,

    /** Somebody plays the file that is replaced. */
    FILE_IN_USE,

    /** Enough others are loading. */
    TOO_MANY_DOWNLOADS,
}

enum class AcquisitionStart {
    FEED,
    PLANNED_SEARCH,

    /** A person chose it for a title, or against the advice of the server. */
    USER,

    /** A person chose it from a search and nothing spoke against it, so the server judges its files itself. */
    SEARCH_RESULT,

    /** The server chose it, because the one before failed. */
    NEXT_RELEASE,

    /** A person downloaded it without a title. */
    UNLINKED,

    /** Was in the client before, and a person assigned it to a title. */
    ASSIGNED,

    /** Came over from another program. */
    TAKEN_OVER,

    /** The server found it for a request. */
    REQUEST,
}

/** Why a finished or failed download stays in the client. */
enum class AcquisitionKeptReason {
    /** It's from a private tracker, or nobody knows, and those are still seeded. */
    PRIVATE_TRACKER,

    /** The library doesn't have everything that was downloaded. */
    PARTLY_IMPORTED,

    /** Its file isn't in the library anymore, or has changed. */
    LIBRARY_FILE_MISSING,

    /** Finished downloads are never removed. */
    REMOVAL_TURNED_OFF,

    /** A file in the library is one of its files, or could be. */
    USED_BY_LIBRARY,

    /** Its files were there before the server started it, or could have been. */
    FILES_WERE_THERE,

    /** A person downloaded it without a title and only chose one later. */
    ADDED_BY_PERSON,

    /** The server gave up waiting for it, and it finished before it was removed. */
    FINISHED_AFTER_ALL,
}

/** What comes after a release that was bad or has no sources. */
enum class OtherReleaseState {
    /** The server is going to try another one. */
    SEARCHING,

    /** None of the others can be used, or too many were tried. A person has to choose one. */
    NOT_FOUND,
}

/** What an import does with a file on another disk. */
enum class CopyStep {
    COPYING,

    /** Reads the copy and the downloaded file again. */
    COMPARING,
}

/** What still has to be removed from the client. */
enum class AcquisitionRemoval {
    KEEP_FILES,
    WITH_FILES,

    /** Nobody asked for it, the release failed. Whether something needs the files is checked right before. */
    WITH_REFUSED_FILES,
}

enum class AcquisitionItemState {
    WANTED,
    IMPORTED,

    /** The download doesn't have it. */
    NOT_INCLUDED,

    /** There is a file that is as good. */
    SKIPPED,
}

enum class AcquisitionFileKind {
    VIDEO,
    SUBTITLE,
    OTHER,
}

enum class FileTransfer {
    /** The download and the library share the file. */
    LINK,
    COPY,

    /** The download doesn't keep the file, like all of Usenet. */
    MOVE,

    /** Nothing, as the downloaded file was at its place already. */
    NONE,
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

    /** A file stays next to the new one, as it wasn't the one anymore that the download should have replaced. */
    KEPT,
    FAILED,
    REMOVED,
    RESTORED,
    FILE_DELETED,
}

/** How the server knows from which release a file is. */
enum class ReleaseOrigin {
    IMPORTED,

    /** The file of a download was in the library already, so somebody else has put it there. */
    PRESENT,
    RADARR,
    SONARR,
    FILE_NAME,
}
