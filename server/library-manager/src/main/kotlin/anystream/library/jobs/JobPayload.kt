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
package anystream.library.jobs

import anystream.media.file.ParsedFileNameResult.Tv.EpisodeFile
import anystream.metadata.core.PendingImageDownload
import anystream.models.RefreshDepth
import anystream.models.RemoteId
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Typed payload carried in [JobRow.payload] / [NewJobRow.payload]. Each
 * variant is the stage-specific arguments a worker reads back when it claims
 * the job.
 *
 * Polymorphism is by class-discriminator (kotlinx.serialization default).
 */
@Serializable
sealed interface JobPayload {
    /** @property isExtra Whether the file stays an extra, even if its name contains an episode. */
    @Serializable
    data class ManualMatch(
        val remoteId: RemoteId,
        val episodeIds: List<RemoteId> = emptyList(),
        val isExtra: Boolean = false,
    ) : JobPayload

    /** DISCOVER: the initial root path for an `AddLibraryRoot` command. */
    @Serializable
    data class AddLibraryRoot(
        val path: String,
    ) : JobPayload

    /** DISCOVER: remove the target directory from the library instead of scanning it. */
    @Serializable
    data object RemoveLibraryRoot : JobPayload

    /** IDENTIFY: the NFO file next to a file says that it has another title than the one it has. */
    @Serializable
    data object NfoMatch : JobPayload

    /** IDENTIFY: a file with an uncertain title or an episode that only its name tells is compared with what is known by now. */
    @Serializable
    data object Recheck : JobPayload

    /** IDENTIFY: an administrator chose the order that the names of the files of a show are numbered in. */
    @Serializable
    data object Renumber : JobPayload

    /**
     * REFRESH_METADATA: how deep to fan out child refreshes, and whether images
     * that were fetched before are fetched again.
     *
     * @property isCurrent Whether the provider has to look for changes, because an episode is missing.
     */
    @Serializable
    data class RefreshMetadata(
        val depth: RefreshDepth,
        val refetchImages: Boolean = false,
        val isCurrent: Boolean = false,
    ) : JobPayload

    /** FETCH_IMAGE: the queued image descriptor. */
    @Serializable
    data class FetchImage(
        val image: PendingImageDownload,
    ) : JobPayload

    /**
     * IDENTIFY (resume after a held parent REFRESH_METADATA completed).
     * Carries the resolved show/movie [RemoteId] so the second-pass identifier
     * skips the search and links the media link directly. For movies the
     * fields of [EpisodeFile] are null.
     *
     * @property uncertain Whether the user should check the match. With [replaces], this is the old title when the new one doesn't
     * have the episode.
     * @property filePath The file whose name was searched, null when the title was chosen.
     * @property replaces Whether the file can have another title until now, which an NFO file or its name contradicts.
     * @property isReloaded Whether the show was loaded again because the episode is missing.
     * @property isNumberFromName Whether only the show was chosen, so that the names of its files tell the episodes.
     * @property isNumberChosen Whether the user also chose the number, although it is the one in the name.
     * @property isRelated Whether the show was found because another one doesn't have the episode.
     */
    @Serializable
    data class Identify(
        val rootRemoteId: RemoteId,
        val seasonNumber: Int? = null,
        val episodeNumber: Int? = null,
        val force: Boolean = false,
        val uncertain: Boolean = false,
        val lastEpisodeNumber: Int? = null,
        val absoluteNumber: Int? = null,
        val airDate: LocalDate? = null,
        val filePath: String? = null,
        val replaces: Boolean = false,
        val isReloaded: Boolean = false,
        val isNumberFromName: Boolean = false,
        val isRelated: Boolean = false,
        val episodeIds: List<RemoteId> = emptyList(),
        val isNumberChosen: Boolean = false,
    ) : JobPayload {
        constructor(
            rootRemoteId: RemoteId,
            episode: EpisodeFile?,
            force: Boolean = false,
            uncertain: Boolean = false,
            filePath: String? = null,
            replaces: Boolean = false,
            isReloaded: Boolean = false,
            isNumberFromName: Boolean = false,
            isRelated: Boolean = false,
        ) : this(
            rootRemoteId = rootRemoteId,
            seasonNumber = episode?.seasonNumber,
            episodeNumber = episode?.episodeNumber,
            force = force,
            uncertain = uncertain,
            lastEpisodeNumber = episode?.lastEpisodeNumber,
            absoluteNumber = episode?.absoluteNumber,
            airDate = episode?.airDate,
            filePath = filePath,
            replaces = replaces,
            isReloaded = isReloaded,
            isNumberFromName = isNumberFromName,
            isRelated = isRelated,
        )

        val episode: EpisodeFile?
            get() = EpisodeFile(seasonNumber, episodeNumber, lastEpisodeNumber, absoluteNumber, airDate).takeIf { it != EpisodeFile() }
    }
}

private val payloadJson = Json {
    classDiscriminator = "kind"
    encodeDefaults = false
    ignoreUnknownKeys = true
}

fun JobPayload.encode(): String = payloadJson.encodeToString(JobPayload.serializer(), this)

inline fun <reified T : JobPayload> String?.decodeJobPayload(): T? {
    if (this.isNullOrBlank()) return null
    return try {
        decodeJobPayloadOrThrow() as? T
    } catch (_: SerializationException) {
        null
    }
}

/** Whether an IDENTIFY job only looks for another title of a file that has one. */
internal fun String?.isManualMatch(): Boolean =
    when (val payload = decodeJobPayload<JobPayload>()) {
        is JobPayload.ManualMatch -> true
        is JobPayload.Identify -> payload.force
        else -> false
    }

internal fun String?.replacesTitle(): Boolean =
    when (val payload = decodeJobPayload<JobPayload>()) {
        JobPayload.NfoMatch, JobPayload.Recheck, JobPayload.Renumber -> true
        is JobPayload.Identify -> payload.replaces
        else -> false
    }

@PublishedApi
internal fun String.decodeJobPayloadOrThrow(): JobPayload = payloadJson.decodeFromString(JobPayload.serializer(), this)
