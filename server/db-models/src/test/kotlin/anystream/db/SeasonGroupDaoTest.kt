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

import anystream.models.AvailabilityBasis
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.ReleaseGroupStatsRow
import anystream.models.ReleaseOrigin
import anystream.models.SeasonGroupRow
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

class SeasonGroupDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        test("what a person has chosen isn't changed by what the server learns, and goes with the version") {
            val library = TestLibrary(db)
            val show = library.addShow("show", mapOf(1 to 1), hasFile = { _, _ -> false })
            val version = createWantedVersion(show, library.libraryId(MediaKind.TV))
            val wanted = WantedTitleDao(db)
            wanted.add(createWantedTitle(show), version)
            val dao = SeasonGroupDao(db)

            fun row(
                group: String,
                isChosen: Boolean = false,
                order: String = "",
                hours: Int = 0,
            ) = SeasonGroupRow(version.id, 1, order, group, isChosen, episodeId = MetadataId("show-s1e1"), ACQUISITION_TIME + hours.hours)

            suspend fun find(order: String = "") = dao.findAll(listOf(version.id)).single { it.episodeOrder == order }
            dao.learn(listOf(row("FOX")))
            find() shouldBe row("FOX")
            dao.learn(listOf(row("OWL", hours = -1)))
            find() shouldBe row("FOX")
            dao.learn(listOf(row("OWL", hours = 1)))
            find() shouldBe row("OWL", hours = 1)
            dao.choose(row("LYNX", isChosen = true))
            dao.learn(listOf(row("OWL", hours = 2)))
            find() shouldBe row("LYNX", isChosen = true)
            dao.learn(listOf(row("OWL", order = "dvd", hours = -5)))
            find("dvd") shouldBe row("OWL", order = "dvd", hours = -5)
            // The choice for the usual order is still there when the show goes back to it.
            find() shouldBe row("LYNX", isChosen = true)
            dao.choose(row("FOX", isChosen = true, order = "dvd"))
            dao.learn(listOf(row("OWL", order = "dvd", hours = 5)))
            find("dvd") shouldBe row("FOX", isChosen = true, order = "dvd")
            find() shouldBe row("LYNX", isChosen = true)
            wanted.delete(show)
            dao.findAll(listOf(version.id)).shouldBeEmpty()
        }

        test("statistics of many groups are changed at once, and rare groups are forgotten") {
            val dao = ReleaseGroupStatsDao(db)

            fun row(
                key: String,
                count: Int,
                days: Int = 0,
            ) = ReleaseGroupStatsRow(key, key.uppercase(), count, "{}", "[]", ACQUISITION_TIME + days.days)
            val counts = mapOf("fox" to 9, "owl" to 1, "lynx" to 5)
            dao.update(counts.keys) { key, present ->
                present.shouldBeNull()
                row(key, counts.getValue(key))
            }
            dao.findAll(counts.keys).associate { it.groupKey to it.releaseCount } shouldBe counts
            dao.update(setOf("fox")) { key, present -> row(key, present.shouldNotBeNull().releaseCount + 1, days = 70) }
            dao.find("fox") shouldBe row("fox", 10, days = 70)
            dao.findAll(counts.keys).map { it.groupKey }.toSet() shouldBe setOf("fox", "lynx")
        }

        test("files whose time to be replaced is over are only found once") {
            val library = TestLibrary(db)
            val movie = library.addMovie("movie")
            val version = createWantedVersion(movie, library.libraryId(MediaKind.MOVIE))
            WantedTitleDao(db).add(createWantedTitle(movie), version)
            val dao = WantedItemDao(db)
            dao.save(
                listOf(
                    WantedItemRow(
                        versionId = version.id,
                        metadataId = movie,
                        fileState = WantedFileState.BELOW_TARGET,
                        availabilityBasis = AvailabilityBasis.HOME_RELEASE,
                        keepsFile = false,
                        improvesUntil = ACQUISITION_TIME,
                    ),
                ),
            )
            val link = MediaLinkReleaseDao(db)
                .findVideos(version.libraryId, listOf(movie))
                .single()
                .link.id
            MediaLinkReleaseDao(db).save(releaseOf(link, version.id))
            dao.findImprovableSince(ACQUISITION_TIME) shouldBe setOf(movie)
            dao.findImprovableSince(ACQUISITION_TIME + 1.hours).shouldBeEmpty()
            val titles = WantedTitleDao(db)
            titles.setReplacesOwnFiles(movie, true, ACQUISITION_TIME + 2.hours)
            dao.findImprovableSince(ACQUISITION_TIME + 1.hours) shouldBe setOf(movie)
            dao.findImprovableSince(ACQUISITION_TIME + 3.hours).shouldBeEmpty()
            titles.setReplacesOwnFiles(movie, false)
            dao.findImprovableSince(ACQUISITION_TIME + 1.hours).shouldBeEmpty()
            dao.takeImproved(ACQUISITION_TIME - 1.hours).shouldBeEmpty()
            dao.takeImproved(ACQUISITION_TIME) shouldBe setOf(movie)
            dao.takeImproved(ACQUISITION_TIME).shouldBeEmpty()
            dao.findImprovableSince(ACQUISITION_TIME).shouldBeEmpty()
        }
    })

private fun releaseOf(
    link: MediaLinkId,
    version: WantedVersionId,
) = MediaLinkReleaseRow(mediaLinkId = link, versionId = version, origin = ReleaseOrigin.IMPORTED, importedAt = ACQUISITION_TIME)
