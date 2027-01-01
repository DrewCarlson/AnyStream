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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.decision.PolicyType
import anystream.acquisition.decision.item
import anystream.acquisition.decision.nameOf
import anystream.acquisition.decision.withPolicy
import anystream.acquisition.importing.createStream
import anystream.acquisition.wanted.SeasonGroupChoices
import anystream.acquisition.wanted.SeasonGroups
import anystream.acquisition.wanted.toProfile
import anystream.acquisition.wanted.toRow
import anystream.db.AcquisitionDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.QualityProfileDao
import anystream.db.RecycledFileDao
import anystream.db.TEST_PROFILE
import anystream.db.bindTestDatabase
import anystream.db.createAcquisitionFile
import anystream.db.createRecycledFile
import anystream.db.tables.references.ACQUISITION
import anystream.db.tables.references.METADATA
import anystream.models.AcquisitionReplacedFileRow
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.WantedFileState
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionProblem
import anystream.models.api.EpisodeGroup
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy
import anystream.models.api.SeasonGroup
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

private val DATES = List(4) { START_OF_DAY + (1 + it * 7).days }

class SeasonGroupChoicesTest :
    FunSpec({
        val db by bindTestDatabase()

        class Fixture(
            val show: ShowSimulation,
            val site: TimelineSite,
            val version: WantedVersionRow,
        ) {
            val choices = show.base.let { base ->
                SeasonGroupChoices(
                    groups = SeasonGroups(base.seasonGroupDao, base.tracking.wantedDao),
                    statistics = base.statistics,
                    wantedDao = base.tracking.wantedDao,
                    itemDao = base.itemDao,
                    releaseDao = MediaLinkReleaseDao(db),
                    profileDao = QualityProfileDao(db),
                    searchDao = base.searchDao,
                    acquisitionDao = AcquisitionDao(db),
                    recycledDao = RecycledFileDao(db),
                    wantedItems = base.items,
                    downloads = base.downloads,
                    clock = base.clock,
                )
            }

            fun publish(
                number: Int,
                group: String,
                after: Int = 120,
            ) = with(show) { site.publishShow(version, "S01E0$number", DATES[number - 1] + after.minutes, group = group) }

            suspend fun find(): SeasonGroup =
                choices
                    .find(version.metadataId, 1, ContentAccess.All)
                    .versions
                    .single()
                    .group

            suspend fun downloads(): List<String> =
                show
                    .findDownloads(
                        version,
                    ).map { it.releaseTitle.substringAfter("S01E0").take(1) + it.releaseTitle.substringAfterLast('-') }
        }

        suspend fun prepare(
            followsGroup: Boolean = true,
            missing: PolicyMissing = PolicyMissing.WAIT,
        ): Fixture {
            val profiles = QualityProfileDao(db)
            val profile = profiles.find(TEST_PROFILE).shouldNotBeNull().toProfile()
            val picture = item(PolicyType.PICTURE, "1080p", "720p", missing = PolicyMissing.REPLACE_LATER)
            val group = item(PolicyType.GROUP_BEFORE, "same", "other", points = 5, missing = missing)
            val policy = ReleasePolicy(if (followsGroup) listOf(picture, group) else listOf(picture), waitMinutes = 120)
            profiles.save(profile.withPolicy(policy, savedAt = null).toRow())
            val show = ShowSimulation(db).setUp()
            return Fixture(show, show.addSite(), show.addShow("show", "Weekly Show", mapOf(1 to DATES)))
        }

        fun EpisodeGroup.describe() = listOf(episodeId.value.takeLast(2), group, waitsForGroup, searchesUntil != null)

        test("people see the group of a season, who made each file, and what is still looked for") {
            prepare().run {
                find().run {
                    group.shouldBeNull()
                    episodes.shouldBeEmpty()
                }
                publish(1, "FOX")
                publish(2, "OWL")
                publish(3, "LYNX")
                show.base.advanceTo(DATES[1] + 3.hours)
                find().run {
                    group shouldBe "FOX"
                    isChosen shouldBe false
                    learnedFromEpisode shouldBe 1
                    episodes.map { it.describe() } shouldBe listOf(listOf("e1", "FOX", false, false), listOf("e2", null, true, false))
                    otherGroups shouldContain "OWL"
                }
                show.base.advanceTo(DATES[1] + 9.hours)
                find().episodes.last().run {
                    describe() shouldBe listOf("e2", "OWL", false, true)
                    replacedAt.shouldBeNull()
                }
            }
        }

        test("the group that was replaced is shown, and when releases of the group usually come") {
            prepare().run {
                publish(1, "FOX")
                publish(2, "OWL")
                publish(2, "FOX", after = 1_440)
                publish(3, "FOX", after = 180)
                show.base.advanceTo(DATES[1] + 20.hours)
                val files = MediaLinkReleaseDao(db)
                val episode = MetadataId("show-s1e2")

                suspend fun findFile() = files.findVideos(version.libraryId, listOf(episode)).single()
                val old = findFile()
                show.base.advanceTo(DATES[1] + 40.hours)
                // Like the import does it when it moves the old file.
                val recycled = createRecycledFile("old", version.libraryId, episode)
                    .copy(release = Json.encodeToString(MediaLinkReleaseRow.serializer(), old.release.shouldNotBeNull()))
                RecycledFileDao(db).insert(recycled)
                val dao = AcquisitionDao(db)
                val id = findFile().release?.acquisitionId.shouldNotBeNull()
                dao.saveFiles(id, listOf(createAcquisitionFile(id, 0)))
                dao.addReplaced(listOf(AcquisitionReplacedFileRow(id, old.link.id, 0, recycledId = null, isDone = false)))
                dao.finishReplaced(id, old.link.id, recycled.id)
                show.live(8)
                find().run {
                    episodes.single { it.episodeId == episode }.run {
                        group shouldBe "FOX"
                        replacedGroup shouldBe "OWL"
                        replacedAt.shouldNotBeNull()
                    }
                    episodes.first().replacedGroup.shouldBeNull()
                    usualDelayMinutes shouldBe 180
                }
            }
        }

        test("people see whether anything is still downloaded") {
            prepare().run {
                suspend fun findVersion() = choices.find(version.metadataId, 1, ContentAccess.All).versions.single()
                db.execute("UPDATE metadata SET show_status = 'ENDED' WHERE id = 'show'")
                (1..3).forEach { publish(it, "FOX") }
                show.base.advanceTo(DATES[2] + 10.hours)
                findVersion().run {
                    isMonitored shouldBe true
                    group.isComplete shouldBe false
                }
                publish(4, "FOX")
                show.base.advanceTo(DATES[3] + 10.hours)
                findVersion().group.isComplete shouldBe true
                db.execute("UPDATE metadata SET show_status = 'CONTINUING' WHERE id = 'show'")
                findVersion().group.isComplete shouldBe false
                db.execute("UPDATE wanted_version SET is_monitored = 0")
                findVersion().isMonitored shouldBe false
            }
        }

        test("groups of other titles aren't offered") {
            prepare().run {
                publish(1, "FOX")
                publish(2, "OWL")
                repeat(9) { show.base.statistics.add(nameOf("Other.Show.S01E0$it.1080p.WEB-DL.H.264-LYNX")) }
                show.base.statistics.save()
                show.base.advanceTo(DATES[1] + 3.hours)
                find().otherGroups shouldBe listOf("OWL")
            }
        }

        test("a choice counts at once for what waits, and for nothing that is there") {
            prepare().run {
                publish(1, "FOX")
                publish(2, "OWL")
                publish(2, "LYNX", after = 125)
                show.base.advanceTo(DATES[1] + 2.hours + 30.minutes)
                downloads() shouldBe listOf("1FOX")
                choices.choose(version.id, 1, "LYNX", ContentAccess.All)
                show.base.advance(20.minutes)
                downloads() shouldBe listOf("1FOX", "2LYNX")
                show.live(20)
                downloads() shouldBe listOf("1FOX", "2LYNX")
                find().run {
                    group shouldBe "LYNX"
                    isChosen shouldBe true
                    learnedFromEpisode.shouldBeNull()
                }
            }
        }

        test("without a choice, the next download decides") {
            prepare().run {
                publish(1, "FOX")
                publish(2, "OWL")
                show.live(4)
                choices.choose(version.id, 1, null, ContentAccess.All)
                find().group.shouldBeNull()
                show.live(1)
                find().group.shouldBeNull()
                show.live(6)
                downloads() shouldBe listOf("1FOX", "2OWL")
                find().run {
                    group shouldBe "OWL"
                    isChosen shouldBe false
                    learnedFromEpisode shouldBe 2
                }
            }
        }

        test("other episodes are only replaced when a person asks for it, and only once") {
            prepare().run {
                publish(1, "FOX")
                publish(2, "FOX")
                publish(1, "OWL", after = 9 * 1_440)
                publish(2, "OWL", after = 3 * 1_440)
                show.live(20)
                choices.choose(version.id, 1, "OWL", ContentAccess.All)
                show.live(5)
                downloads() shouldBe listOf("1FOX", "2FOX")
                show.items(version).getValue("s1e1").fileState shouldBe WantedFileState.COMPLETE
                choices.replaceOthers(version.id, 1, ContentAccess.All)
                find().episodes.map { it.describe() } shouldBe listOf(listOf("e1", "FOX", false, true), listOf("e2", "FOX", false, true))
                show.live(20)
                downloads().sorted() shouldBe listOf("1FOX", "1OWL", "2FOX", "2OWL")
                find().episodes.none { it.searchesUntil != null } shouldBe true
            }
        }

        test("an episode that a person has picked isn't one of those that can be replaced") {
            prepare().run {
                publish(1, "FOX")
                publish(2, "FOX")
                show.live(20)
                val picked = show.findDownloads(version).single { "S01E01" in it.releaseTitle }
                db
                    .update(ACQUISITION)
                    .set(ACQUISITION.CHOSEN_BY, ChosenBy.PERSON)
                    .where(ACQUISITION.ID.eq(picked.id))
                    .execute()
                choices.choose(version.id, 1, "OWL", ContentAccess.All)
                find().episodes.map { it.canBeReplaced } shouldBe listOf(false, true)
                choices.replaceOthers(version.id, 1, ContentAccess.All)
                show.items(version).filterValues { it.replaceRequestedAt != null }.keys shouldBe setOf("s1e2")
            }
        }

        for (missing in listOf(PolicyMissing.TAKE_OTHER, PolicyMissing.REFUSE)) {
            test("nothing can be replaced when the policy never does that for the group: $missing") {
                prepare(missing = missing).run {
                    publish(1, "FOX")
                    show.live(3)
                    choices.choose(version.id, 1, "OWL", ContentAccess.All)
                    shouldThrow<AcquisitionException> { choices.replaceOthers(version.id, 1, ContentAccess.All) }.problem shouldBe
                        AcquisitionProblem.NOT_POSSIBLE_NOW
                    show
                        .items(version)
                        .values
                        .mapNotNull { it.replaceRequestedAt }
                        .shouldBeEmpty()
                }
            }
        }

        for (isAllowed in listOf(true, false)) {
            test("a file that the server didn't download is only replaced for its group when the title allows it: $isAllowed") {
                prepare().run {
                    val wanted = show.base.tracking.wantedDao
                    show.addFileOfPerson(MetadataId("show-s1e1"))
                    show.refresh(version.metadataId)
                    val links = MediaLinkDao(db)
                    val file = links.findByMetadataId(MetadataId("show-s1e1"), ContentAccess.All).single()
                    links.insertStreamDetails(listOf(createStream(file, height = 1080).copy(duration = 45.minutes)))
                    db
                        .update(METADATA)
                        .set(METADATA.RUNTIME, 45.minutes)
                        .where(METADATA.ID.eq(version.metadataId))
                        .execute()
                    wanted.setReplacesOwnFiles(version.metadataId, isAllowed, show.now)
                    choices.choose(version.id, 1, "FOX", ContentAccess.All)
                    // Another group alone is never a reason.
                    show.items(version).getValue("s1e1").run {
                        fileState shouldBe WantedFileState.COMPLETE
                        nextSearchAt.shouldBeNull()
                    }
                    choices.replaceOthers(version.id, 1, ContentAccess.All)
                    show.items(version).getValue("s1e1").run {
                        replaceRequestedAt shouldBe show.now.takeIf { isAllowed }
                        nextSearchAt shouldBe show.now.takeIf { isAllowed }
                    }
                }
            }
        }

        test("the group is only looked for in the place of an own file once a person asks for that") {
            prepare().run {
                val episode = MetadataId("show-s1e1")
                show.addFileOfPerson(episode)
                val links = MediaLinkDao(db)
                val file = links.findByMetadataId(episode, ContentAccess.All).single()
                links.insertStreamDetails(listOf(createStream(file, height = 720).copy(duration = 45.minutes)))
                db
                    .update(METADATA)
                    .set(METADATA.RUNTIME, 45.minutes)
                    .where(METADATA.ID.eq(version.metadataId))
                    .execute()
                choices.choose(version.id, 1, "FOX", ContentAccess.All)
                show.base.advance(1.hours)
                show.base.tracking.wantedDao
                    .setReplacesOwnFiles(version.metadataId, true, show.now)
                show.refresh(version.metadataId)
                // It's searched for a better picture, and one of its own group would be the best.
                show.items(version).getValue("s1e1").run {
                    fileState shouldBe WantedFileState.BELOW_TARGET
                    improvesUntil.shouldNotBeNull()
                    nextSearchAt.shouldNotBeNull()
                }
                find().episodes.single().describe() shouldBe listOf("e1", "GROUP", false, false)
                choices.replaceOthers(version.id, 1, ContentAccess.All)
                find().episodes.single().describe() shouldBe listOf("e1", "GROUP", false, true)
            }
        }

        test("versions whose policy treats all groups alike have no group") {
            prepare(followsGroup = false).run {
                publish(1, "FOX")
                show.live(3)
                choices.find(version.metadataId, null, ContentAccess.All).versions.shouldBeEmpty()
                shouldThrow<AcquisitionException> { choices.replaceOthers(version.id, 1, ContentAccess.All) }.problem shouldBe
                    AcquisitionProblem.NOT_POSSIBLE_NOW
            }
        }

        test("nobody can change a version or season that isn't there or that they can't see") {
            prepare().run {
                val hidden = ContentAccess(emptySet())
                val calls = listOf<suspend () -> Unit>(
                    { choices.choose(version.id, 1, "FOX", hidden) },
                    { choices.replaceOthers(version.id, 1, hidden) },
                    { choices.choose(version.id, 9, "FOX", ContentAccess.All) },
                    { choices.choose(WantedVersionId("unknown"), 1, "FOX", ContentAccess.All) },
                )
                calls.forEach { call -> shouldThrow<AcquisitionException> { call() }.problem shouldBe AcquisitionProblem.TITLE_NOT_FOUND }
                choices.find(version.metadataId, 1, hidden).versions.shouldBeEmpty()
                choices.find(MetadataId("not monitored"), 1, ContentAccess.All).versions.shouldBeEmpty()
                show.base.seasonGroupDao
                    .findAll(listOf(version.id))
                    .shouldBeEmpty()
            }
        }
    })
