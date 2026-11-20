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
package anystream.components.media

import anystream.models.Episode
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.TvSeason
import anystream.models.TvShow
import anystream.models.UserId
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class MediaWatchStatesTest {
    private val epoch = Instant.fromEpochSeconds(0)
    private val first = MetadataId("first")
    private val second = MetadataId("second")
    private val show = TvShow(MetadataId("show"), "Show", 1, "", firstAirDate = null, createdAt = epoch)
    private val regular = season(1)
    private val specials = season(0)

    private fun season(number: Int) = TvSeason(MetadataId("s$number"), "Season $number", "", number, airDate = null, tmdbId = null)

    private fun episode(id: MetadataId) = Episode(id, show.id, regular.id, id.value, 1, "", airDate = null, 1, 1, tmdbRating = null)

    private fun position(
        id: MetadataId,
        position: Duration,
    ) = PlaybackState(PlaybackStateId(id.value), MediaLinkId("file"), id, UserId("user"), position, 40.minutes, epoch, epoch)

    @Test
    fun marksEverythingOfAShowButItsSpecials() {
        val response = TvShowResponse(show, listOf(specials, regular))
        val season = SeasonResponse(show, regular, listOf(episode(first), episode(second)))
        assertEquals(setOf(show.id, regular.id, first, second), affectedByMark(show.id, response, season))
        assertEquals(setOf(regular.id, first, second), affectedByMark(regular.id, response, season))
        assertEquals(setOf(first), affectedByMark(first, response, season))
        assertEquals(setOf(show.id, regular.id), affectedByMark(show.id, response, SeasonResponse(show, specials, listOf(episode(first)))))
    }

    @Test
    fun understandsOlderServers() {
        val season = SeasonResponse(
            show = show,
            season = regular,
            playbackStates = listOf(position(first, 10.minutes), position(second, 39.minutes)),
            watchedEpisodeIds = setOf(MetadataId("third")),
        )
        val states = season.watchStates()
        assertEquals(.25f, states.getValue(first).progress)
        assertFalse(states.getValue(first).isWatched)
        assertTrue(states.getValue(second).isWatched)
        assertTrue(states.getValue(MetadataId("third")).isWatched)
    }
}
