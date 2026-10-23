package anystream.state

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateMapOf
import anystream.client.AnyStreamClient
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.models.api.Notification

/**
 * Compose-aware mirror of `media.image_changed` notifications. Stores the
 * latest version timestamp per `(metadataId, imageType)` so cards can
 * cache-bust by appending `?t={version}` to their image URL when the
 * server reports a new image was downloaded.
 */
class MediaImageVersions {
    private val versions = mutableStateMapOf<Pair<MetadataId, ImageType>, Long>()

    @Composable
    fun version(id: MetadataId, type: ImageType): Long = versions[id to type] ?: 0L

    fun apply(notification: Notification.MediaImageChanged) {
        versions[notification.metadataId to notification.imageType] = notification.version
    }

    /** Wire to the notifications stream. Call once near the app root. */
    @Composable
    fun Bind(client: AnyStreamClient) {
        LaunchedEffect(this, client) {
            client.notifications.notifications.collect { notification ->
                if (notification is Notification.MediaImageChanged) apply(notification)
            }
        }
    }
}

val LocalMediaImageVersions = compositionLocalOf<MediaImageVersions> {
    error("MediaImageVersions not provided")
}
