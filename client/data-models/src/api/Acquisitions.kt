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

import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.ChosenBy
import anystream.models.ChosenBySerializer
import anystream.models.CopyStep
import anystream.models.DownloadClientId
import anystream.models.DownloadProtocol
import anystream.models.FileTransfer
import anystream.models.ImportStep
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.OtherReleaseState
import anystream.models.ProviderProblem
import anystream.models.ProviderProblemSerializer
import anystream.models.RecycledFileId
import anystream.models.Refusal
import anystream.models.TolerantEnumSerializer
import anystream.models.WantedVersionId
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

internal object AcquisitionStateSerializer : TolerantEnumSerializer<AcquisitionState>(AcquisitionState.entries)

internal object AcquisitionReasonSerializer : TolerantEnumSerializer<AcquisitionReason>(AcquisitionReason.entries)

internal object AcquisitionWaitingReasonSerializer : TolerantEnumSerializer<AcquisitionWaitingReason>(AcquisitionWaitingReason.entries)

internal object AcquisitionStartSerializer : TolerantEnumSerializer<AcquisitionStart>(AcquisitionStart.entries)

internal object AcquisitionItemStateSerializer : TolerantEnumSerializer<AcquisitionItemState>(AcquisitionItemState.entries)

internal object AcquisitionFileKindSerializer : TolerantEnumSerializer<AcquisitionFileKind>(AcquisitionFileKind.entries)

internal object AcquisitionEventKindSerializer : TolerantEnumSerializer<AcquisitionEventKind>(AcquisitionEventKind.entries)

internal object OtherReleaseStateSerializer : TolerantEnumSerializer<OtherReleaseState>(OtherReleaseState.entries)

internal object AcquisitionKeptReasonSerializer : TolerantEnumSerializer<AcquisitionKeptReason>(AcquisitionKeptReason.entries)

internal object CopyStepSerializer : TolerantEnumSerializer<CopyStep>(CopyStep.entries)

internal object ImportStepSerializer : TolerantEnumSerializer<ImportStep>(ImportStep.entries)

internal object FileTransferSerializer : TolerantEnumSerializer<FileTransfer>(FileTransfer.entries)

/** The one thing that solves the problem of a download that needs attention. Removing it is always possible as well. */
enum class AcquisitionAction {
    /** Choose the movie or the episodes of its files. */
    ASSIGN_FILES,

    /** Do the last step again, for example after a folder was made writable. */
    TRY_AGAIN,

    /** Set how files of the library are named. It goes on by itself then. */
    SET_UP_IMPORT,

    /** Move the file that is in the way into the recycle bin. */
    REPLACE_FILE,
    REMOVE,
}

internal object AcquisitionActionSerializer : TolerantEnumSerializer<AcquisitionAction>(AcquisitionAction.entries)

/** An episode that a download is for, or that one of its files can be assigned to. */
@Poko
@Serializable
class AcquisitionEpisode(
    val metadataId: MetadataId,
    val season: Int,
    val number: Int,
    val title: String? = null,
    /** Null for those that the download isn't for, and when only newer versions know it. */
    @Serializable(AcquisitionItemStateSerializer::class)
    val state: AcquisitionItemState? = null,
)

