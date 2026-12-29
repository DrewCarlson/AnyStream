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
package anystream.acquisition.wanted

import anystream.db.ACQUISITION_TIME
import anystream.db.TestLibrary
import anystream.db.TitleReleaseDateDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.bindTestDatabase
import anystream.db.createWantedItem
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.models.MediaKind
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class WantedRuleTest :
    FunSpec({
        val db by bindTestDatabase()

        test("the database has the same rule for what is wanted") {
            val library = TestLibrary(db)
            val items = WantedItemDao(db)
            val libraryId = library.libraryId(MediaKind.MOVIE)
            for (hasVersion in listOf(true, false)) {
                for ((hasItem, isRequested) in listOf(true, false).flatMap { listOf(it to true, it to false) }) {
                    val movie = library.addMovie("movie-$hasVersion-$hasItem-$isRequested", hasFile = false)
                    val version = createWantedVersion(movie, libraryId).copy(isMonitored = hasVersion)
                    val item = createWantedItem(version).copy(
                        isMonitored = hasItem,
                        nextSearchAt = ACQUISITION_TIME,
                        requestGrantedAt = ACQUISITION_TIME.takeIf { isRequested },
                    )
                    WantedTitleDao(db).add(createWantedTitle(movie), version)
                    items.save(listOf(item))
                    withClue(movie) {
                        isWanted(version, item) shouldBe (isRequested || (hasVersion && hasItem))
                        TitleReleaseDateDao(db).isAwaited(movie) shouldBe isWanted(version, item)
                        items.findDue(ACQUISITION_TIME).any { it.metadataId == movie } shouldBe isWanted(version, item)
                    }
                }
            }
        }
    })
