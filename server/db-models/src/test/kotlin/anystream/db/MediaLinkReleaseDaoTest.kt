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
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.ReleaseOrigin
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class MediaLinkReleaseDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        test("the present videos of a title are found with all their episodes") {
            val library = TestLibrary(db)
            val dao = MediaLinkReleaseDao(db)
            val show = library.addShow("show", mapOf(1 to 3), hasFile = { _, _ -> false })
            val first = MetadataId("show-s1e1")
            val second = MetadataId("show-s1e2")
            val both = library.addFile(listOf(first, second), show)
            val single = library.addFile(second, show)
            library.addExtra(show)
            val libraryId = library.libraryId(MediaKind.TV)

            val release = MediaLinkReleaseRow(both, releaseTitle = "Release", origin = ReleaseOrigin.IMPORTED, tier = 1)
            dao.save(release)
            dao.save(release.copy(tier = 0))
            dao.find(both)?.tier shouldBe 0

            val found = dao.findVideos(libraryId, listOf(second))
            found.map { it.link.id to it.titleIds } shouldContainExactlyInAnyOrder
                listOf(both to setOf(first, second), single to setOf(second))
            found.single { it.link.id == single }.release.shouldBeNull()
            dao.findVideos(libraryId, listOf(MetadataId("show-s1e3"))).shouldBeEmpty()
            dao.findVideos(library.libraryId(MediaKind.MOVIE), listOf(second)).shouldBeEmpty()

            db.execute("UPDATE media_link SET missing_since = 1 WHERE id = ?", both.value)
            dao.findVideos(libraryId, listOf(first)).shouldBeEmpty()
        }

        test("a show can have more episodes than fit into one query") {
            val library = TestLibrary(db)
            val dao = MediaLinkReleaseDao(db)
            val show = library.addShow("show", mapOf(1 to 1_200), hasFile = { _, _ -> false })
            val episodes = (1..1_200).map { MetadataId("show-s1e$it") }
            val last = library.addFile(episodes.last(), show)
            // Its episodes are in different queries.
            val both = library.addFile(listOf(episodes.first(), episodes[1_100]), show)
            dao.findVideos(library.libraryId(MediaKind.TV), episodes).map { it.link.id } shouldContainExactlyInAnyOrder listOf(last, both)
        }
    })
