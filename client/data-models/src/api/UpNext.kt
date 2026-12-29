/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import anystream.models.Episode
import anystream.models.MediaLinkId
import anystream.models.PlaybackState
import anystream.models.TolerantEnumSerializer
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** The episode to continue a show with, and the position to resume it from. */
@Serializable
@Poko
class UpNext(
    val episode: Episode,
    val mediaLinkId: MediaLinkId,
    val playbackState: PlaybackState? = null,
)

/** How far an episode is that isn't here yet. */
enum class AwaitedState {
    WAITING_FOR_APPROVAL,
    SEARCHING,

    /** The server keeps looking. */
    NOT_FOUND_YET,
    NOT_RELEASED,

    /** All downloads of the server are. */
    PAUSED,

    /** See [AwaitedEpisode.acquisition]. */
    LOADING,

    /** Somebody who manages downloads has to do something. */
    PROBLEM,

    /** Nobody looks for it. */
    NOT_WANTED,
}

internal object AwaitedStateSerializer : TolerantEnumSerializer<AwaitedState>(AwaitedState.entries)

/** The next regular episode of a show that the user hasn't seen, also when it isn't here yet. */
@Serializable
@Poko
class AwaitedEpisode(
    val episode: Episode,
    /** Null as long as it isn't here. */
    val mediaLinkId: MediaLinkId? = null,
    /** Null when it's here. */
    @Serializable(AwaitedStateSerializer::class)
    val state: AwaitedState? = null,
    /** Its download, null without any. */
    val acquisition: TitleAcquisition? = null,
    /** When it's released, null when nobody knows. */
    val availableAt: Instant? = null,
)