/** A download that the server takes care of. */
@Poko
@Serializable
class AcquisitionInfo(
    val id: AcquisitionId,
    @Serializable(DownloadProtocolSerializer::class)
    val protocol: DownloadProtocol?,
    /** The movie or the show. Null without a title, such a download is only listed and never imported. */
    val metadataId: MetadataId? = null,
    val title: String? = null,
    /** In the order of the show, empty for movies. */
    val episodes: List<AcquisitionEpisode> = emptyList(),
    val libraryId: LibraryId? = null,
    val libraryName: String? = null,
    /** The wanted version that it's for, which can have been removed since. */
    val versionId: WantedVersionId? = null,
    /** Only when the title is wanted in several versions. */
    val versionLabel: String? = null,
    @Serializable(AcquisitionStateSerializer::class)
    val state: AcquisitionState?,
    /** What the client is doing. */
    @Serializable(ClientDownloadStateSerializer::class)
    val clientState: ClientDownloadState? = null,
    @Serializable(AcquisitionReasonSerializer::class)
    val reason: AcquisitionReason? = null,
    /** Belongs to the reason, like the name of a file. */
    val reasonDetail: String? = null,
    /** Set when it needs attention. */
    @Serializable(AcquisitionActionSerializer::class)
    val action: AcquisitionAction? = null,
    /** It goes on by itself. */
    @Serializable(AcquisitionWaitingReasonSerializer::class)
    val waiting: AcquisitionWaitingReason? = null,
    val waitingAt: Instant? = null,
    /** Why the release was blocked before. Only part of the answer to adding it. */
    @Serializable(AcquisitionReasonSerializer::class)
    val blockedReason: AcquisitionReason? = null,
    val releaseTitle: String,
    /** Like `1080p WEB-DL`, null when the name of the release doesn't have it. */
    val quality: String? = null,
    val providerName: String? = null,
    /** Null when the client was removed from the settings. */
    val clientId: DownloadClientId? = null,
    val clientName: String? = null,
    val sizeBytes: Long? = null,
    val leftBytes: Long? = null,
    val bytesPerSecond: Long = 0,
    val uploadBytesPerSecond: Long = 0,
    val secondsLeft: Long? = null,
    val seeders: Int? = null,
    val ratio: Double? = null,
    val seededSeconds: Long? = null,
    /** Null when it's kept until somebody removes it. */
    val ratioGoal: Double? = null,
    val seedMinutesGoal: Int? = null,
    val isPrivate: Boolean? = null,
    /** False when it's stopped after the download, and removed from the client once everything is in the library. */
    val seeds: Boolean = true,
    /** Why it's still there although it shouldn't be seeded. */
    @Serializable(AcquisitionKeptReasonSerializer::class)
    val keptReason: AcquisitionKeptReason? = null,
    /** Set when this one can't be used and there is no other yet. */
    @Serializable(OtherReleaseStateSerializer::class)
    val otherRelease: OtherReleaseState? = null,
    /** Set while the import copies files to another disk. */
    @Serializable(CopyStepSerializer::class)
    val copyStep: CopyStep? = null,
    /** From 0 to 1, of copying and comparing all files. */
    val copyProgress: Float? = null,
    /** Whether it was in the client before, where it's never changed or removed. */
    val isBorrowed: Boolean = false,
    /** Whether it has no sources and is only kept for its site. */
    val isSuperseded: Boolean = false,
    @Serializable(AcquisitionStartSerializer::class)
    val startedBy: AcquisitionStart? = null,
    @Serializable(ChosenBySerializer::class)
    val chosenBy: ChosenBy? = null,
    /** The download that failed or has no sources, and that this one is tried instead of. */
    val previousId: AcquisitionId? = null,
    val canPause: Boolean = false,
    val createdAt: Instant,
    val completedAt: Instant? = null,
    val importedAt: Instant? = null,
    val finishedAt: Instant? = null,
) {
    /** From 0 to 1, null when the size isn't known yet. */
    val progress: Float?
        get() {
            val size = sizeBytes?.takeIf { it > 0 } ?: return null
            return leftBytes?.let { ((size - it).toFloat() / size).coerceIn(0f, 1f) }
        }
}

@Poko
@Serializable
class AcquisitionsResponse(
    /** The newest first. */
    val acquisitions: List<AcquisitionInfo> = emptyList(),
    /** Whether the clients could be asked. */
    val clients: List<ClientStatus> = emptyList(),
)

