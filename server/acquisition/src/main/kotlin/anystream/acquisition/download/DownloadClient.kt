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
package anystream.acquisition.download

import anystream.acquisition.provider.DownloadSource
import anystream.acquisition.provider.ReleaseProtocol
import kotlin.time.Instant

/**
 * Downloads torrents or from Usenet.
 *
 * All functions throw a [DownloadClientException] when the client can't be asked or refuses something.
 */
public interface DownloadClient : AutoCloseable {
    /** Never changes, downloads are stored with it. */
    public val id: String
    public val name: String
    public val protocol: ReleaseProtocol
    public val abilities: DownloadClientAbilities

    /** Checks the connection, the login and everything that would make downloads fail later. */
    public suspend fun check(): DownloadClientStatus

    /**
     * Adds a download, and returns its id. Adding the same [DownloadRequest.tag] again must return the existing one,
     * since the server repeats a request without an answer.
     *
     * @throws AlreadyAddedException when it has the download without this tag.
     */
    public suspend fun add(request: DownloadRequest): String

    /** Those that the server added, or all of them. Includes finished and failed ones. */
    public suspend fun list(onlyOwn: Boolean): List<ClientDownload>

    /** Finds downloads by any of these, also when a person moved them to another category. */
    public suspend fun find(
        tag: String? = null,
        ids: Set<String> = emptySet(),
        infoHashes: Set<String> = emptySet(),
    ): List<ClientDownload>

    /**
     * The files of a download as far as they are known, see [DownloadClientAbilities.listsFinalFiles].
     * Empty when the client only knows the [ClientDownload.folder], like for unpacked files.
     */
    public suspend fun findFiles(id: String): List<ClientFile>

    /**
     * Starts what was added with [DownloadRequest.waitsForStart], without the files with these numbers. They are only
     * given when [DownloadClientAbilities.canSkipFiles] is true.
     */
    public suspend fun start(
        id: String,
        skippedFiles: Set<Int> = emptySet(),
    )

    public suspend fun pause(id: String)

    /**
     * Where the category of the server has its finished downloads. Null when the client has no folder for each download, or doesn't
     * lose finished ones.
     */
    public suspend fun findCategoryFolder(): String? = null

    /** Continues after [pause]. */
    public suspend fun resume(id: String)

    /** Tries again what has [failed][ClientDownloadState.FAILED], like when there is enough space now. */
    public suspend fun retry(id: String): Unit = resume(id)

    /** On the disk that it saves to. Null when the client doesn't know it. */
    public suspend fun findFreeBytes(): Long? = null

    /**
     * Which of these downloads from Usenet should be loading right now, so that nothing else is to blame when it doesn't: the
     * client isn't paused, reaches its servers and has none in front of it. Null when it's none of them, or the client doesn't
     * say it.
     */
    public suspend fun findCurrent(ids: Set<String>): String? = null

    /**
     * Stops repairing or unpacking a download, and returns when its files don't change anymore. Does nothing for all others.
     * It can be [failed][ClientDownloadState.FAILED] and somewhere else afterwards.
     */
    public suspend fun stopProcessing(id: String) {
    }

    /**
     * Removes it from the queue and the history. Does nothing when it's already gone.
     *
     * @param withFiles to delete its files as well. Those of a finished or unpacked download can stay when
     * [DownloadClientAbilities.deletesFinishedFiles] is false, and the server deletes them.
     */
    public suspend fun remove(
        id: String,
        withFiles: Boolean,
    )

    /** Ends its connections. Nothing is asked anymore afterwards. */
    override fun close() {
    }
}

/** What the server can ask of a client. It does without the rest. */
public class DownloadClientAbilities {
    /** Whether [DownloadRequest.waitsForStart] works. */
    public var canWaitForStart: Boolean = false
    public var canSkipFiles: Boolean = false

    /** Whether [DownloadRequest.folder] is used, otherwise the client chooses it by the category. */
    public var canChooseFolder: Boolean = false

    /**
     * Whether [DownloadClient.findFiles] already has the final files while it waits for the start, as torrents do.
     * Usenet has archives and random names, so its content can only be checked for sure when it's unpacked.
     */
    public var listsFinalFiles: Boolean = false

    /** Whether finished downloads are still needed by the client, and must be linked or copied instead of moved. */
    public var seeds: Boolean = false

    /** Whether [DownloadClient.remove] can also delete the files of a finished download. */
    public var deletesFinishedFiles: Boolean = false
}

public class DownloadRequest(
    public val source: DownloadSource,
    /**
     * Finds the download again, also after its hash has changed. A client without tags keeps it in the name of the
     * download, where people see it.
     */
    public val tag: String,
    /** Of the release. */
    public val name: String,
) {
    /** In the file system of the client. Null for the folder of the client's settings. */
    public var folder: String? = null

    /** Loads only the list of files, until [DownloadClient.start] is called. */
    public var waitsForStart: Boolean = false

    /**
     * Whether the server removes it once it has been seeded for long enough. Otherwise nobody looks after it, and the
     * limits that are set in the client apply.
     */
    public var isManaged: Boolean = false

    /** For unpacking. Only for Usenet. */
    public var password: String? = null

    override fun toString(): String = "DownloadRequest($tag, $name)"
}

