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

import anystream.models.TolerantEnumSerializer
import anystream.models.TolerantEnumSetSerializer
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

const val WEBHOOK_NAME_LENGTH_MAX = 64
const val WEBHOOK_URL_LENGTH_MAX = 2048

/** What a webhook can be told about, [id] is the name that receivers see. */
enum class WebhookEvent(
    val id: String,
) {
    PLAYBACK_STARTED("playback.started"),
    PLAYBACK_PAUSED("playback.paused"),
    PLAYBACK_RESUMED("playback.resumed"),
    PLAYBACK_STOPPED("playback.stopped"),
    PLAYBACK_WATCHED("playback.watched"),
    TITLES_ADDED("titles.added"),
    USER_NEW_DEVICE("user.new_device"),
    JOB_FAILED("job.failed"),
    DOWNLOAD_STARTED("download.started"),

    /** Its files are in the library. */
    DOWNLOAD_IMPORTED("download.imported"),
    DOWNLOAD_FAILED("download.failed"),
    DOWNLOAD_NEEDS_ATTENTION("download.needs_attention"),

    /** Releases were found that a person has to choose from. */
    RELEASES_SUGGESTED("releases.suggested"),

    /** Somebody has to decide about it. */
    REQUEST_CREATED("request.created"),
}

internal object WebhookEventSerializer : TolerantEnumSerializer<WebhookEvent>(WebhookEvent.entries)

/** Newer servers can send events that are not known here. */
internal object WebhookEventsSerializer : TolerantEnumSetSerializer<WebhookEvent>(WebhookEvent.entries)

@Poko
@Serializable
class WebhookInfo(
    val id: String,
    val name: String,
    val url: String,
    @Serializable(WebhookEventsSerializer::class)
    val events: Set<WebhookEvent>,
    val isEnabled: Boolean,
    /** Whether the server turned it off because nothing arrived there. */
    val hasGivenUp: Boolean = false,
    /** Null when nothing was sent yet. */
    val lastResult: WebhookResult? = null,
)

@Poko
@Serializable
class WebhookResult(
    val sentAt: Instant,
    /** Null for a test, and for events this version doesn't know. */
    @Serializable(WebhookEventSerializer::class)
    val event: WebhookEvent? = null,
    /** Null when it arrived. */
    val problem: String? = null,
)

/** Creates or changes a webhook. */
@Poko
@Serializable
class WebhookBody(
    val name: String,
    val url: String,
    /**
     * Null leaves those of the server as they are, which can have some that this version doesn't know. Needed for a new
     * webhook.
     */
    @Serializable(WebhookEventsSerializer::class)
    val events: Set<WebhookEvent>? = null,
    val isEnabled: Boolean = true,
)

@Poko
@Serializable
class CreateWebhookResponse(
    /** Signs what is sent, and can't be read again. */
    val secret: String,
    val webhook: WebhookInfo,
)