@Poko
@Serializable
class AcquisitionFile(
    val index: Int,
    val path: String,
    val sizeBytes: Long,
    @Serializable(AcquisitionFileKindSerializer::class)
    val kind: AcquisitionFileKind?,
    /** The movie or the episodes in it, empty when it isn't imported. */
    val metadataIds: List<MetadataId> = emptyList(),
    /** Whether somebody chose them. */
    val isAssigned: Boolean = false,
    /** Below the folder of the library, null until it's planned. */
    val target: String? = null,
    @Serializable(FileTransferSerializer::class)
    val transfer: FileTransfer? = null,
    @Serializable(ImportStepSerializer::class)
    val step: ImportStep? = null,
    @Serializable(AcquisitionReasonSerializer::class)
    val problem: AcquisitionReason? = null,
    val problemDetail: String? = null,
    /** Whether the assignment can still be changed. */
    val canAssign: Boolean = false,
)

@Poko
@Serializable
class AcquisitionFilesResponse(
    val files: List<AcquisitionFile> = emptyList(),
    /** What files can be assigned to, all episodes of the show. Empty for movies. */
    val episodes: List<AcquisitionEpisode> = emptyList(),
)

@Poko
@Serializable
class AcquisitionDetails(
    val acquisition: AcquisitionInfo,
    val files: List<AcquisitionFile> = emptyList(),
    /** The newest first. */
    val events: List<AcquisitionEvent> = emptyList(),
)

/** What a download is for. */
@Poko
@Serializable
class AcquisitionTarget(
    /** A movie, show, season or episode of the server, see [AddWantedBody] for others. */
    val metadataId: MetadataId,
    /** Only these episodes, empty for all of [metadataId]. */
    val episodeIds: Set<MetadataId> = emptySet(),
    /** Null for the one that the title is in, or the only one for its kind. */
    val libraryId: LibraryId? = null,
    /** Null for the only one, or the first of the library. */
    val versionId: WantedVersionId? = null,
    /** Whether present files stay next to the new one. */
    val keepsOthers: Boolean = false,
)

/**
 * Adds a download for a title. Has either a [link] or a [file].
 *
 * Links can contain the key of a user, so they are never part of an answer or a log.
 */
@Serializable
class AddAcquisitionBody(
    val target: AcquisitionTarget,
    /** A magnet link, or the address of a torrent or NZB file. */
    val link: String? = null,
    /** A torrent or NZB file in Base64. */
    val file: String? = null,
    val fileName: String? = null,
    /** For unpacking a Usenet download. Null when it has none, or in its name. */
    val password: String? = null,
    /** Whether this torrent is seeded, see [DownloadClientSettings.seeds]. Null for what is set for the client. */
    val seeds: Boolean? = null,
    /** See [ImportDownloadBody.replacedFiles]. */
    val replacedFiles: List<PresentFileInfo> = emptyList(),
) {
    override fun toString(): String = "AddAcquisitionBody(target=$target, fileName=$fileName)"
}

/** Puts a download that is in a client already into a library. Older clients only send the [target]. */
@Poko
@Serializable
class ImportDownloadBody(
    val target: AcquisitionTarget,
    /** Those of [PresentFilesResponse] that the person has agreed to replace. All others stay. */
    val replacedFiles: List<PresentFileInfo> = emptyList(),
)

/** Asks which files a download could replace. */
@Poko
@Serializable
class PresentFilesBody(
    val target: AcquisitionTarget,
    /** The name of the release or its file, which can say that it only has some of the episodes. */
    val releaseTitle: String? = null,
)

@Poko
@Serializable
class PresentFilesResponse(
    val files: List<PresentFileInfo> = emptyList(),
)

/** A file of the library that has the place of a downloaded one. */
@Poko
@Serializable
class FileInTheWay(
    /** See [AcquisitionFile.index]. */
    val index: Int,
    /** Of the present file, without its folder. */
    val name: String,
    val sizeBytes: Long,
    /** In milliseconds since 1970. */
    val modifiedAt: Long,
    /** Those that it has and the download doesn't bring, so they would be gone. */
    val lostEpisodes: List<AcquisitionEpisode> = emptyList(),
    /** The name of the version that it belongs to, like "1080p". Null when that's the one of the download, or when nobody knows. */
    val otherVersion: String? = null,
)

