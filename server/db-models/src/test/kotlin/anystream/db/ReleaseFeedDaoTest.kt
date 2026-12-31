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

import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Namesake
import anystream.models.ReleaseOrderRow
import anystream.models.TitleSearchInfoRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

/** What decides which categories are read, and which shows are checked. */
class ReleaseFeedDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun addShow(
            id: String,
            library: TestLibrary = TestLibrary(db),
        ): MetadataId {
            val show = library.addShow(id, mapOf(1 to 1), hasFile = { _, _ -> false })
            WantedTitleDao(db).add(createWantedTitle(show), createWantedVersion(show, library.libraryId(MediaKind.TV)))
            return show
        }

        test("animated titles from Japan are anime") {
            val library = TestLibrary(db)
            val titles = listOf(Triple("anime", "ja", 16), Triple("drama", "ja", 18), Triple("cartoon", "en", 16))
            val shows = titles.map { (id, language, genre) ->
                val show = addShow(id, library)
                db.replaceTitleSearch(TitleSearchInfoRow(show, originalLanguage = language), emptyList())
                db.execute(
                    "INSERT OR IGNORE INTO tag (id, name, tmdb_id, type) VALUES (?, ?, ?, 'GENRE')",
                    "genre$genre",
                    "Genre $genre",
                    genre,
                )
                db.execute("INSERT INTO metadata_genre (metadata_id, genre_id) VALUES (?, ?)", id, "genre$genre")
                show
            }
            TitleSearchDao(db).findAnimeStates(shows).filterValues { it.isAnime }.keys shouldBe setOf(MetadataId("anime"))
        }

        test("a show is unchecked until its name and its order are known") {
            val show = addShow("show")
            val dao = ReleaseOrderDao(db)
            dao.findUnchecked() shouldBe listOf(show)
            dao.saveNamesake(show, Namesake.NONE) shouldBe true
            dao.findUnchecked() shouldBe listOf(show)
            dao.save(ReleaseOrderRow(show, places = emptyList(), loadedAt = ACQUISITION_TIME)) shouldBe true
            dao.findUnchecked().shouldBeEmpty()
        }
    })
