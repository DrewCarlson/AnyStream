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

import anystream.models.DirectoryId
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.FileTransfer
import anystream.models.LibraryId
import anystream.models.TolerantEnumSerializer
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

const val DOWNLOAD_CLIENT_NAME_LENGTH_MAX = 64
const val DOWNLOAD_CLIENT_CATEGORY_DEFAULT = "anystream"

internal object DownloadClientTypeSerializer : TolerantEnumSerializer<DownloadClientType>(DownloadClientType.entries)

/** A folder of the client, and where the server finds it. */
@Poko
@Serializable
class PathMapping(
    val client: String,
    val server: String,
)

/** What can be changed for a client. Answers don't have its password or API key, see [DownloadClientInfo.hasSecret]. */
@Poko
@Serializable
class DownloadClientSettings(
    /** Null for types that only newer servers know. */
    @Serializable(DownloadClientTypeSerializer::class)
    val type: DownloadClientType?,
    val name: String,
    /** Only one is on for each protocol, turning one on turns off the other. */
    val isEnabled: Boolean = true,
    val url: String,
    /** Null to sign in with an API key. */
    val username: String? = null,
    /** What the server adds gets this category. */
    val category: String = DOWNLOAD_CLIENT_CATEGORY_DEFAULT,
    /** Where to save, in the file system of the client. Null for the folder of the category. */
    val folder: String? = null,
    val pathMappings: List<PathMapping> = emptyList(),
    /** For torrents without a goal of their own. Reaching one of the two is enough. */
    val ratioGoal: Double? = null,
    val seedMinutesGoal: Int? = null,
    /**
     * Whether torrents are shared after the download. Otherwise they are stopped, and removed with their files once everything is
     * in the library.
     */
    val seeds: Boolean = true,
    /** Whether that doesn't apply to private trackers, whose torrents are seeded then. */
    val seedsPrivate: Boolean = true,
    /** How long a magnet link may take to get its list of files. See [metadataLimitSeconds], also for the other limits. */
    val metadataLimitMinutes: Int = 30,
    /**
     * How long a torrent may stay without any progress. For Usenet, whose downloads start at once when it's their turn, how long
     * verifying and extracting may.
     */
    val startLimitMinutes: Int = 6 * 60,
    /** The same for a torrent that had some, and for all downloads from Usenet. */
    val stalledLimitMinutes: Int = 24 * 60,
    /** Whether finished downloads are removed from the client. */
    val removesFinished: Boolean = true,
    /** The exact limit. Null from older servers and clients, which only know the one in minutes that it's rounded up to. */
    val metadataLimitSeconds: Int? = null,
    val startLimitSeconds: Int? = null,
    val stalledLimitSeconds: Int? = null,
) {
    val metadataLimit: Duration get() = limitOf(metadataLimitMinutes, metadataLimitSeconds)
    val startLimit: Duration get() = limitOf(startLimitMinutes, startLimitSeconds)
    val stalledLimit: Duration get() = limitOf(stalledLimitMinutes, stalledLimitSeconds)
}

private fun limitOf(
    minutes: Int,
    seconds: Int?,
): Duration = seconds?.seconds ?: minutes.minutes

/** The shortest time that a client can be set to wait for something. */
val DOWNLOAD_CLIENT_LIMIT_MIN = 30.seconds

const val DOWNLOAD_CLIENT_METADATA_LIMIT = "limit.metadata"
const val DOWNLOAD_CLIENT_START_LIMIT = "limit.start"
const val DOWNLOAD_CLIENT_STALLED_LIMIT = "limit.stalled"

/** The limits that a client of the [type] has. */
@Poko
@Serializable
class DownloadClientLimits(
    /** Null for types that only newer servers know. */
    @Serializable(DownloadClientTypeSerializer::class)
    val type: DownloadClientType?,
    val fields: List<SettingField>,
)

private val LIMIT_MAX = 30.days
private val LIMIT_PRESETS =
    listOf(30.seconds, 1.minutes, 5.minutes, 15.minutes, 30.minutes, 1.hours, 6.hours, 12.hours, 1.days, 3.days, 7.days)

fun limitsOf(type: DownloadClientType): DownloadClientLimits =
    DownloadClientLimits(
        type,
        when (type) {
            DownloadClientType.QBITTORRENT -> listOf(
                limitField(DOWNLOAD_CLIENT_METADATA_LIMIT, "Wait for file details"),
                limitField(DOWNLOAD_CLIENT_START_LIMIT, "Wait for the start"),
                limitField(DOWNLOAD_CLIENT_STALLED_LIMIT, "Wait without progress", "Another release is tried after this time."),
            )

            DownloadClientType.SABNZBD -> listOf(
                limitField(DOWNLOAD_CLIENT_STALLED_LIMIT, "Wait without progress while downloading"),
                limitField(
                    DOWNLOAD_CLIENT_START_LIMIT,
                    "Wait without progress while extracting",
                    "Also applies to verifying and repairing. Another release is tried after this time.",
                ),
            )
        },
    )

private fun limitField(
    id: String,
    title: String,
    help: String? = null,
) = SettingField(
    id = id,
    type = SettingFieldType.DURATION,
    title = title,
    help = help,
    min = "${DOWNLOAD_CLIENT_LIMIT_MIN.inWholeSeconds}",
    max = "${LIMIT_MAX.inWholeSeconds}",
    presets = LIMIT_PRESETS.map { "${it.inWholeSeconds}" },
    units = listOf(SettingUnit.SECONDS.name, SettingUnit.MINUTES.name, SettingUnit.HOURS.name, SettingUnit.DAYS.name),
)

