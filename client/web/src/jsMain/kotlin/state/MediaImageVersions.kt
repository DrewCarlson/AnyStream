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
package anystream.state

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.models.api.Notification
import kotlin.js.Date

/**
 * Compose-aware mirror of `media.image_changed` notifications. Stores the
 * latest version timestamp per `(metadataId, imageType)` so cards can
 * cache-bust by appending `?t={version}` to their image URL when the
 * server reports a new image was downloaded.
 */
class MediaImageVersions {
    private val versions = mutableStateMapOf<Pair<MetadataId, ImageType>, Long>()

    private var reconnectVersion by mutableStateOf(0L)

    @Composable
    fun version(
        id: MetadataId,
        type: ImageType,
    ): Long = versions[id to type] ?: reconnectVersion

    fun apply(notification: Notification.MediaImageChanged) {
        versions[notification.metadataId to notification.imageType] = notification.version
    }

    /** Changes were missed. What the server sends from now on is newer, whatever the clock of the browser says. */
    internal fun reconnect() {
        versions.clear()
        reconnectVersion = Date.now().toLong()
    }

    /** Wire to the notifications stream. Call once near the app root. */
    @Composable
    fun Bind(client: AnyStreamClient) {
        LaunchedEffect(this, client) { client.mediaEdit.imageChanges.collect(::apply) }
        LaunchedEffect(this, client) {
            var wasConnected = false
            client.notifications.notifications.collect { notification ->
                when (notification) {
                    is Notification.MediaImageChanged -> {
                        apply(notification)
                    }

                    is Notification.SessionReady -> {
                        // Changes were missed while there was no connection, but not before the first one.
                        if (wasConnected) reconnect()
                        wasConnected = true
                    }

                    else -> {}
                }
            }
        }
    }
}

val LocalMediaImageVersions = compositionLocalOf<MediaImageVersions> {
    error("MediaImageVersions not provided")
}
