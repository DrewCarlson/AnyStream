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
package anystream.service.imports

import anystream.db.ImportDao
import anystream.db.TestLibrary
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

class TitleMatcherTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ ImportDao(db) })

        suspend fun matcher() = TitleMatcher(dao.findTitles(), dao)

        fun movie(
            name: String = "Memento",
            ids: RemoteIds = RemoteIds(),
            path: String? = null,
        ) = RemoteMovie("remote", name, ids, path)

        fun episode(
            ids: RemoteIds = RemoteIds(),
            season: Int? = 1,
            numbers: IntRange? = 1..1,
            path: String? = null,
        ) = RemoteEpisode("episode $season $numbers", "Episode", RemoteShow("show", "Dark", ids), season, numbers, path)

        suspend fun addMovie(
            id: String,
            path: String,
        ) {
            library.addMovie(id)
            db.execute("UPDATE media_link SET file_path = ? WHERE metadata_id = ?", path, id)
        }

        test("ids decide before file names, and movies and shows have ids of their own") {
            addMovie("first", "/a/Memento.mkv")
            addMovie("second", "/b/Something.mkv")
            library.addShow("show", mapOf(1 to 1))
            db.execute("UPDATE metadata SET tmdb_id = 7 WHERE id IN ('second', 'show')")
            db.execute("UPDATE metadata SET imdb_id = 'tt1' WHERE id = 'first'")
            val matcher = matcher()

            matcher.find(movie(ids = RemoteIds(tmdb = 7), path = "/x/Memento.mkv")) shouldBe listOf(MetadataId("second"))
            matcher.find(movie(ids = RemoteIds(tmdb = 8, imdb = "tt1"))) shouldBe listOf(MetadataId("first"))
            matcher.find(RemoteShow("s", "Dark", RemoteIds(tmdb = 7))) shouldBe listOf(MetadataId("show"))
            matcher.find(movie(ids = RemoteIds(tmdb = 9))).shouldBeEmpty()
        }

        test("a file name has to be certain") {
            addMovie("memento", "/media/films/Memento.2000.mkv")
            addMovie("generic", "/media/Alien (1979)/movie.mkv")
            addMovie("double 1", "/media/one/Heat.mkv")
            addMovie("double 2", "/media/two/Heat.mkv")
            val matcher = matcher()

            matcher.find(movie(path = "D:\\Movies\\memento.2000.mkv")) shouldBe listOf(MetadataId("memento"))
            matcher.find(movie("Alien", path = "/x/Alien (1979)/movie.mkv")) shouldBe listOf(MetadataId("generic"))
            matcher.find(movie("Aliens", path = "/x/Aliens (1986)/movie.mkv")).shouldBeEmpty()
            matcher.find(movie("Heat", path = "/x/Heat.mkv")).shouldBeEmpty()
            matcher.find(movie("Heat", path = "/x/two/Heat.mkv")) shouldBe listOf(MetadataId("double 2"))
            matcher.find(movie("Memento", path = "/x/Memento.mkv")).shouldBeEmpty()
        }

        test("another title with the same name is not found by its file") {
            addMovie("dune", "/media/Dune (2021)/Dune.mkv")
            db.execute("UPDATE metadata SET tmdb_id = 438631 WHERE id = 'dune'")
            val matcher = matcher()
            val dune = listOf(MetadataId("dune"))

            matcher.find(movie("Dune", path = "/x/Dune (1984)/Dune.mkv", ids = RemoteIds(tmdb = 841))).shouldBeEmpty()
            matcher.find(movie("Dune", path = "/x/Dune/Dune.mkv", ids = RemoteIds(imdb = "tt1160419"))) shouldBe dune
            // The same file, one of the servers took it for something else.
            matcher.find(movie("Dune", path = "/x/Dune (2021)/Dune.mkv", ids = RemoteIds(tmdb = 841))) shouldBe dune
        }

        test("discs are found by the folder around them") {
            addMovie("dune", "/media/Dune (2021)/BDMV")
            addMovie("alien", "/media/Alien (1979)/VIDEO_TS")
            addMovie("mounted", "/BDMV")
            val matcher = matcher()

            matcher.find(movie("Dune", path = "/x/Dune (2021)")) shouldBe listOf(MetadataId("dune"))
            matcher.find(movie("Alien", path = "D:\\Alien (1979)\\VIDEO_TS")) shouldBe listOf(MetadataId("alien"))
            matcher.find(movie("Heat", path = "/x/Heat (1995)/BDMV")).shouldBeEmpty()
            matcher.find(movie("Heat", path = "/BDMV")).shouldBeEmpty()
        }

        test("episodes are found by their numbers in the show") {
            library.addShow("dark", mapOf(1 to 3))
            db.execute("UPDATE metadata SET tmdb_id = 7 WHERE id = 'dark'")
            val matcher = matcher()
            val ids = RemoteIds(tmdb = 7)
            matcher.find(episode(ids, numbers = 2..3)) shouldBe listOf("dark-s1e2", "dark-s1e3").map(::MetadataId)
            matcher.find(episode(ids, season = 2)).shouldBeEmpty()
            matcher.find(episode(ids, season = null)).shouldBeEmpty()
            matcher.find(episode(ids, numbers = null)).shouldBeEmpty()
        }

        test("the file of an episode finds the show, but not the episode") {
            library.addShow("dark", mapOf(1 to 2))
            db.execute("UPDATE media_link SET file_path = '/tv/Dark/Season 1/S01E01.mkv' WHERE metadata_id = 'dark-s1e1'")
            val matcher = matcher()
            matcher.find(episode(path = "/x/Other/Season 1/S01E01.mkv")).shouldBeEmpty()
            matcher.isKnown(RemoteShow("show", "Dark", RemoteIds())) shouldBe false
            matcher.find(episode(numbers = 2..2, path = "/x/Dark/Season 1/S01E01.mkv")) shouldBe listOf(MetadataId("dark-s1e2"))
            // From now on, the show is known.
            matcher.find(episode()) shouldBe listOf(MetadataId("dark-s1e1"))
        }
    })