public class ClientDownload(
    public val id: String,
    /** Without the tag of the server. */
    public val name: String,
    public val state: ClientDownloadState,
) {
    public var tags: Set<String> = emptySet()
    public var category: String? = null

    /** Whether it's in the category of the server. */
    public var isOwn: Boolean = false
    public var sizeBytes: Long = 0
    public var leftBytes: Long = 0
    public var bytesPerSecond: Long = 0
    public var secondsLeft: Long? = null
    public var addedAt: Instant? = null

    /** Where its files are, in the file system of the client. Null until it's known. */
    public var folder: String? = null

    /** Where they go once they are complete. Null when it isn't known or the same. */
    public var finalFolder: String? = null

    /** Whether nothing else is in the [folder], so that it can be read to find the files. */
    public var isFolderExclusive: Boolean = false

    /** Why it [failed][ClientDownloadState.FAILED]. */
    public var failure: ClientDownloadFailure? = null

    /** Why nothing happens to it although it isn't paused itself. */
    public var waitsFor: ClientDownloadWaiting? = null

    /** Whether others have to end first. Nobody is asked for its data until then. */
    public var isQueued: Boolean = false

    /** What the client says about its state, like the reason of a failure. */
    public var message: String? = null

    /** In lower case. This and everything below is only for torrents. */
    public var infoHashes: Set<String> = emptySet()
    public var uploadBytesPerSecond: Long = 0
    public var seeders: Int? = null
    public var ratio: Double? = null

    /** Without the time that it was paused. */
    public var seededSeconds: Long? = null

    /** Null until its metadata is known. */
    public var isPrivate: Boolean? = null
}

public enum class ClientDownloadState {
    /** The torrent or the NZB is still being loaded. */
    LOADING_METADATA,
    WAITING_FOR_START,
    QUEUED,
    DOWNLOADING,

    /** Nobody has the data at the moment. */
    STALLED,

    /** Existing data is checked before or after a download. */
    CHECKING,

    /** Compares a Usenet download with its checksums, and repairs it when needed. Also while it waits for that. */
    VERIFYING,

    /** Unpacks its archives. */
    EXTRACTING,

    /** Files are on their way to the final folder, or a script of the client still works on them. */
    MOVING,
    PAUSED,

    /** Complete, and shared with others. */
    SEEDING,

    /** Complete, and the client does nothing with it anymore. */
    FINISHED,
    FAILED,
    FILES_MISSING,
    UNKNOWN,
    ;

    /** Whether all files are at their final place. Nothing may be imported before. */
    public val isComplete: Boolean get() = this == SEEDING || this == FINISHED
}

public enum class ClientDownloadWaiting {
    /** All downloads of the client are paused. */
    CLIENT_PAUSED,

    /** The same, because the client has no space left. */
    DISK_FULL,
}

public enum class ClientDownloadFailure {
    /** Parts are missing and couldn't be repaired. */
    INCOMPLETE,
    NEEDS_PASSWORD,
    UNPACKING_FAILED,

    /** Not the fault of the release, like the next one. Another one would fail as well. */
    DISK_FULL,
    NO_ACCESS,

    /** The client found a kind of file that it's set to stop for, like a program. */
    DANGEROUS_FILE,

    /** Somebody stopped it in the client. */
    ABORTED,
    OTHER,
}

public class ClientFile(
    /** Its place in the list, which doesn't change. */
    public val index: Int,
    /** Below [ClientDownload.folder], with slashes. */
    public val path: String,
    public val sizeBytes: Long,
) {
    public var isWanted: Boolean = true
    public var leftBytes: Long = 0
}

public class DownloadClientStatus(
    public val version: String,
) {
    /** Where it saves, in its own file system. */
    public var folder: String? = null
    public var freeBytes: Long? = null
    public var categories: List<String> = emptyList()

    /** Whether the category of the server is missing and couldn't be created. */
    public var isCategoryMissing: Boolean = false

    /** Whether it removes finished downloads by itself, which can happen before they are imported. */
    public var removesDownloads: Boolean = false

    /** Whether it repairs and unpacks what it downloads. Null for torrents. */
    public var unpacks: Boolean? = null

    /** Whether the whole client is paused. */
    public var isPaused: Boolean = false

    /** Whether it paused itself because of that. */
    public var isDiskFull: Boolean = false

    /** Anything else to show in the settings, like what the client warns about itself. */
    public var warnings: List<String> = emptyList()
}

/** Why a client couldn't be asked, or didn't do something. */
public open class DownloadClientException(
    public val problem: DownloadClientProblem,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** The download belongs to a person or another program. */
public class AlreadyAddedException(
    public val id: String,
) : DownloadClientException(DownloadClientProblem.ALREADY_ADDED, "The download was already added")

public enum class DownloadClientProblem {
    /** The server has no client for the download. Clients never say this themselves. */
    NOT_CONFIGURED,
    UNREACHABLE,

    /** Nothing asks again until the settings change, as clients block an address after a few wrong logins. */
    LOGIN_REFUSED,

    /** The key is only for adding downloads. */
    KEY_TOO_LIMITED,
    VERSION_TOO_OLD,
    UNEXPECTED_ANSWER,
    INVALID_SOURCE,
    ALREADY_ADDED,

    /** The client didn't take it. */
    REFUSED,
    NOT_FOUND,

    /** The files can't be found or deleted by the server, so the download was kept. */
    FILES_NOT_DELETED,

    /** See [DownloadClientAbilities]. */
    NOT_SUPPORTED,
}
