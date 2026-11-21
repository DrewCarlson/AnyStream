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

import anystream.metadata.core.PendingImageDownload
import anystream.models.RefreshDepth
import anystream.models.RemoteId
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
    @Serializable
    data class ManualMatch(
        val remoteId: RemoteId,
    ) : JobPayload

    /** DISCOVER: the initial root path for an `AddLibraryRoot` command. */
    @Serializable
    data class AddLibraryRoot(
        val path: String,
    ) : JobPayload

    /** DISCOVER: remove the target directory from the library instead of scanning it. */
    @Serializable
    data object RemoveLibraryRoot : JobPayload

    /**
     * REFRESH_METADATA: how deep to fan out child refreshes, and whether images
     * that were fetched before are fetched again.
     */
    @Serializable
    data class RefreshMetadata(
        val depth: RefreshDepth,
        val refetchImages: Boolean = false,
    ) : JobPayload

    /** FETCH_IMAGE: the queued image descriptor. */
    @Serializable
    data class FetchImage(
        val image: PendingImageDownload,
    ) : JobPayload

    /**
     * IDENTIFY (resume after a held parent REFRESH_METADATA completed).
     * Carries the resolved show/movie [RemoteId] so the second-pass identifier
     * skips the search and links the media link directly.
     */
    @Serializable
    data class Identify(
        val rootRemoteId: RemoteId,
        val seasonNumber: Int? = null,
        val episodeNumber: Int? = null,
        val force: Boolean = false,
        val uncertain: Boolean = false,
    ) : JobPayload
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

@PublishedApi
internal fun String.decodeJobPayloadOrThrow(): JobPayload = payloadJson.decodeFromString(JobPayload.serializer(), this)
