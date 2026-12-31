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
import anystream.models.QualityProfileId
import anystream.models.TitleSearchInfoRow
import anystream.models.api.PolicyUse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes

class PolicyAssignmentsTest :
    FunSpec({
        val db by bindTestDatabase()
        val profiles = (1..4).map { QualityProfileId("$it".padStart(24, '0')) }
        val kinds = listOf(PolicyUse.MOVIES, PolicyUse.SHOWS, PolicyUse.ANIME)

        test("every kind of title gets its own, and the one for movies is the default of older apps") {
            val dao = QualityProfileDao(db)
            val library = TestLibrary(db)
            val movie = library.addMovie("movie", hasFile = false)
            val show = library.addShow("show", mapOf(1 to 1))
            val anime = library.addMovie("anime", hasFile = false)
            db.replaceTitleSearch(TitleSearchInfoRow(anime, providerIsAnime = true), emptyList())
            dao.findAssignments() shouldBe kinds.associateWith { profiles[0] }

            dao.assign(kinds.zip(profiles.drop(1)).toMap()) shouldBe true
            dao.findDefault()?.id shouldBe profiles[1]
            dao.findForTitles(listOf(movie, show, anime)).mapValues { it.value.id } shouldBe
                mapOf(movie to profiles[1], show to profiles[2], anime to profiles[3])

            dao.assign(mapOf(PolicyUse.SECOND_SHOWS to profiles[0])) shouldBe true
            dao.findDefault()?.id shouldBe profiles[1]
            dao.setDefault(profiles[2]) shouldBe true
            dao.findAssignments() shouldBe kinds.associateWith { profiles[2] } + (PolicyUse.SECOND_SHOWS to profiles[0])
            dao.findDefault()?.id shouldBe profiles[2]

            dao.assign(mapOf(PolicyUse.SECOND_SHOWS to null)) shouldBe true
            dao.findAssignments().keys shouldBe kinds.toSet()
        }

        test("the default can change to an older policy as well as to a newer one") {
            val dao = QualityProfileDao(db)
            for (id in listOf(profiles[2], profiles[0], profiles[3], profiles[1])) {
                dao.assign(mapOf(PolicyUse.MOVIES to id)) shouldBe true
                dao.findAll().filter { it.isDefault }.map { it.id } shouldBe listOf(id)
            }
            for (id in listOf(profiles[3], profiles[0])) {
                dao.setDefault(id) shouldBe true
                dao.findAll().filter { it.isDefault }.map { it.id } shouldBe listOf(id)
            }
        }

        test("nothing changes when a profile doesn't exist") {
            val dao = QualityProfileDao(db)
            val before = dao.findAssignments()
            dao.assign(mapOf(PolicyUse.MOVIES to profiles[1], PolicyUse.SHOWS to QualityProfileId("gone"))) shouldBe false
            dao.setDefault(QualityProfileId("gone")) shouldBe false
            dao.findAssignments() shouldBe before
            dao.findDefault()?.id shouldBe profiles[0]
        }

        test("one that new titles get can't be removed") {
            val dao = QualityProfileDao(db)
            dao.assign(mapOf(PolicyUse.SECOND_MOVIES to profiles[1]))
            dao.delete(profiles[1]) shouldBe false
            dao.assign(mapOf(PolicyUse.SECOND_MOVIES to null))
            dao.delete(profiles[1]) shouldBe true
        }

        test("older files are only compared with a policy, not with a profile of an older version") {
            val dao = QualityProfileDao(db)
            dao.replaceOlderFiles(profiles[0], ACQUISITION_TIME) shouldBe false
            dao.save(dao.find(profiles[0]).shouldNotBeNull().copy(policy = "{\"items\":[]}", policySavedAt = ACQUISITION_TIME))
            dao.replaceOlderFiles(profiles[0], ACQUISITION_TIME + 1.minutes) shouldBe true
            dao.find(profiles[0]).shouldNotBeNull().run {
                policySavedAt.shouldBeNull()
                policyReplacedAt shouldBe ACQUISITION_TIME + 1.minutes
            }
        }

        test("a title with two versions counts for both, and only once for each") {
            val dao = QualityProfileDao(db)
            val library = TestLibrary(db)
            val wanted = WantedTitleDao(db)
            val movie = library.addMovie("movie", hasFile = false)
            val other = checkNotNull(library.addDirectory(MediaKind.MOVIE).libraryId)
            val first = createWantedVersion(movie, library.libraryId(MediaKind.MOVIE))
            wanted.addVersion(createWantedTitle(movie), first)
            wanted.addVersion(createWantedTitle(movie), createWantedVersion(movie, other, index = 2))
            wanted.addVersion(createWantedTitle(movie), createWantedVersion(movie, other, index = 3).copy(qualityProfileId = profiles[1]))
            dao.countTitles() shouldBe mapOf(profiles[0] to 1, profiles[1] to 1)
        }
    })
