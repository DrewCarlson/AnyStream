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

import anystream.acquisition.provider.ReleaseProtocol
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionWaitingReason
import anystream.models.DownloadClientId
import anystream.models.DownloadProtocol
import anystream.models.api.ClientDownloadFile
import anystream.models.api.ClientDownloadInfo
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.ClientDownloadState as ClientDownloadStateModel

/*
 * The interfaces have their own types, as plugins will use them. These are the same for the database and the API.
 */

fun ReleaseProtocol.toModel(): DownloadProtocol =
    when (this) {
        ReleaseProtocol.TORRENT -> DownloadProtocol.TORRENT
        ReleaseProtocol.USENET -> DownloadProtocol.USENET
    }

fun ClientDownloadState.toModel(): ClientDownloadStateModel =
    when (this) {
        ClientDownloadState.LOADING_METADATA -> ClientDownloadStateModel.LOADING_METADATA
        ClientDownloadState.WAITING_FOR_START -> ClientDownloadStateModel.WAITING_FOR_START
        ClientDownloadState.QUEUED -> ClientDownloadStateModel.QUEUED
        ClientDownloadState.DOWNLOADING -> ClientDownloadStateModel.DOWNLOADING
        ClientDownloadState.STALLED -> ClientDownloadStateModel.STALLED
        ClientDownloadState.CHECKING -> ClientDownloadStateModel.CHECKING
        ClientDownloadState.VERIFYING -> ClientDownloadStateModel.VERIFYING
        ClientDownloadState.EXTRACTING -> ClientDownloadStateModel.EXTRACTING
        ClientDownloadState.MOVING -> ClientDownloadStateModel.MOVING
        ClientDownloadState.PAUSED -> ClientDownloadStateModel.PAUSED
        ClientDownloadState.SEEDING -> ClientDownloadStateModel.SEEDING
        ClientDownloadState.FINISHED -> ClientDownloadStateModel.FINISHED
        ClientDownloadState.FAILED -> ClientDownloadStateModel.FAILED
        ClientDownloadState.FILES_MISSING -> ClientDownloadStateModel.FILES_MISSING
        ClientDownloadState.UNKNOWN -> ClientDownloadStateModel.UNKNOWN
    }

fun DownloadClientProblem.toModel(): ClientDownloadsProblem =
    when (this) {
        DownloadClientProblem.NOT_CONFIGURED -> ClientDownloadsProblem.NOT_CONFIGURED
        DownloadClientProblem.UNREACHABLE -> ClientDownloadsProblem.UNREACHABLE
        DownloadClientProblem.LOGIN_REFUSED -> ClientDownloadsProblem.LOGIN_REFUSED
        DownloadClientProblem.KEY_TOO_LIMITED -> ClientDownloadsProblem.KEY_TOO_LIMITED
        DownloadClientProblem.VERSION_TOO_OLD -> ClientDownloadsProblem.VERSION_TOO_OLD
        DownloadClientProblem.UNEXPECTED_ANSWER -> ClientDownloadsProblem.UNEXPECTED_ANSWER
        DownloadClientProblem.INVALID_SOURCE -> ClientDownloadsProblem.INVALID_SOURCE
        DownloadClientProblem.ALREADY_ADDED -> ClientDownloadsProblem.ALREADY_ADDED
        DownloadClientProblem.REFUSED -> ClientDownloadsProblem.REFUSED
        DownloadClientProblem.NOT_FOUND -> ClientDownloadsProblem.NOT_FOUND
        DownloadClientProblem.FILES_NOT_DELETED -> ClientDownloadsProblem.FILES_NOT_DELETED
        DownloadClientProblem.NOT_SUPPORTED -> ClientDownloadsProblem.NOT_SUPPORTED
    }

/** Null when a person stopped it, which says nothing about the release. */
fun ClientDownloadFailure.toReason(): AcquisitionReason? =
    when (this) {
        ClientDownloadFailure.INCOMPLETE -> AcquisitionReason.INCOMPLETE
        ClientDownloadFailure.NEEDS_PASSWORD -> AcquisitionReason.NEEDS_PASSWORD
        ClientDownloadFailure.UNPACKING_FAILED -> AcquisitionReason.UNPACKING_FAILED
        ClientDownloadFailure.DANGEROUS_FILE -> AcquisitionReason.DANGEROUS_FILE
        ClientDownloadFailure.DISK_FULL -> AcquisitionReason.CLIENT_DISK_FULL
        ClientDownloadFailure.NO_ACCESS -> AcquisitionReason.CLIENT_NO_ACCESS
        ClientDownloadFailure.OTHER -> AcquisitionReason.CLIENT_ERROR
        ClientDownloadFailure.ABORTED -> null
    }

fun ClientDownloadWaiting.toReason(): AcquisitionWaitingReason =
    when (this) {
        ClientDownloadWaiting.CLIENT_PAUSED -> AcquisitionWaitingReason.CLIENT_PAUSED
        ClientDownloadWaiting.DISK_FULL -> AcquisitionWaitingReason.NOT_ENOUGH_SPACE
    }

fun ClientDownload.toModel(
    client: DownloadClient,
    acquisitionId: AcquisitionId? = null,
    canPause: Boolean = true,
): ClientDownloadInfo =
    ClientDownloadInfo(
        clientId = DownloadClientId(client.id),
        id = id,
        name = name,
        protocol = client.protocol.toModel(),
        state = state.toModel(),
        acquisitionId = acquisitionId,
        isOwn = isOwn,
        category = category,
        sizeBytes = sizeBytes,
        leftBytes = leftBytes,
        bytesPerSecond = bytesPerSecond,
        uploadBytesPerSecond = uploadBytesPerSecond,
        secondsLeft = secondsLeft,
        seeders = seeders,
        ratio = ratio,
        seededSeconds = seededSeconds,
        isPrivate = isPrivate,
        addedAt = addedAt,
        message = message,
        canPause = canPause,
    )

fun ClientFile.toModel(): ClientDownloadFile =
    ClientDownloadFile(
        index = index,
        path = path,
        sizeBytes = sizeBytes,
        leftBytes = leftBytes,
        isWanted = isWanted,
    )
