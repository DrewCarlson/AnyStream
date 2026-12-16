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
package anystream.db

import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.TagType
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class PersonalStatsDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val stats by bindForTest({ PersonalStatsDao(db) })
        val noon = Instant.parse("2025-06-01T12:00:00Z")

        suspend fun play(
            user: UserId,
            title: MetadataId,
            watched: Duration = 1.hours,
            startedAt: Instant = noon,
        ) {
            val file = MediaLinkDao(db).findByMetadataId(title, ContentAccess.All).first().id
            val state = PlaybackState(PlaybackStateId("state"), file, title, user, 1.minutes, 100.minutes, startedAt, startedAt)
            PlaybackHistoryDao(db).insert(state, startedAt, watched, isComplete = true)
        }

        test("only what the user played counts, with the genres of the movie or show") {
            val (user, other) = listOf("user", "other").map { library.addUser(it) }
            val movie = library.addMovie("movie")
            val show = library.addShow("show", mapOf(1 to 2))
            val tags = TagsDao(db)
            val drama = tags.insertTag("Drama", TagType.GENRE, null)
            tags.insertMetadataGenreLink(show, drama)
            tags.insertMetadataGenreLink(movie, drama)
            tags.insertMetadataGenreLink(movie, tags.insertTag("Comedy", TagType.GENRE, null))
            play(user, movie)
            play(user, MetadataId("show-s1e1"), 2.hours)
            play(user, MetadataId("show-s1e2"), 2.hours)
            play(other, movie, 9.hours)

            stats.find(user, ContentAccess.All, TimeZone.UTC).run {
                watched shouldBe 5.hours
                listOf(movies, episodes, shows) shouldBe listOf(1, 2, 1)
                topShows.single().run { listOf(title, metadataId, watched) } shouldBe listOf("show", show, 4.hours)
                topGenres.map { it.name to it.watched } shouldBe listOf("Drama" to 5.hours, "Comedy" to 1.hours)
            }
            stats.find(user, ContentAccess.All, TimeZone.UTC, from = LocalDate(2025, 6, 2)).watched shouldBe Duration.ZERO
        }

        test("limits hide titles and everything that is calculated from them") {
            val user = library.addUser("user")
            val visible = library.addMovie("visible", minAge = 6)
            val hidden = library.addMovie("hidden", minAge = 18)
            val gone = library.addMovie("gone", minAge = 0)
            val tags = TagsDao(db)
            tags.insertMetadataGenreLink(hidden, tags.insertTag("Horror", TagType.GENRE, null))
            play(user, visible)
            play(user, hidden, 3.hours, Instant.parse("2024-06-01T12:00:00Z"))
            play(user, gone, 2.hours)
            db.execute("DELETE FROM media_link WHERE metadata_id = 'gone'")
            db.execute("DELETE FROM metadata WHERE id = 'gone'")

            stats.find(user, ContentAccess(maxAge = 12), TimeZone.UTC).run {
                watched shouldBe 1.hours
                topMovies.map { it.title } shouldBe listOf("visible")
                topGenres.shouldBeEmpty()
                years shouldBe listOf(2025)
            }
            stats.find(user, ContentAccess(emptySet()), TimeZone.UTC).years.shouldBeEmpty()
            val inLibrary = ContentAccess(setOf(library.libraryId(MediaKind.MOVIE)))
            stats.find(user, inLibrary, TimeZone.UTC).watched shouldBe 4.hours
            stats.find(user, ContentAccess.All, TimeZone.UTC).run {
                watched shouldBe 6.hours
                topMovies.map { it.title to it.metadataId } shouldBe listOf("hidden" to hidden, "gone" to null, "visible" to visible)
            }
        }
    })
