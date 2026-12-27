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
package anystream.service.webhook

import anystream.db.NamedTitle
import anystream.util.ObjectId
import kotlinx.serialization.Serializable
import kotlin.time.Clock
import kotlin.time.Instant

/** What receivers get. Only new fields can be added without another [version], see `docs/8-api-and-webhooks.md`. */
@Serializable
internal class WebhookMessage(
    val event: String,
    val version: Int = 1,
    /** The same when it is sent again. */
    val id: String = ObjectId.next(),
    val time: Instant = Clock.System.now(),
    val user: User? = null,
    val device: Device? = null,
    val playback: Playback? = null,
    val title: Title? = null,
    /** Not all when there are many, see [count]. */
    val titles: List<Title>? = null,
    val jobs: List<Job>? = null,
    /** Of all titles or jobs. */
    val count: Int? = null,
    /** With the movie or show in [title], unless it was downloaded without one. */
    val download: Download? = null,
) {
    @Serializable
    class User(
        val id: String,
        val name: String,
    )

    @Serializable
    class Device(
        val name: String?,
        val client: String?,
    )

    @Serializable
    class Playback(
        val id: String,
        val positionSeconds: Long,
        val runtimeSeconds: Long,
    )

    @Serializable
    class Title(
        val id: String,
        val type: String,
        val name: String,
        val show: String?,
        val season: Int?,
        val episode: Int?,
    )

    /** Never has the link that it was added with, which can contain a key. */
    @Serializable
    class Download(
        val id: String,
        /** Of the release. */
        val name: String,
        val library: String? = null,
        /** Why it failed or needs attention, like `NO_VIDEO`. */
        val reason: String? = null,
    )

    @Serializable
    class Job(
        val kind: String,
        val name: String,
        val library: String? = null,
        val problem: String? = null,
    )
}

internal fun NamedTitle.toMessage() = WebhookMessage.Title(id.value, type.name, name, showName, season, episode)
