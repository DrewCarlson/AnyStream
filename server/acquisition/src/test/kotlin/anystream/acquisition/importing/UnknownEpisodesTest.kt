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

import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.models.MetadataId
import anystream.models.WantedVersionRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText

class UnknownEpisodesTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        suspend fun create() = ImportFixture(db, fs).prepare()

        fun ImportFixture.write(path: String) = at(path).createParentDirectories().writeText("a video")

        suspend fun ImportFixture.find(version: WantedVersionRow? = null): Set<MetadataId> {
            val libraryId = checkNotNull(shows.libraryId)
            val title = titles.load(MetadataId("show")).shouldNotBeNull()
            val videos = releases.findVideos(libraryId, title.episodes.map { it.id })
            return UnknownEpisodes(libraries, imports, links, fs, clock).find(libraryId, version, title, videos)
        }

        test("nothing is found without the folder of the show") {
            with(create()) {
                write("/tv/Other Show/Other.Show.S01E01.mkv")
                write("/tv/Dark.Harbor.S01E01.mkv")
                find().shouldBeEmpty()
            }
        }

        test("a name with a number only counts for its episode") {
            with(create()) {
                write("/tv/Dark Harbor/Season 01/Dark.Harbor.S01E02.1080p.WEB-DL.x264-GROUP.mkv")
                find() shouldContainExactlyInAnyOrder ids("e2")
                write("/tv/Dark Harbor/Season 01/Dark Harbor - S01E02-E03.mkv")
                find() shouldContainExactlyInAnyOrder ids("e2", "e3")
            }
        }

        test("known files, extras, samples and other files don't count") {
            with(create()) {
                addPresent("/tv/Dark Harbor/Season 01/Dark Harbor - S01E01.mkv", ids("e1"))
                write("/tv/Dark Harbor/Season 01/Dark Harbor - S01E02.nfo")
                write("/tv/Dark Harbor/Season 01/Sample/sample.mkv")
                write("/tv/Dark Harbor/Trailers/Dark Harbor - Trailer.mkv")
                write("/tv/Dark Harbor/.hidden/Dark Harbor - S01E03.mkv")
                find().shouldBeEmpty()
            }
        }

        test("an unclear name counts for all episodes of its season without a file") {
            with(create()) {
                addPresent("/tv/Dark Harbor/Season 01/Dark Harbor - S01E01.mkv", ids("e1"))
                write("/tv/Dark Harbor/Season 01/recording.mkv")
                find() shouldContainExactlyInAnyOrder ids("e2", "e3")
            }
        }

        test("an unclear name in the folder of another season says nothing about this one") {
            with(create()) {
                write("/tv/Dark Harbor/Season 02/recording.mkv")
                find().shouldBeEmpty()
                write("/tv/Dark Harbor/recording.mkv")
                find() shouldContainExactlyInAnyOrder ids("e1", "e2", "e3")
            }
        }

        test("a file that was changed or is missing in the library counts") {
            with(create()) {
                val path = "/tv/Dark Harbor/Season 01/Dark Harbor - S01E01.mkv"
                addPresent(path, ids("e1"))
                write(path)
                find() shouldContainExactlyInAnyOrder ids("e1")
                db.execute("UPDATE media_link SET missing_since = 1")
                find() shouldContainExactlyInAnyOrder ids("e1")
            }
        }

        test("the folder that the version or its files have is looked at too") {
            with(create()) {
                val version = addVersion("show") { it.copy(folder = "DH") }
                write("/tv/DH/Dark Harbor - S01E03.mkv")
                find(version) shouldContainExactlyInAnyOrder ids("e3")
                addPresent("/tv/Harbor/Season 1/Dark Harbor - S01E01.mkv", ids("e1"))
                write("/tv/Harbor/Season 1/Dark Harbor - S01E02.mkv")
                find() shouldContainExactlyInAnyOrder ids("e2")
                at("/tv/Dark Harbor").createDirectories()
                find() shouldContainExactlyInAnyOrder ids("e2")
            }
        }
    })
