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
package anystream.ui.launcher

import anystream.models.Episode
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.TvShow
import anystream.models.UserId
import anystream.models.api.CurrentlyWatching
import anystream.models.api.HomeResponse
import anystream.models.api.NextUp
import anystream.models.api.Popular
import anystream.models.api.RecentlyAdded
import anystream.models.api.UpNext
import anystream.models.api.WatchlistItem
import anystream.routing.DeepLink
import anystream.routing.parseDeepLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class WatchNextTest {
    private val start = Instant.fromEpochSeconds(0)
    private val now = Instant.fromEpochSeconds(1000)

    private fun entry(
        id: String,
        updatedAt: Instant? = null,
    ) = WatchNextEntry(
        id = MetadataId(id),
        title = id,
        overview = "",
        artworkId = MetadataId(id),
        position = updatedAt?.let { WatchNextEntry.Position(10.minutes, 90.minutes, it) },
    )

    private fun row(
        rowId: Long,
        id: String?,
        isVisible: Boolean = true,
        engagedAt: Instant = start,
    ) = WatchNextRow(rowId, id, isVisible, engagedAt)

    @Test
    fun `the row of the launcher has what the home screen continues`() {
        fun movie(id: String) = Movie(MetadataId(id), "Movie", "", null, 1, null, 90.minutes, null, start, null, "")
        val movie = movie("movie")
        val show = TvShow(MetadataId("show"), "Show", 1, "", firstAirDate = null, createdAt = start)

        fun episode(number: Int) =
            Episode(MetadataId("e$number"), show.id, MetadataId("s1"), "Episode $number", number, "", null, number, 1, null)

        fun state(id: String) =
            PlaybackState(
                id = PlaybackStateId(id),
                mediaLinkId = MediaLinkId(id),
                metadataId = MetadataId(id),
                userId = UserId("user"),
                position = 10.minutes,
                runtime = 90.minutes,
                createdAt = start,
                updatedAt = now,
            )

        val home = HomeResponse(
            currentlyWatching = CurrentlyWatching(
                // The last title was deleted in the meantime.
                playbackStates = listOf(state("e1"), state("movie"), state("deleted")),
                movies = mapOf(PlaybackStateId("movie") to movie),
                tvShows = mapOf(PlaybackStateId("e1") to (episode(1) to show)),
                tvSeasons = emptyList(),
            ),
            recentlyAdded = RecentlyAdded(mapOf(movie to null), emptyList()),
            popular = Popular(emptyMap(), emptyList()),
            nextUp = listOf(NextUp(show, UpNext(episode(2), MediaLinkId("file")), watchedAt = now + 1.minutes)),
            // The user hasn't started it.
            watchlist = listOf(WatchlistItem(movie = movie("listed"))),
        )
        val position = WatchNextEntry.Position(10.minutes, 90.minutes, now)
        assertEquals(
            listOf(
                // The show was watched after both.
                WatchNextEntry(MetadataId("e2"), "Show", "", show.id, episode(2), watchedAt = now + 1.minutes),
                WatchNextEntry(MetadataId("e1"), "Show", "", show.id, episode(1), position),
                WatchNextEntry(movie.id, "Movie", "", movie.id, position = position),
            ),
            home.toWatchNext(),
        )
    }

    @Test
    fun `the widget tells what is left`() {
        val movie = entry("movie", now)
        assertEquals("1 hr 20 min left", movie.facts)
        assertEquals(11, movie.percent)
        val episode = Episode(MetadataId("e1"), MetadataId("show"), MetadataId("s1"), "Pilot", 1, "", null, 2, 1, null)
        val next = entry("next").copy(episode = episode)
        assertEquals("S1 E2", next.facts)
        assertEquals(null, next.percent)
        val ending = movie.copy(episode = episode, position = WatchNextEntry.Position(90.minutes - 1.seconds, 90.minutes, now))
        assertEquals("S1 E2 · Less than a minute left", ending.facts)
    }

    @Test
    fun `only what has changed is written`() {
        val kept = entry("kept", now)
        val added = entry("added")
        val changes = findWatchNextChanges(
            rows = listOf(row(1, "kept"), row(2, "gone"), row(3, null), row(4, "kept")),
            entries = listOf(kept, added),
        )
        assertEquals(listOf(added), changes.added)
        assertEquals(mapOf(4L to kept), changes.updated)
        // Including the second row of the same title.
        assertEquals(listOf(1L, 2L, 3L), changes.removed)
        assertEquals(WatchNextChanges(listOf(1L), emptyList(), emptyMap()), findWatchNextChanges(listOf(row(1, "a")), emptyList()))
    }

    @Test
    fun `what the user removed only returns after watching it again`() {
        val rows = listOf(row(1, "same", isVisible = false, engagedAt = now), row(2, "next", isVisible = false))
        val nothing = WatchNextChanges(emptyList(), emptyList(), emptyMap())
        assertEquals(nothing, findWatchNextChanges(rows, listOf(entry("same", now), entry("next"))))
        val watched = entry("same", now + 1.minutes)
        assertEquals(WatchNextChanges(listOf(1L), listOf(watched), emptyMap()), findWatchNextChanges(rows, listOf(watched, entry("next"))))
    }

    @Test
    fun `a next episode that was removed returns after its show was watched again`() {
        val rows = listOf(row(1, "next", isVisible = false, engagedAt = now))
        val next = entry("next").copy(watchedAt = now)
        assertEquals(WatchNextChanges(emptyList(), emptyList(), emptyMap()), findWatchNextChanges(rows, listOf(next)))
        val watched = next.copy(watchedAt = now + 1.minutes)
        assertEquals(WatchNextChanges(listOf(1L), listOf(watched), emptyMap()), findWatchNextChanges(rows, listOf(watched)))
    }

    @Test
    fun `what the user removed stays away although the launcher rounds the time`() {
        val updatedAt = now + 123_456.microseconds
        val engagedAt = Instant.fromEpochMilliseconds(updatedAt.toEpochMilliseconds())
        val rows = listOf(row(1, "same", isVisible = false, engagedAt = engagedAt))
        assertEquals(WatchNextChanges(emptyList(), emptyList(), emptyMap()), findWatchNextChanges(rows, listOf(entry("same", updatedAt))))
    }

    @Test
    fun `only the row of the same user stays`() {
        val user = UserId("user")
        assertEquals(listOf(false, false, true), listOf("user", null, "other").map { isOfSomeoneElse(it, user) })
        assertEquals(listOf(true, true), listOf("user", null).map { isOfSomeoneElse(it, null) })
    }

    @Test
    fun `every address that the login accepts can be resumed`() {
        val id = MetadataId("movie")
        mapOf(
            "https://home.example:8443" to "https://home.example:8443",
            "http://media_server:8888" to null,
            "https://m\u00fcller.example" to null,
            "https://home.example/anystream" to null,
            null to null,
        ).forEach { (serverUrl, server) ->
            assertEquals(DeepLink(id, server, isPlaying = true), parseDeepLink(createResumeLink(id, serverUrl).toUrl()), serverUrl)
        }
    }
}
