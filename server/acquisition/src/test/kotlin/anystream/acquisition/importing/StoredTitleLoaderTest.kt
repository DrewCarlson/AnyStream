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
package anystream.acquisition.importing

import anystream.db.EpisodePlace
import anystream.db.ShowOrder
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

class StoredTitleLoaderTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        test("a movie has its name, year and collection") {
            with(ImportFixture(db, fs).prepare()) {
                val now = clock.now()
                val movie = Metadata(
                    id = MetadataId("sequel"),
                    title = "Quiet River 2",
                    remoteId = "tmdb:movie:9",
                    createdAt = now,
                    updatedAt = now,
                    mediaKind = MediaKind.MOVIE,
                    mediaType = MediaType.MOVIE,
                )
                metadata.insertMetadata(movie)
                db.execute("INSERT INTO metadata_collection (id, remote_id, name) VALUES ('c', 'tmdb:collection:1', 'River Collection')")
                db.execute("INSERT INTO metadata_collection_item (collection_id, remote_id) VALUES ('c', 'tmdb:movie:9')")
                titles.load(movie.id).shouldNotBeNull().run {
                    title shouldBe "Quiet River 2"
                    year.shouldBeNull()
                    collection shouldBe "River Collection"
                    numbers.shouldBeNull()
                }
                titles.load(MetadataId("movie"))?.run { year to collection } shouldBe (2024 to null)
            }
        }

        test("only movies and shows can be downloaded") {
            with(ImportFixture(db, fs).prepare()) {
                titles.load(MetadataId("missing")).shouldBeNull()
                titles.load(MetadataId("e1")).shouldBeNull()
                titles.load(MetadataId("show-s1")).shouldBeNull()
            }
        }

        test("episodes are numbered like the files of the show") {
            with(ImportFixture(db, fs).prepare()) {
                val usual = titles.load(MetadataId("show")).shouldNotBeNull()
                usual.episodes.map { Triple(it.id.value, it.number, it.absolute) } shouldContainExactly
                    listOf(Triple("e1", 1, 1), Triple("e2", 2, 2), Triple("e3", 3, 3))
                usual.episodes.first().seasonTitle shouldBe "Season 1"

                // The third one isn't part of the other order, but its files would still be called by the usual number.
                val places = listOf(EpisodePlace(1, 1, "tmdb:tv:7-1-2"), EpisodePlace(1, 2, "tmdb:tv:7-1-1"))
                orders.save(MetadataId("show"), ShowOrder(files = "dvd"), places)
                val other = titles.load(MetadataId("show")).shouldNotBeNull()
                other.episodes.map { it.id.value to it.number } shouldContainExactly listOf("e2" to 1, "e1" to 2, "e3" to 3)
                // Its season has another name there.
                other.episodes
                    .first()
                    .seasonTitle
                    .shouldBeNull()
            }
        }
    })
