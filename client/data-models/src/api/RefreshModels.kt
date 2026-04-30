package anystream.models.api

import anystream.models.RefreshDepth
import kotlinx.serialization.Serializable

@Serializable
data class RefreshMetadataRequest(
    val depth: RefreshDepth,
)
