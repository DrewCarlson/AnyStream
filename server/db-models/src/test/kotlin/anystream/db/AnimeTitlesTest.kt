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

import anystream.models.TitleSearchInfoRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class AnimeTitlesTest :
    FunSpec({
        val db by bindTestDatabase()

        test("what a person says comes first, then the provider, then a Japanese animation") {
            isAnimeByMetadata(providerIsAnime = null, "ja", listOf("Animation")) shouldBe true
            isAnimeByMetadata(providerIsAnime = null, "en", listOf("Animation")) shouldBe false
            isAnimeByMetadata(providerIsAnime = null, "ja", listOf("Drama")) shouldBe false
            isAnimeByMetadata(providerIsAnime = null, originalLanguage = null, listOf("Anime")) shouldBe true
            isAnimeByMetadata(providerIsAnime = true, "en", emptyList()) shouldBe true
            // It only knows some of them.
            isAnimeByMetadata(providerIsAnime = false, "ja", listOf("Animation")) shouldBe true

            val dao = TitleSearchDao(db)
            val movie = TestLibrary(db).addMovie("movie", hasFile = false)
            dao.isAnime(movie) shouldBe false
            dao.chooseAnime(movie, true)
            dao.findAnimeStates(listOf(movie)) shouldBe mapOf(movie to AnimeState(byMetadata = false, chosen = true))
            // New metadata doesn't know what a person has said.
            db.replaceTitleSearch(TitleSearchInfoRow(movie, originalLanguage = "ja", providerIsAnime = true), emptyList())
            dao.findAnimeStates(listOf(movie)) shouldBe mapOf(movie to AnimeState(byMetadata = true, chosen = true))
            dao.chooseAnime(movie, false)
            dao.isAnime(movie) shouldBe false
            dao.chooseAnime(movie, null)
            dao.isAnime(movie) shouldBe true
        }

        test("the genre has the same number in every language") {
            val movie = TestLibrary(db).addMovie("movie", hasFile = false)
            val tags = TagsDao(db)
            db.replaceTitleSearch(TitleSearchInfoRow(movie, originalLanguage = "ja"), emptyList())
            db.execute("INSERT INTO tag (id, name, tmdb_id, type) VALUES (1, 'Trickfilm', 16, 'GENRE')")
            db.execute("INSERT INTO metadata_genre (metadata_id, genre_id) VALUES ('movie', 1)")
            tags.findGenresForMetadata(movie).single().name shouldBe "Trickfilm"
            TitleSearchDao(db).isAnime(movie) shouldBe true
        }

        test("the original language of a title, with the official code") {
            val dao = TitleSearchDao(db)
            val movie = TestLibrary(db).addMovie("movie", hasFile = false)
            dao.findOriginalLanguage(movie) shouldBe null
            db.replaceTitleSearch(TitleSearchInfoRow(movie, originalLanguage = "cn"), emptyList())
            dao.findOriginalLanguage(movie) shouldBe "zh"
        }
    })