/** For those who don't know seconds, see [DownloadClientSettings.metadataLimitSeconds]. */
fun Duration.roundUpToMinutes(): Int = ceil(this / 1.minutes).toInt()

@Poko
@Serializable
class DownloadClientInfo(
    val id: DownloadClientId,
    val settings: DownloadClientSettings,
    /** Whether a password or API key is stored. */
    val hasSecret: Boolean = false,
    /** Whether the stored one can't be read, like after restoring a backup on another server. */
    val needsSecret: Boolean = false,
)

@Poko
@Serializable
class DownloadClientsResponse(
    val clients: List<DownloadClientInfo> = emptyList(),
    /** Of each type. Empty from older servers, whose clients for Usenet have none. */
    val limits: List<DownloadClientLimits> = emptyList(),
)

/** Creates, replaces or checks a client. */
@Serializable
class DownloadClientBody(
    val settings: DownloadClientSettings,
    /**
     * The password or API key. Null keeps the present one, which only works for the same type and server. An empty one
     * removes it.
     */
    val secret: String? = null,
    /** To check changes with the stored secret of this client. */
    val id: DownloadClientId? = null,
) {
    override fun toString(): String = "DownloadClientBody(id=$id, settings=$settings)"
}

/** Why a client couldn't be asked, or didn't do something. */
enum class ClientDownloadsProblem {
    /** There is no client for the download, or it's turned off. */
    NOT_CONFIGURED,
    UNREACHABLE,

    /** The login is wrong, or the client blocks the server after too many attempts. */
    LOGIN_REFUSED,

    /** The key is only for adding downloads. */
    KEY_TOO_LIMITED,
    VERSION_TOO_OLD,

    /** Something else has that address. */
    UNEXPECTED_ANSWER,

    /** Neither a magnet link, nor a torrent or NZB file. */
    INVALID_SOURCE,

    /** The server couldn't load the address of a torrent or NZB file, or isn't allowed to. */
    NOT_LOADED,
    FILE_TOO_LARGE,
    ALREADY_ADDED,

    /** The client didn't take it. */
    REFUSED,
    NOT_FOUND,

    /** The server can't find or delete the files, so the download was kept. */
    FILES_NOT_DELETED,

    /** Another torrent needs the files that should be deleted. */
    FILES_SHARED,

    /** The server can't see whether another torrent needs them. */
    FILES_MAYBE_SHARED,

    /** The client can't do it at all. */
    NOT_SUPPORTED,
}

internal object ClientDownloadsProblemSerializer : TolerantEnumSerializer<ClientDownloadsProblem>(ClientDownloadsProblem.entries)

/** The answer of all requests for clients and their downloads that failed. */
@Poko
@Serializable
class ClientDownloadsError(
    @Serializable(ClientDownloadsProblemSerializer::class)
    val problem: ClientDownloadsProblem?,
)

enum class DownloadClientWarningKind {
    /** The client removes downloads by itself, maybe before they are imported. */
    REMOVES_DOWNLOADS,
    CATEGORY_MISSING,

    /** Has a [DownloadClientWarning.path] of the client. */
    FOLDER_NOT_FOUND,
    FOLDER_NOT_READABLE,

    /** The download folder is in a library folder, or the other way round. */
    FOLDER_IN_LIBRARY,

    /** Files have to be copied, so they need space twice. */
    CANNOT_LINK,
    LOW_SPACE,

    /** The client doesn't repair and unpack what it has downloaded. */
    NOT_UNPACKING,
    PAUSED,

    /** Something that the client says, in [DownloadClientWarning.message]. */
    MESSAGE,
}

internal object DownloadClientWarningKindSerializer :
    TolerantEnumSerializer<DownloadClientWarningKind>(DownloadClientWarningKind.entries)

@Poko
@Serializable
class DownloadClientWarning(
    /** Null for warnings that only newer servers know. */
    @Serializable(DownloadClientWarningKindSerializer::class)
    val kind: DownloadClientWarningKind?,
    val path: String? = null,
    val message: String? = null,
)

/** The result of a test with one folder of a library. */
@Poko
@Serializable
class LibraryFolderCheck(
    val libraryId: LibraryId,
    val directoryId: DirectoryId,
    val path: String,
    /** Null when it isn't known yet, like before the first download. */
    val transfer: FileTransfer? = null,
    /** Why files can't be linked. */
    val problem: String? = null,
)

/** What a client answered. Nothing else is known when it isn't working. */
@Poko
@Serializable
class DownloadClientCheck(
    /** False together with a null [problem] is one that only newer servers know. */
    val isWorking: Boolean,
    @Serializable(ClientDownloadsProblemSerializer::class)
    val problem: ClientDownloadsProblem? = null,
    val version: String? = null,
    /** Where it saves, in the file system of the client. */
    val folder: String? = null,
    /** The same for the server, null when it can't find it. */
    val serverFolder: String? = null,
    val freeBytes: Long? = null,
    val categories: List<String> = emptyList(),
    val warnings: List<DownloadClientWarning> = emptyList(),
    val libraryFolders: List<LibraryFolderCheck> = emptyList(),
)
