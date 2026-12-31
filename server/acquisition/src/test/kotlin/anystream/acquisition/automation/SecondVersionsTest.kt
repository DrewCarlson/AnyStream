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
package anystream.acquisition.automation

import anystream.acquisition.decision.PolicyType
import anystream.acquisition.decision.includedProfiles
import anystream.acquisition.decision.item
import anystream.acquisition.decision.profile
import anystream.acquisition.decision.withPolicy
import anystream.acquisition.release.Resolution
import anystream.acquisition.wanted.createSecondVersion
import anystream.acquisition.wanted.toRow
import anystream.db.QualityProfileDao
import anystream.db.TEST_PROFILE
import anystream.db.UserAccessDao
import anystream.db.bindTestDatabase
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.RequestState
import anystream.models.WantedFileState
import anystream.models.WantedVersionRow
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyUse
import anystream.models.api.ReleasePolicy
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

private const val RIVER_4K = "Quiet.River.2026.2160p.WEB-DL.x265-GROUP"
private val IN_4K = QualityProfileId("000000000000000000000002")

class SecondVersionsTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun AutomationFixture.versions(): List<WantedVersionRow> =
            tracking.wantedDao
                .find(MetadataId(RIVER))
                .shouldNotBeNull()
                .versions
                .sortedBy { it.createdAt }

        test("a second version is like the first one, except for its policy and its name") {
            val profiles = QualityProfileDao(db)
            val first = createWantedVersion(MetadataId("movie"), LibraryId("movies")).copy(folder = "Movie", label = "Usual")
            profiles.createSecondVersion(first, isShow = false).shouldBeNull()
            profiles.assign(mapOf(PolicyUse.SECOND_MOVIES to IN_4K))
            profiles.createSecondVersion(first, isShow = true).shouldBeNull()
            profiles.createSecondVersion(first.copy(qualityProfileId = IN_4K), isShow = false).shouldBeNull()
            profiles.createSecondVersion(first, isShow = false).shouldNotBeNull().run {
                label shouldBe "4K"
                qualityProfileId shouldBe IN_4K
                followsId shouldBe first.id
                folder.shouldBeNull()
                isMonitored shouldBe first.isMonitored
                (createdAt > first.createdAt) shouldBe true
            }
        }

        test("a requested movie is downloaded in both") {
            AutomationFixture(db).setUp().run {
                QualityProfileDao(db).assign(mapOf(PolicyUse.SECOND_MOVIES to IN_4K))
                val site = addSite()
                site.publish(RIVER_1080, 1)
                site.publish(RIVER_4K, 2)
                addTitle()
                requests.askAndApprove(RIVER)
                versions().map { it.qualityProfileId to it.isMonitored } shouldBe listOf(TEST_PROFILE to false, IN_4K to false)
                advance(5.hours)
                findDownloads().map { it.releaseTitle } shouldContainExactlyInAnyOrder listOf(RIVER_1080, RIVER_4K)
            }
        }

        test("a second one that would take less isn't the same as the first one") {
            AutomationFixture(db).setUp().run {
                QualityProfileDao(db).assign(mapOf(PolicyUse.SECOND_MOVIES to IN_4K))
                val site = addSite()
                site.publish(RIVER_1080, 1)
                addTitle()
                requests.askAndApprove(RIVER)
                advance(2.days)
                findDownloads().map { it.versionId to it.releaseTitle } shouldBe listOf(versions().first().id to RIVER_1080)
                site.publish(RIVER_4K, 2)
                advance(2.days)
                findDownloads().map { it.versionId to it.releaseTitle } shouldContainExactlyInAnyOrder
                    versions().map { it.id }.zip(listOf(RIVER_1080, RIVER_4K))
            }
        }

        test("the second one is still looked for when the first one is there, until it's turned off") {
            AutomationFixture(db).setUp().run {
                val policy = ReleasePolicy(listOf(item(PolicyType.PICTURE, "2160p")))
                val profiles = QualityProfileDao(db)
                profiles.save(profile.copy(id = IN_4K, isDefault = false).withPolicy(policy, savedAt = null).toRow())
                profiles.assign(mapOf(PolicyUse.SECOND_MOVIES to IN_4K))
                val site = addSite()
                site.publish(RIVER_1080, 1)
                addTitle()
                requests.askAndApprove(RIVER)
                onDownload = { importMovie(it) }
                advance(2.hours)
                findDownloaded() shouldBe listOf(RIVER_1080)
                requests.follow()
                val (first, second) = versions()
                item(first).requestGrantedAt.shouldBeNull()
                item(second).requestGrantedAt.shouldNotBeNull()

                tracking.wantedDao.setMonitored(listOf(second.id), false, now)
                item(second).requestGrantedAt.shouldBeNull()
                site.publish(RIVER_4K, 2)
                advance(10.days)
                findDownloaded() shouldBe listOf(RIVER_1080)
            }
        }

        test("the first one is still looked for when the second one came first") {
            AutomationFixture(db).setUp().run {
                val policy = ReleasePolicy(listOf(item(PolicyType.PICTURE, "2160p")))
                val profiles = QualityProfileDao(db)
                profiles.save(profile.copy(id = IN_4K, isDefault = false).withPolicy(policy, savedAt = null).toRow())
                profiles.assign(mapOf(PolicyUse.SECOND_MOVIES to IN_4K))
                val site = addSite()
                site.publish(RIVER_4K, 2)
                addTitle()
                requests.askAndApprove(RIVER)
                onDownload = { if (it.releaseTitle == RIVER_4K) importMovie(it) }
                advance(2.hours)
                requests.follow()
                findDownloaded() shouldBe listOf(RIVER_4K)
                site.publish(RIVER_1080, 1)
                advance(2.days)
                findDownloaded() shouldBe listOf(RIVER_4K, RIVER_1080)
            }
        }

        for (isFirstHere in listOf(true, false)) {
            test("a movie that is deleted doesn't come back in its other version, first one here: $isFirstHere") {
                AutomationFixture(db).setUp().run {
                    val policy = ReleasePolicy(listOf(item(PolicyType.PICTURE, "2160p")))
                    val profiles = QualityProfileDao(db)
                    profiles.save(profile.copy(id = IN_4K, isDefault = false).withPolicy(policy, savedAt = null).toRow())
                    profiles.assign(mapOf(PolicyUse.SECOND_MOVIES to IN_4K))
                    val (here, other) = listOf(RIVER_1080, RIVER_4K).let { if (isFirstHere) it else it.reversed() }
                    val site = addSite()
                    site.publish(here, 1)
                    addTitle()
                    val id = requests.askAndApprove(RIVER).id!!
                    onDownload = { importMovie(it) }
                    advance(2.hours)
                    findDownloaded() shouldBe listOf(here)
                    requests.follow()
                    // The server also counts the file of the second one.
                    val states = setOf(RequestState.STARTING, RequestState.APPROVED)
                    requests.dao.move(listOf(id), states, now) { it.copy(state = RequestState.APPROVED, readyAt = now) }
                    requests.request(id).readyAt.shouldNotBeNull()
                    val (first, second) = versions()
                    val missing = if (isFirstHere) second else first
                    item(missing).requestGrantedAt.shouldNotBeNull()

                    advance(1.days)
                    // The server doesn't know it yet when it looks for the other one.
                    deleteMovie(isNoticed = false)
                    site.publish(other, 2)
                    advance(10.days)
                    findDownloaded() shouldBe listOf(here)
                    item(missing).requestGrantedAt.shouldBeNull()

                    requests.askAndApprove(RIVER, user = "another")
                    advance(1.days)
                    findDownloaded().drop(1) shouldContain RIVER_1080
                }
            }
        }

        test("only a policy that states a picture is there for a better one") {
            fun bestOf(vararg items: PolicyItem) = profile.withPolicy(ReleasePolicy(items.toList()), savedAt = null).bestResolution
            val language = item(PolicyType.LANGUAGE, "deu")
            bestOf(language).shouldBeNull()
            bestOf(item(PolicyType.PICTURE, "2160p", points = 0), language).shouldBeNull()
            bestOf(item(PolicyType.PICTURE, "!2160p"), language).shouldBeNull()
            bestOf(item(PolicyType.PICTURE, "1080p", "2160p")) shouldBe Resolution.P1080
            bestOf(item(PolicyType.PICTURE, "2160p", "1080p"), language) shouldBe Resolution.P2160

            fun included(name: String) = includedProfiles.single { it.name == name }.bestResolution
            included("Any").shouldBeNull()
            included("4K") shouldBe Resolution.P2160
        }

        for (isDeleted in listOf(true, false)) {
            test("the second version leaves the picture of the first one alone, unless that was deleted: $isDeleted") {
                AutomationFixture(db).setUp().run {
                    val site = addSite()
                    val first = addMovie()
                    if (isDeleted) {
                        site.publish(RIVER_1080, 1)
                        advance(2.hours)
                        importMovie(findDownloads().single())
                        deleteMovie()
                        item(first).fileState shouldBe WantedFileState.GONE
                        site.remove(RIVER_1080)
                    }
                    val second = createWantedVersion(first.metadataId, first.libraryId, 2)
                        .copy(qualityProfileId = IN_4K, isMonitored = true, createdAt = now + 1.hours, monitoredAt = now)
                    tracking.wantedDao.addVersion(createWantedTitle(first.metadataId), second)
                    items.refresh(listOf(first.metadataId))
                    site.publish("Quiet.River.2026.1080p.WEB-DL.x264-SECOND", 2)
                    advance(2.days)
                    findDownloads().map { it.versionId }.count { it == second.id } shouldBe if (isDeleted) 1 else 0
                }
            }
        }

        test("two versions never have the same quality because of a request") {
            AutomationFixture(db).setUp().run {
                QualityProfileDao(db).assign(mapOf(PolicyUse.SECOND_MOVIES to IN_4K))
                val site = addSite()
                addTitle()
                val id = requests.ask(RIVER).id!!
                requests.prepare(id)
                versions().map { it.qualityProfileId } shouldBe listOf(TEST_PROFILE, IN_4K)
                requests.decide(id)
                requests.downloads.prepare(setOf(id), MetadataId(RIVER), tracking.library.libraryId(MediaKind.MOVIE), IN_4K)
                requests.downloads.grant(id)
                versions().map { it.qualityProfileId to it.isMonitored } shouldBe listOf(IN_4K to false, IN_4K to false)
                versions().map { item(it).requestGrantedAt != null } shouldBe listOf(true, false)
                site.publish(RIVER_4K, 1)
                advance(2.days)
                findDownloaded() shouldBe listOf(RIVER_4K)
            }
        }

        test("a quality that was only tried doesn't lose the second version") {
            AutomationFixture(db).setUp().run {
                QualityProfileDao(db).assign(mapOf(PolicyUse.SECOND_MOVIES to IN_4K))
                val site = addSite()
                addTitle()
                val id = requests.ask(RIVER).id!!
                val movies = tracking.library.libraryId(MediaKind.MOVIE)
                requests.prepare(id)
                requests.downloads.prepare(setOf(id), MetadataId(RIVER), movies, IN_4K)
                versions().map { it.qualityProfileId } shouldBe listOf(IN_4K, IN_4K)
                requests.decide(id)
                requests.downloads.prepare(setOf(id), MetadataId(RIVER), movies, TEST_PROFILE)
                requests.downloads.grant(id)
                versions().map { it.qualityProfileId } shouldBe listOf(TEST_PROFILE, IN_4K)
                versions().forEach { item(it).requestGrantedAt.shouldNotBeNull() }
                site.publish(RIVER_1080, 1)
                site.publish(RIVER_4K, 2)
                advance(1.days)
                findDownloads().map { it.releaseTitle } shouldContainExactlyInAnyOrder listOf(RIVER_1080, RIVER_4K)
            }
        }

        test("a request for a quality that is looked for already doesn't download it twice") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val first = addMovie { it.copy(isMonitored = false) }
                val second = createWantedVersion(first.metadataId, first.libraryId, 2)
                    .copy(qualityProfileId = IN_4K, followsId = first.id, isMonitored = true, createdAt = now + 1.hours, monitoredAt = now)
                tracking.wantedDao.addVersion(createWantedTitle(first.metadataId), second)
                items.refresh(listOf(first.metadataId))
                val id = requests.ask(RIVER).id!!

                suspend fun prepare(profile: QualityProfileId) =
                    requests.downloads
                        .prepare(setOf(id), first.metadataId, first.libraryId, profile)
                        .single()
                        .versionId
                prepare(IN_4K) shouldBe second.id
                prepare(TEST_PROFILE) shouldBe first.id
                requests.decide(id)
                // Approving prepares it again.
                repeat(2) { prepare(IN_4K) shouldBe second.id }
                requests.downloads.grant(id)
                versions().map { it.qualityProfileId } shouldBe listOf(TEST_PROFILE, IN_4K)
                item(first).requestGrantedAt.shouldBeNull()
                site.publish(RIVER_1080, 1)
                site.publish(RIVER_4K, 2)
                advance(2.days)
                findDownloads().map { it.versionId to it.releaseTitle } shouldBe listOf(second.id to RIVER_4K)
            }
        }

        test("a request stays where its second version loads") {
            AutomationFixture(db).setUp().run {
                val policy = ReleasePolicy(listOf(item(PolicyType.PICTURE, "2160p")))
                val profiles = QualityProfileDao(db)
                profiles.save(profile.copy(id = IN_4K, isDefault = false).withPolicy(policy, savedAt = null).toRow())
                profiles.assign(mapOf(PolicyUse.SECOND_MOVIES to IN_4K))
                addSite().publish(RIVER_4K, 1)
                addTitle()
                val request = requests.askAndApprove(RIVER)
                requests.downloads.isLoading(request.versionId!!) shouldBe false
                advance(2.hours)
                findDownloads().map { it.versionId } shouldBe listOf(versions().last().id)
                requests.downloads.isLoading(request.versionId!!) shouldBe true
                requests.downloads.canChooseQuality(request.versionId!!) shouldBe false
                val other = tracking.library
                    .addDirectory(MediaKind.MOVIE)
                    .libraryId
                    .shouldNotBeNull()
                requests.downloads.prepare(setOf(request.id!!), MetadataId(RIVER), other, null).shouldBeEmpty()
            }
        }

        test("the second one doesn't come anymore once the user can't have the movie") {
            AutomationFixture(db).setUp().run {
                val policy = ReleasePolicy(listOf(item(PolicyType.PICTURE, "2160p")))
                val profiles = QualityProfileDao(db)
                profiles.save(profile.copy(id = IN_4K, isDefault = false).withPolicy(policy, savedAt = null).toRow())
                profiles.assign(mapOf(PolicyUse.SECOND_MOVIES to IN_4K))
                val site = addSite()
                site.publish(RIVER_1080, 1)
                addTitle()
                requests.askAndApprove(RIVER)
                onDownload = { importMovie(it) }
                advance(2.hours)
                requests.follow()
                item(versions().last()).requestGrantedAt.shouldNotBeNull()

                val access = ContentAccess(setOf(tracking.library.libraryId(MediaKind.TV)))
                UserAccessDao(db).save(requests.user("user"), access)
                site.publish(RIVER_4K, 2)
                advance(5.days)
                findDownloaded() shouldBe listOf(RIVER_1080)
                item(versions().last()).requestGrantedAt.shouldBeNull()
            }
        }

        test("a requested season is downloaded in both, and in none after it was denied") {
            QualityProfileDao(db).assign(mapOf(PolicyUse.SECOND_SHOWS to IN_4K))
            ShowSimulation(db).setUp().run {
                val site = addSite()
                val aired = List(2) { now - 90.days }
                for (isDenied in listOf(false, true)) {
                    val id = "show$isDenied"
                    val name = if (isDenied) "Short Show" else "Long Show"
                    val showId = addTitle(id, name, mapOf(1 to aired, 2 to aired))
                    val request = base.requests.askAndApprove(id, season = 1, kind = MediaKind.TV)
                    if (isDenied) base.requests.deny(request.id!!)
                    val dots = name.replace(' ', '.')
                    listOf("1080p", "2160p").forEach { picture ->
                        (1..2).forEach { site.publishShow("$dots.S0$it.$picture.WEB-DL.x264-GROUP", episodes = 2) }
                    }
                    live(4)
                    val versions = base.tracking.wantedDao
                        .find(showId)
                        .shouldNotBeNull()
                        .versions
                    versions.map { it.qualityProfileId } shouldBe listOf(TEST_PROFILE, IN_4K)
                    versions.forEach { findDownloaded(it) shouldBe if (isDenied) emptyList() else listOf("s1e1", "s1e2") }
                }
            }
        }

        test("nothing is downloaded for the second one either when a request is denied") {
            AutomationFixture(db).setUp().run {
                QualityProfileDao(db).assign(mapOf(PolicyUse.SECOND_MOVIES to IN_4K))
                val site = addSite()
                addTitle()
                val request = requests.askAndApprove(RIVER)
                requests.deny(request.id!!)
                site.publish(RIVER_1080, 1)
                site.publish(RIVER_4K, 2)
                advance(5.days)
                findDownloads().shouldBeEmpty()
            }
        }

        test("a title that is wanted already gets no second one") {
            AutomationFixture(db).setUp().run {
                addMovie()
                QualityProfileDao(db).assign(mapOf(PolicyUse.SECOND_MOVIES to IN_4K))
                requests.askAndApprove(RIVER, kind = MediaKind.MOVIE)
                versions().map { it.qualityProfileId } shouldBe listOf(TEST_PROFILE)
            }
        }
    })