/** Both the question and the answer: only files that are still the same are replaced. */
@Poko
@Serializable
class FilesInTheWay(
    val files: List<FileInTheWay> = emptyList(),
)

/** Which episodes the files are, or that a movie is one of them. Files that aren't listed keep what they have. */
@Poko
@Serializable
class AssignFilesBody(
    val files: List<FileAssignment>,
)

@Poko
@Serializable
class FileAssignment(
    val index: Int,
    /** Empty to leave the file out. */
    val metadataIds: List<MetadataId>,
)

/** A library that downloads can be imported into. */
@Poko
@Serializable
class DownloadLibrary(
    val id: LibraryId,
    val name: String,
    val mediaKind: MediaKind,
    /** False as long as nobody has set how its files are named. Downloads wait for that before their import. */
    val isSetUp: Boolean,
)

@Poko
@Serializable
class DownloadLibrariesResponse(
    val libraries: List<DownloadLibrary> = emptyList(),
)

/** What happened to a title. */
@Poko
@Serializable
class AcquisitionEvent(
    val id: Int,
    val happenedAt: Instant,
    @Serializable(AcquisitionEventKindSerializer::class)
    val kind: AcquisitionEventKind?,
    /** The download may be gone. */
    val acquisitionId: AcquisitionId? = null,
    /** How it was found, only when it was started. */
    @Serializable(AcquisitionStartSerializer::class)
    val startedBy: AcquisitionStart? = null,
    /** The movie or the show. */
    val metadataId: MetadataId? = null,
    val title: String? = null,
    /** When it's about one episode. */
    val season: Int? = null,
    val episode: Int? = null,
    /** How many movies or episodes it's about. */
    val itemCount: Int? = null,
    val releaseTitle: String? = null,
    val quality: String? = null,
    val providerName: String? = null,
    @Serializable(AcquisitionReasonSerializer::class)
    val reason: AcquisitionReason? = null,
    val reasonDetail: String? = null,
    /** Who did it, null for the server. */
    val userName: String? = null,
    /** Set as long as the replaced file can be restored. */
    val recycledFileId: RecycledFileId? = null,
)

@Poko
@Serializable
class AcquisitionHistoryResponse(
    /** The newest first. */
    val events: List<AcquisitionEvent> = emptyList(),
    /** For the next page, null on the last one. */
    val nextCursor: String? = null,
)

/** A replaced file. */
@Poko
@Serializable
class RecycledFileInfo(
    val id: RecycledFileId,
    val libraryId: LibraryId,
    /** The movie or the show. */
    val metadataId: MetadataId? = null,
    val title: String,
    val fileName: String,
    val sizeBytes: Long,
    val quality: String? = null,
    val movedAt: Instant,
    val deleteAt: Instant,
)

@Poko
@Serializable
class RecycledFilesResponse(
    val files: List<RecycledFileInfo> = emptyList(),
)

/** A release that isn't downloaded again. */
@Poko
@Serializable
class BlockedRelease(
    val id: Int,
    val releaseTitle: String,
    @Serializable(DownloadProtocolSerializer::class)
    val protocol: DownloadProtocol?,
    /** Null when it's blocked for all titles. */
    val metadataId: MetadataId? = null,
    val title: String? = null,
    @Serializable(AcquisitionReasonSerializer::class)
    val reason: AcquisitionReason?,
    val reasonDetail: String? = null,
    val blockedAt: Instant,
    /** Null for good. */
    val expiresAt: Instant? = null,
)

@Poko
@Serializable
class BlockedReleasesResponse(
    val releases: List<BlockedRelease> = emptyList(),
    val nextCursor: String? = null,
)

