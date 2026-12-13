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
package anystream.db

import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.TrackLoudness
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes

class LoudnessDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ LoudnessDao(db) })
        val music by bindForTest({ MusicDao(db, MetadataDao(db), TagsDao(db), MediaLinkDao(db)) })

        suspend fun tracks(album: MetadataId) = music.findAlbum(album, ContentAccess.All).shouldNotBeNull().tracks

        test("tracks are analyzed once for each version of their file") {
            val album = library.addAlbum("album", tracks = 2)
            library.addMovie("movie")
            dao.findCandidates(analyzerVersion = 1).shouldBeEmpty()
            db.execute("UPDATE media_link SET lifecycle_state = 'READY'")
            val candidates = dao.findCandidates(analyzerVersion = 1)
            candidates.map { it.id }.toSet() shouldBe tracks(album).map { it.mediaLinkId }.toSet()
            candidates.map { it.fileVersion }.distinct() shouldBe listOf(null)

            val id = candidates.first().id
            dao.save(id, "1", analyzerVersion = 1, TrackLoudness(-3.0, 0.5))
            dao.save(id, "2", analyzerVersion = 3, TrackLoudness())
            dao.findCandidates(analyzerVersion = 1).single { it.id == id }.run {
                fileVersion shouldBe "2"
                analyzerVersion shouldBe 3
            }
            db.execute("UPDATE media_link SET missing_since = 1")
            dao.findCandidates(analyzerVersion = 1).shouldBeEmpty()
        }

        test("analyzed tracks are left out until a scan finds another version of their file") {
            library.addAlbum("album")
            db.execute("UPDATE media_link SET lifecycle_state = 'READY', size_bytes = 100, modified_at = 2000")
            val id = dao.findCandidates(analyzerVersion = 1).single().id
            dao.save(id, "100-2000", analyzerVersion = 1, TrackLoudness())
            dao.findCandidates(analyzerVersion = 1).shouldBeEmpty()
            dao.findCandidates(analyzerVersion = 2).map { it.id } shouldBe listOf(id)
            db.execute("UPDATE media_link SET size_bytes = 101")
            dao.findCandidates(analyzerVersion = 1).map { it.id } shouldBe listOf(id)
        }

        test("tracks know their loudness and the one of their album") {
            val album = library.addAlbum("album", tracks = 3)
            val (first, second, third) = tracks(album)
            first.loudness.shouldBeNull()
            dao.save(first.mediaLinkId, "1", analyzerVersion = 1, TrackLoudness(-6.0, 0.8))
            dao.save(second.mediaLinkId, "1", analyzerVersion = 1, TrackLoudness(-6.0, 0.9))

            val loudness = tracks(album).map { it.loudness }
            loudness[0].shouldNotBeNull().run {
                trackGain shouldBe -6.0
                trackPeak shouldBe 0.8
                albumGain.shouldNotBeNull() shouldBe (-6.0 plusOrMinus 0.001)
                albumPeak shouldBe 0.9
            }
            loudness[2].shouldBeNull()
            music.findTracksById(listOf(third.id, first.id), ContentAccess.All).map { it.loudness?.albumPeak } shouldBe listOf(null, 0.9)
        }

        test("loud and long tracks decide about the album") {
            fun albumGain(vararg tracks: Pair<Double?, Int>) =
                completeAlbum(tracks.map { (gain, length) -> TrackLoudness(gain) to length.minutes })
                    .map { it.albumGain }
                    .distinct()
                    .single()
            albumGain(-10.0 to 3, 0.0 to 3).shouldNotBeNull() shouldBe (-7.4 plusOrMinus 0.01)
            albumGain(-10.0 to 3, 0.0 to 30).shouldNotBeNull() shouldBe (-2.6 plusOrMinus 0.01)
            // Silence doesn't make it louder.
            albumGain(-10.0 to 3, null to 30).shouldNotBeNull() shouldBe (-10.0 plusOrMinus 0.01)
            albumGain(null to 3).shouldBeNull()
        }

        test("the tags of an album are only used when all tracks have them") {
            val tagged = TrackLoudness(-6.0, 0.8, albumGain = -4.0, albumPeak = 1.0) to 3.minutes
            completeAlbum(listOf(tagged, tagged)) shouldBe listOf(tagged.first, tagged.first)
            val untagged = TrackLoudness(-6.0) to 3.minutes
            completeAlbum(listOf(tagged, untagged)).forEach {
                it.albumGain.shouldNotBeNull() shouldBe (-6.0 plusOrMinus 0.001)
                it.albumPeak.shouldBeNull()
            }
        }
    })
