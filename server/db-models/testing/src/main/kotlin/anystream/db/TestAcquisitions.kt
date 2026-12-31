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
package anystream.db

import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionFileRow
import anystream.models.AcquisitionId
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AvailabilityBasis
import anystream.models.ChosenBy
import anystream.models.DownloadProtocol
import anystream.models.ImportFolder
import anystream.models.ImportProgram
import anystream.models.ImportSourceId
import anystream.models.ImportSourceRow
import anystream.models.ImportStep
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.RecycledFileId
import anystream.models.RecycledFileRow
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseSearchId
import anystream.models.ReleaseSearchResultRow
import anystream.models.ReleaseSearchRow
import anystream.models.RequestState
import anystream.models.StoredSearchPurpose
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

val ACQUISITION_TIME = Instant.parse("2026-12-27T10:00:00Z")

/** One of the included profiles. */
val TEST_PROFILE = QualityProfileId("000000000000000000000001")

/** Change the rest with `copy`. */
fun createAcquisition(
    id: String,
    metadataId: MetadataId? = null,
    libraryId: LibraryId? = null,
    state: AcquisitionState = AcquisitionState.SENDING,
    infoHash: String? = null,
): AcquisitionRow =
    AcquisitionRow(
        id = AcquisitionId(id),
        protocol = DownloadProtocol.TORRENT,
        infoHash = infoHash,
        isBorrowed = false,
        libraryId = libraryId,
        metadataId = metadataId,
        title = metadataId?.value,
        state = state,
        isSuperseded = false,
        sendCount = 0,
        startedBy = if (metadataId == null) AcquisitionStart.UNLINKED else AcquisitionStart.USER,
        keepsOthers = false,
        releaseTitle = "$id.2024.1080p.WEB-DL.x264-GROUP",
        idleSeconds = 0,
        needsBothGoals = false,
        isStopped = false,
        createdAt = ACQUISITION_TIME,
        chosenBy = ChosenBy.PERSON,
    )

fun createAcquisitionFile(
    acquisitionId: AcquisitionId,
    index: Int = 0,
    metadataIds: List<MetadataId> = emptyList(),
    step: ImportStep = ImportStep.PLANNED,
    targetPath: String? = null,
): AcquisitionFileRow =
    AcquisitionFileRow(
        acquisitionId = acquisitionId,
        fileIndex = index,
        kind = AcquisitionFileKind.VIDEO,
        sourcePath = "release/$index.mkv",
        sizeBytes = 1_000,
        metadataIds = metadataIds,
        isAssigned = false,
        targetPath = targetPath,
        step = step,
    )

fun createWantedTitle(metadataId: MetadataId): WantedTitleRow =
    WantedTitleRow(metadataId = metadataId, addedAt = ACQUISITION_TIME, replacesOwnFiles = false)

/** @param index later ones are newer. */
fun createWantedVersion(
    metadataId: MetadataId,
    libraryId: LibraryId,
    index: Int = 1,
): WantedVersionRow =
    WantedVersionRow(
        id = WantedVersionId("$metadataId-version$index"),
        metadataId = metadataId,
        libraryId = libraryId,
        qualityProfileId = TEST_PROFILE,
        createdAt = ACQUISITION_TIME + index.minutes,
        isMonitored = true,
        monitoredAt = ACQUISITION_TIME,
    )

/** The movie of the [version], without a file and available since [ACQUISITION_TIME]. */
fun createWantedItem(version: WantedVersionRow): WantedItemRow =
    WantedItemRow(
        versionId = version.id,
        metadataId = version.metadataId,
        availableAt = ACQUISITION_TIME,
        availabilityBasis = AvailabilityBasis.HOME_RELEASE,
        fileState = WantedFileState.NONE,
        keepsFile = false,
        isMonitored = true,
    )

/** Of a show. */
fun createEpisodeItem(
    version: WantedVersionRow,
    episodeId: MetadataId,
): WantedItemRow = createWantedItem(version).copy(metadataId = episodeId, availabilityBasis = AvailabilityBasis.AIR_DATE)

fun createImportSource(program: ImportProgram = ImportProgram.RADARR): ImportSourceRow =
    ImportSourceRow(
        id = ImportSourceId("source-$program"),
        program = program,
        name = program.label,
        address = "http://$program.test".lowercase(),
        folders = listOf(ImportFolder("/movies", "/media/movies")),
        createdAt = ACQUISITION_TIME,
    )

fun createRecycledFile(
    id: String,
    libraryId: LibraryId,
    metadataId: MetadataId,
): RecycledFileRow =
    RecycledFileRow(
        id = RecycledFileId(id),
        libraryId = libraryId,
        path = "/media/.anystream-bin/$id.mkv",
        originalPath = "/media/$id.mkv",
        rootMetadataId = metadataId,
        metadataIds = listOf(metadataId),
        title = metadataId.value,
        sizeBytes = 1_000,
        plannedAt = ACQUISITION_TIME,
    )

/** For the title of the [version], which has to be stored. */
fun createReleaseSearch(
    id: ReleaseSearchId,
    version: WantedVersionRow,
): ReleaseSearchRow =
    ReleaseSearchRow(
        id = id,
        metadataId = version.metadataId,
        libraryId = version.libraryId,
        versionId = version.id,
        itemIds = listOf(version.metadataId),
        keepsOthers = false,
        searchedAt = ACQUISITION_TIME,
        purpose = StoredSearchPurpose.USED,
        chosenBy = ChosenBy.PERSON,
    )

/** Has the hash and the key of its [position]. */
fun createReleaseSearchResult(
    searchId: ReleaseSearchId,
    position: Int,
): ReleaseSearchResultRow =
    ReleaseSearchResultRow(
        searchId = searchId,
        position = position,
        providerId = ReleaseProviderId("site"),
        protocol = DownloadProtocol.TORRENT,
        releaseKey = "$position",
        releaseTitle = "Movie.2024.1080p.WEB-DL.x264-GROUP$position",
        infoHash = position.toString(16).padStart(40, '0'),
    )

/** Of the [userId] for a movie, that somebody has to decide about. Change the rest with `copy`. */
fun createMediaRequest(
    userId: UserId,
    remoteId: String = "tmdb:movie:1",
): MediaRequestRow =
    MediaRequestRow(
        userId = userId,
        remoteId = remoteId,
        mediaKind = MediaKind.MOVIE,
        title = remoteId,
        episodeOrder = "",
        state = RequestState.OPEN,
        needsApproval = true,
        createdAt = ACQUISITION_TIME,
    )
