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

import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class NamedTitlesDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ NamedTitlesDao(db) })

        suspend fun setReady(
            file: MediaLinkId,
            time: Long,
        ) {
            MediaLinkDao(db).setLifecycleState(file, LifecycleState.READY)
            db.execute("UPDATE media_link SET first_ready_at = $time WHERE id = '$file'")
        }

        test("an episode has the name of its show") {
            library.addShow("show", mapOf(2 to 3))
            dao.find(MetadataId("show-s2e3")) shouldBe
                NamedTitle(MetadataId("show-s2e3"), MediaType.TV_EPISODE, "show-s2e3", "show", 2, 3)
            library.addMovie("movie")
            dao.find(MetadataId("movie")) shouldBe NamedTitle(MetadataId("movie"), MediaType.MOVIE, "movie", null, null, null)
            dao.find(MetadataId("unknown")).shouldBeNull()
        }

        test("only the first file of a title adds it, also when it has several episodes") {
            val movie = library.addMovie("movie", hasFile = false)
            setReady(library.addFile(movie), 100)
            setReady(library.addFile(movie), 200)
            val show = library.addShow("show", mapOf(1 to 3), hasFile = { _, _ -> false })
            val episodes = listOf(1, 2).map { MetadataId("show-s1e$it") }
            setReady(library.addFile(episodes, show), 200)
            // Not ready yet.
            library.addFile(MetadataId("show-s1e3"), show)

            suspend fun added(
                after: Long,
                until: Long,
            ) = dao.findAdded(after, until).map { it.id.value }
            added(0, 99) shouldBe emptyList()
            added(99, 100) shouldBe listOf("movie")
            added(100, 200) shouldBe listOf("show-s1e1", "show-s1e2")
            added(200, 300) shouldBe emptyList()
        }

        test("music and extras are not told as added") {
            val movie = library.addMovie("movie", hasFile = false)
            setReady(library.addExtra(movie), 100)
            library.addAlbum("album")
            db.execute("UPDATE media_link SET first_ready_at = 100")
            dao.findAdded(0, 200) shouldBe emptyList()
        }
    })
