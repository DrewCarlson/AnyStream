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

import anystream.db.tables.references.DELETED_TITLE
import anystream.db.tables.references.MEDIA_LINK
import anystream.models.Descriptor
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.WantedFileState
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.reactive.awaitFirstOrNull

class DeletedTitleDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val links by bindForTest({ MediaLinkDao(db) })
        val dao by bindForTest({ DeletedTitleDao(db) })

        fun findRemembered(): Set<String> =
            db
                .select(DELETED_TITLE.METADATA_ID)
                .from(DELETED_TITLE)
                .fetch()
                .mapTo(mutableSetOf()) { it.value1()!!.value }

        suspend fun setMissing(id: MediaLinkId) {
            db
                .update(MEDIA_LINK)
                .set(MEDIA_LINK.MISSING_SINCE, 1L)
                .where(MEDIA_LINK.ID.eq(id))
                .awaitFirstOrNull()
        }

        test("a movie counts as deleted from its last file until it has one again") {
            val movie = library.addMovie("movie", hasFile = false)
            dao.find(listOf(movie)).deleted.shouldBeEmpty()
            val files = List(2) { library.addFile(movie) }
            links.deleteById(files[0]) shouldBe true
            dao.find(listOf(movie)).deleted.shouldBeEmpty()
            links.deleteById(files[1]) shouldBe true
            repeat(2) { dao.find(listOf(movie, movie)).deleted shouldBe setOf(movie) }
            library.addFile(movie)
            dao.find(listOf(movie)).deleted.shouldBeEmpty()
            findRemembered() shouldBe setOf("movie")
        }

        test("all episodes of a file are deleted with it, and nothing for other files") {
            val show = library.addShow("show", mapOf(1 to 3), hasFile = { _, episode -> episode == 3 })
            val episodes = (1..3).map { MetadataId("show-s1e$it") }
            val video = library.addFile(episodes.take(2), show)
            val movie = library.addMovie("movie")
            val subtitle = library.addFile(movie, descriptor = Descriptor.SUBTITLE)
            links.deleteById(subtitle)
            links.deleteById(library.addExtra(movie))
            library.addAlbum("album")
            db
                .selectFrom(MEDIA_LINK)
                .where(MEDIA_LINK.MEDIA_KIND.eq(MediaKind.MUSIC))
                .fetch()
                .forEach { links.deleteById(it.id!!) }
            links.deleteById(MediaLinkId("unknown")) shouldBe false
            findRemembered().shouldBeEmpty()

            links.deleteById(video)
            findRemembered() shouldBe setOf("show-s1e1", "show-s1e2")
            dao.find(episodes).deleted shouldBe episodes.take(2).toSet()
        }

        test("a file that comes back before its record is removed isn't deleted") {
            val gone = library.addMovie("gone", hasFile = false)
            val back = library.addMovie("back", hasFile = false)
            val files = listOf(gone, back).map { library.addFile(it) }
            setMissing(files[0])
            links.deleteMissing(files) shouldBe listOf(files[0])
            findRemembered() shouldBe setOf("gone")
        }

        test("whether a missing file was deleted depends on its disk, unless it's known") {
            val movie = library.addMovie("movie", hasFile = false)
            val file = library.addFile(movie)
            setMissing(file)
            dao.find(listOf(movie)).run {
                deleted.shouldBeEmpty()
                missing shouldBe mapOf(movie to listOf("/media/$file"))
            }
            links.deleteById(library.addFile(movie))
            dao.find(listOf(movie)).run {
                deleted shouldBe setOf(movie)
                missing.shouldBeEmpty()
            }
        }

        test("a title that a wanted version remembers is deleted, except when another library has it") {
            val movie = library.addMovie("movie", hasFile = false)
            val version = createWantedVersion(movie, library.libraryId(MediaKind.MOVIE))
            WantedTitleDao(db).add(createWantedTitle(movie), version)
            WantedItemDao(db).add(listOf(createWantedItem(version).copy(fileState = WantedFileState.GONE)))
            dao.find(listOf(movie)).deleted shouldBe setOf(movie)
            library.addFile(movie, directory = library.addDirectory(MediaKind.MOVIE))
            dao.find(listOf(movie)).deleted.shouldBeEmpty()
        }

        test("neither a library folder that is taken out nor another title for the file deletes anything") {
            val movie = library.addMovie("movie", hasFile = false)
            val other = library.addMovie("other", hasFile = false)
            val file = library.addFile(movie)
            links.updateMetadataIds(MediaLinkMetadataUpdate(file, other, other))
            links.deleteByBasePath("/media")
            findRemembered().shouldBeEmpty()
            dao.find(listOf(movie, other)).deleted.shouldBeEmpty()
        }
    })
