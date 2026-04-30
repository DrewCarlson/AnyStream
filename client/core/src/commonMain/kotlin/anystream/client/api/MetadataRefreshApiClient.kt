package anystream.client.api

import anystream.commands.CommandAcceptance
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.api.RefreshMetadataRequest
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

class MetadataRefreshApiClient(
    private val core: AnyStreamApiCore,
) {
    suspend fun refresh(
        target: MetadataTarget,
        depth: RefreshDepth,
    ): CommandAcceptance {
        val (id, mediaType) = target.idAndMediaType()
        return core.http
            .post("/api/metadata/$id/refresh") {
                parameter("mediaType", mediaType)
                contentType(ContentType.Application.Json)
                setBody(RefreshMetadataRequest(depth))
            }.bodyOrThrow()
    }

    suspend fun refetchImages(target: MetadataTarget): CommandAcceptance {
        val (id, mediaType) = target.idAndMediaType()
        return core.http
            .post("/api/metadata/$id/refetch-images") {
                parameter("mediaType", mediaType)
            }.bodyOrThrow()
    }

    private fun MetadataTarget.idAndMediaType(): Pair<String, String> = when (this) {
        is MetadataTarget.Movie -> id.value to "movie"
        is MetadataTarget.Show -> id.value to "show"
        is MetadataTarget.Season -> id.value to "season"
        is MetadataTarget.Episode -> id.value to "episode"
    }
}
