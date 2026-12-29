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

import anystream.models.AcquisitionId
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.TolerantEnumSerializer
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** Of a torrent or NZB file. Seasons have tens of thousands of parts, each with an address of its own. */
const val MAX_DOWNLOAD_FILE_BYTES = 32 * 1024 * 1024

enum class ClientDownloadState {
    /** The list of files isn't known yet. */
    LOADING_METADATA,
    WAITING_FOR_START,
    QUEUED,
    DOWNLOADING,

    /** Nobody has the data at the moment. */
    STALLED,
    CHECKING,

    /** A Usenet download is compared with its checksums, and repaired when needed. */
    VERIFYING,
    EXTRACTING,
    MOVING,
    PAUSED,
    SEEDING,
    FINISHED,
    FAILED,
    FILES_MISSING,
    UNKNOWN,
    ;

    /** Whether all data is there and nothing changes it anymore. */
    val isComplete: Boolean get() = this == SEEDING || this == FINISHED
}

/** Newer servers can send others. */
internal object ClientDownloadStateSerializer : TolerantEnumSerializer<ClientDownloadState>(ClientDownloadState.entries)

internal object DownloadProtocolSerializer : TolerantEnumSerializer<DownloadProtocol>(DownloadProtocol.entries)

/** Everything that the enabled clients have, also what others have added there. */
@Poko
@Serializable
class ClientDownloadsResponse(
    val clients: List<ClientStatus> = emptyList(),
    val downloads: List<ClientDownloadInfo> = emptyList(),
)

/** Whether a client could be asked. The downloads of one that isn't working are missing. */
@Poko
@Serializable
class ClientStatus(
    val id: DownloadClientId,
    val name: String,
    @Serializable(DownloadClientTypeSerializer::class)
    val type: DownloadClientType?,
    @Serializable(DownloadProtocolSerializer::class)
    val protocol: DownloadProtocol?,
    /** False together with a null [problem] is one that only newer servers know. */
    val isWorking: Boolean,
    @Serializable(ClientDownloadsProblemSerializer::class)
    val problem: ClientDownloadsProblem? = null,
    val canPause: Boolean = true,
    /** Of the downloads that are [ClientDownloadInfo.isOfServer]. Older servers count all of them. */
    val bytesPerSecond: Long = 0,
    val uploadBytesPerSecond: Long = 0,
)

@Poko
@Serializable
class ClientDownloadInfo(
    val clientId: DownloadClientId,
    /** Known to the client only. */
    val id: String,
    val name: String,
    @Serializable(DownloadProtocolSerializer::class)
    val protocol: DownloadProtocol?,
    @Serializable(ClientDownloadStateSerializer::class)
    val state: ClientDownloadState?,
    /** What the server does with it, null when it was added elsewhere. */
    val acquisitionId: AcquisitionId? = null,
    /** Whether the server added it. */
    val isOwn: Boolean = false,
    val category: String? = null,
    val sizeBytes: Long = 0,
    val leftBytes: Long = 0,
    val bytesPerSecond: Long = 0,
    val uploadBytesPerSecond: Long = 0,
    val secondsLeft: Long? = null,
    /** Null for Usenet, like the ratio. */
    val seeders: Int? = null,
    val ratio: Double? = null,
    val seededSeconds: Long? = null,
    val isPrivate: Boolean? = null,
    val addedAt: Instant? = null,
    /** What the client says about a problem. */
    val message: String? = null,
    /** Whether the server lets it be paused or resumed at the moment. */
    val canPause: Boolean = true,
) {
    /** False for what was added to the client elsewhere and isn't used for a title. It doesn't count anywhere. */
    val isOfServer: Boolean get() = isOwn || acquisitionId != null
}

@Poko
@Serializable
class ClientDownloadFile(
    val index: Int,
    val path: String,
    val sizeBytes: Long,
    val leftBytes: Long = 0,
    val isWanted: Boolean = true,
)

@Poko
@Serializable
class ClientDownloadFilesResponse(
    val files: List<ClientDownloadFile> = emptyList(),
)

/**
 * Adds a download without a title. Has either a [link] or a [file].
 *
 * Links can contain the key of a user, so they are never part of an answer or a log.
 */
@Serializable
class AddClientDownloadBody(
    /** A magnet link, or the address of a torrent or NZB file. */
    val link: String? = null,
    /** A torrent or NZB file in Base64. */
    val file: String? = null,
    val fileName: String? = null,
    /** For unpacking a Usenet download. Null when it has none, or in its name. */
    val password: String? = null,
    /**
     * Whether this torrent is seeded, see [DownloadClientSettings.seeds]. Null for what is set for the client. Without a title,
     * nothing is stopped or removed, so it only counts once the download is imported for one.
     */
    val seeds: Boolean? = null,
) {
    override fun toString(): String = "AddClientDownloadBody(fileName=$fileName)"
}

@Poko
@Serializable
class AddClientDownloadResponse(
    /** The client that it's sent to, which happens in the background. */
    val clientId: DownloadClientId,
    val acquisitionId: AcquisitionId,
)