/** Why something couldn't be done with a download or a wanted title. */
enum class AcquisitionProblem {
    /** See [AcquisitionError.clientProblem]. */
    CLIENT,
    DOWNLOAD_NOT_FOUND,

    /** The title doesn't exist, or the user can't see it. */
    TITLE_NOT_FOUND,

    /** Nothing can be downloaded for titles like music. */
    TITLE_NOT_SUPPORTED,

    /** The library has another kind of titles, or the user can't use it. */
    LIBRARY_NOT_ALLOWED,

    /** There are several, so one has to be chosen. */
    LIBRARY_REQUIRED,
    ALREADY_DOWNLOADING,

    /** It isn't at a point where that's possible, or was changed meanwhile. */
    NOT_POSSIBLE_NOW,
    EPISODES_NOT_FOUND,

    /** The recycle bin doesn't have the file anymore. */
    FILE_GONE,

    /** Another file is where it was. */
    FILE_EXISTS,
    LIBRARY_DISCONNECTED,

    /** The server isn't allowed to write into the folder of the library. */
    NOT_WRITABLE,

    /** Files of the same title are being imported. */
    IMPORT_RUNNING,
    FILE_IN_USE,

    /** Another torrent needs the files that should be deleted. */
    FILES_SHARED,

    /** The server can't see whether another torrent needs them. */
    FILES_MAYBE_SHARED,

    /** The metadata provider doesn't answer. */
    PROVIDER_UNREACHABLE,

    /** The results of a search are only kept for a while. */
    SEARCH_NOT_FOUND,

    /** Something speaks against the release, see [FoundRelease.refusals]. */
    RELEASE_REFUSED,

    /** The site didn't give the release, see [AcquisitionError.providerProblem]. */
    RELEASE_NOT_LOADED,

    /** They aren't those that the person has agreed to replace. */
    FILES_CHANGED,
}

internal object AcquisitionProblemSerializer : TolerantEnumSerializer<AcquisitionProblem>(AcquisitionProblem.entries)

/** The answer of all requests for downloads and wanted titles that failed. */
@Poko
@Serializable
class AcquisitionError(
    @Serializable(AcquisitionProblemSerializer::class)
    val problem: AcquisitionProblem?,
    @Serializable(ClientDownloadsProblemSerializer::class)
    val clientProblem: ClientDownloadsProblem? = null,
    @Serializable(ProviderProblemSerializer::class)
    val providerProblem: ProviderProblem? = null,
    /** What speaks most against the release that was suggested. */
    val refusal: Refusal? = null,
    /** What speaks against a release that was chosen from a search. */
    val refused: RefusedRelease? = null,
)

/** Those of a season that are in downloads. */
@Poko
@Serializable
class LoadingEpisodes(
    val season: Int,
    val numbers: List<Int>,
)

/** What everybody who can see a title is told about its download. */
@Poko
@Serializable
class TitleAcquisition(
    @Serializable(AcquisitionStateSerializer::class)
    val state: AcquisitionState?,
    /** From 0 to 1, null when it isn't known. */
    val progress: Float? = null,
    val secondsLeft: Long? = null,
    /** Only for users who manage downloads. */
    val acquisitionId: AcquisitionId? = null,
    /** Whether everything is downloaded. */
    val isComplete: Boolean = false,
    /** Why it needs attention. Only for users who manage downloads. */
    @Serializable(AcquisitionReasonSerializer::class)
    val reason: AcquisitionReason? = null,
    /** Set when this one can't be used and there is no other yet. */
    @Serializable(OtherReleaseStateSerializer::class)
    val otherRelease: OtherReleaseState? = null,
    /** Whether it has no sources and is only kept for its site. */
    val isSuperseded: Boolean = false,
    /** What is still missing of it. Only for shows, empty for older servers. */
    val episodes: List<LoadingEpisodes> = emptyList(),
)
