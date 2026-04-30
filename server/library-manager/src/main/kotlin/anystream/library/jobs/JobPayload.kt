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

    /** DISCOVER: the initial root path for an `AddLibraryRoot` command. */
    @Serializable
    data class AddLibraryRoot(val path: String) : JobPayload

    /** REFRESH_METADATA: how deep to fan out child refreshes. */
    @Serializable
    data class RefreshMetadata(val depth: RefreshDepth) : JobPayload

    /** FETCH_IMAGE: the queued image descriptor. */
    @Serializable
    data class FetchImage(val image: PendingImageDownload) : JobPayload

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
internal fun String.decodeJobPayloadOrThrow(): JobPayload =
    payloadJson.decodeFromString(JobPayload.serializer(), this)
