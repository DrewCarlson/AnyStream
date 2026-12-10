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
package anystream.plugin.api

import kotlin.time.Instant

/** Is told what happens on the server, like a webhook. */
public interface Notifier {
    /** The [ServerEvent.type] of the wanted events, null for all. */
    public val events: Set<String>? get() = null

    /** Called for one event after the other. An event is lost when it fails, or when more than 100 are waiting. */
    public suspend fun send(event: ServerEvent)
}

/** The same as the message of a webhook. What doesn't belong to the [type] is null or empty. */
public class ServerEvent(
    /** Like [PLAYBACK_STARTED]. Newer servers have others as well. */
    public val type: String,
    public val id: String,
    public val time: Instant,
) {
    /** Who played something or signed in. */
    public var user: User? = null
    public var device: Device? = null
    public var playback: Playback? = null

    /** What is played. */
    public var title: Title? = null

    /** The new titles, at most 50 of the [count]. */
    public var titles: List<Title> = emptyList()

    /** What failed, at most 50 of the [count]. */
    public var jobs: List<Job> = emptyList()

    /** Of all titles or jobs. */
    public var count: Int = 0

    public class User(
        public val id: String,
        public val name: String,
    )

    public class Device(
        public val name: String?,
        public val client: String?,
    )

    public class Playback(
        /** The same from the start to the end. */
        public val id: String,
        public val positionSeconds: Long,
        public val runtimeSeconds: Long,
    )

    public class Title(
        public val id: String,
        /** MOVIE or TV_EPISODE. */
        public val type: String,
        public val name: String,
    ) {
        /** Null for movies, like the [season] and the [episode]. */
        public var show: String? = null
        public var season: Int? = null
        public var episode: Int? = null
    }

    public class Job(
        public val kind: String,
        public val name: String,
    ) {
        public var library: String? = null
        public var problem: String? = null
    }

    public companion object {
        public const val PLAYBACK_STARTED: String = "playback.started"
        public const val PLAYBACK_PAUSED: String = "playback.paused"
        public const val PLAYBACK_RESUMED: String = "playback.resumed"
        public const val PLAYBACK_STOPPED: String = "playback.stopped"
        public const val PLAYBACK_WATCHED: String = "playback.watched"
        public const val TITLES_ADDED: String = "titles.added"
        public const val USER_NEW_DEVICE: String = "user.new_device"
        public const val JOB_FAILED: String = "job.failed"
    }
}
