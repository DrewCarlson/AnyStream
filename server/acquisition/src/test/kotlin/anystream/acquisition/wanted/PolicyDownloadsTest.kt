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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.FileChoiceException
import anystream.acquisition.automation.AutomationFixture
import anystream.acquisition.automation.RIVER_1080
import anystream.acquisition.automation.RIVER_720
import anystream.acquisition.automation.START_OF_DAY
import anystream.acquisition.automation.SiteRequestKind
import anystream.acquisition.decision.PolicyType
import anystream.acquisition.decision.item
import anystream.acquisition.decision.withPolicy
import anystream.acquisition.importing.createLengthOf
import anystream.acquisition.provider.ReleaseFile
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.acquisition.provider.StoredReleaseProviders
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MediaLinkVersion
import anystream.db.QualityProfileDao
import anystream.db.TEST_PROFILE
import anystream.db.bindTestDatabase
import anystream.db.createWantedTitle
import anystream.db.tables.references.ACQUISITION
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.ProviderProblem
import anystream.models.ReleaseOrigin
import anystream.models.ReleaseProviderId
import anystream.models.StoredSearchPurpose
import anystream.models.WantedFileState
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val PLAIN = "Quiet.River.2026.1080p.WEB-DL-PLAIN"
private const val H264 = "Quiet.River.2026.1080p.WEB-DL.x264-OLD"
private const val HEVC = "Quiet.River.2026.1080p.WEB-DL.x265-NEW"

class PolicyDownloadsTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun savePolicy(
            vararg items: PolicyItem,
            waitMinutes: Int = 10,
            savedAt: Instant? = null,
        ) {
            val profiles = QualityProfileDao(db)
            val profile = profiles.find(TEST_PROFILE).shouldNotBeNull().toProfile()
            profiles.save(profile.withPolicy(ReleasePolicy(items.toList(), waitMinutes), savedAt).toRow())
        }

        suspend fun AutomationFixture.readFeed(after: Duration = 15.minutes) {
            clock.advance(after)
            feeds.run()
        }

        test("a policy is stored with its profile") {
            savePolicy(item(PolicyType.CODEC, "hevc", "!av1"), savedAt = Instant.fromEpochSeconds(1_800_000_000))
            val profiles = QualityProfileDao(db)
            val row = profiles.find(TEST_PROFILE).shouldNotBeNull()
            val profile = row.toProfile()
            profile.policy?.items shouldBe listOf(item(PolicyType.CODEC, "hevc", "!av1"))
            profile.policySavedAt shouldBe Instant.fromEpochSeconds(1_800_000_000)
            profile.toRow() shouldBe row
            profiles.read(row).serverLanguage shouldBe "eng"
        }

        test("a release whose name says too little is only suggested, and a person can take it") {
            savePolicy(item(PolicyType.CODEC, "hevc", missing = PolicyMissing.REFUSE))
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                site.publish(PLAIN, 1)
                feeds.run()
                advance(1.days)
                findDownloads().shouldBeEmpty()
                val stored = findStored(version).shouldNotBeNull()
                stored.purpose shouldBe StoredSearchPurpose.SUGGESTED
                downloads.accept(stored.id, tracking.everybody)
                findDownloaded() shouldBe listOf(PLAIN)
            }
        }

        test("a person chooses the file of a suggestion whose name says too little") {
            savePolicy(item(PolicyType.CODEC, "hevc", missing = PolicyMissing.REFUSE))
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                site.files[PLAIN] = listOf(ReleaseFile("a", "$PLAIN.720p"), ReleaseFile("b", PLAIN))
                site.publish(PLAIN, 1)
                feeds.run()
                val stored = findStored(version).shouldNotBeNull()
                val choice = shouldThrow<FileChoiceException> { downloads.accept(stored.id, tracking.everybody) }
                choice.choice.files.map { it.id } shouldBe listOf("site:a", "site:b")
                findDownloads().shouldBeEmpty()
                downloads.accept(stored.id, tracking.everybody, fileId = "site:b")
                site.chosenFiles shouldBe listOf("b")
                findDownloaded() shouldBe listOf(PLAIN)
            }
        }

        test("a suggestion can need both thanks and somebody who knows more than its name") {
            savePolicy(item(PolicyType.CODEC, "hevc", missing = PolicyMissing.REFUSE))
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true)
                val version = addMovie()
                site.publish(PLAIN, 1)
                advance(1.days)
                findDownloads().shouldBeEmpty()
                val stored = findStored(version).shouldNotBeNull()
                stored.purpose shouldBe StoredSearchPurpose.SUGGESTED
                shouldThrow<AcquisitionException> { downloads.accept(stored.id, tracking.everybody) }.providerProblem shouldBe
                    ProviderProblem.THANKS_NEEDED

                val account = providerDao.find(ReleaseProviderId("thanks")).shouldNotBeNull()
                providerDao.save(account.copy(allowsThanks = true))
                advance(1.days)
                // The name still says too little.
                findDownloads().shouldBeEmpty()
                downloads.accept(findStored(version).shouldNotBeNull().id, tracking.everybody)
                findDownloaded() shouldBe listOf(PLAIN)
            }
        }

        test("a movie is searched again when the account of its suggestion is removed") {
            savePolicy(item(PolicyType.CODEC, "hevc", missing = PolicyMissing.REFUSE))
            AutomationFixture(db).setUp().run {
                val site = addSite("removed")
                val version = addMovie()
                val second = version.copy(id = WantedVersionId("second"), followsId = version.id, label = "Second")
                tracking.wantedDao.addVersion(createWantedTitle(version.metadataId), second)
                items.refresh(listOf(version.metadataId))
                site.publish(PLAIN, 1)
                advance(1.days)
                val versions = listOf(version, second)
                versions.forEach { findStored(it).shouldNotBeNull().purpose shouldBe StoredSearchPurpose.SUGGESTED }
                val other = addSite("other", hasLatest = false)
                other.publish(HEVC, 2)
                providers.shouldBeInstanceOf<StoredReleaseProviders>().remove(ReleaseProviderId("removed")).shouldNotBeNull()
                versions.forEach {
                    findStored(it).shouldBeNull()
                    (item(it).nextSearchAt.shouldNotBeNull() <= now) shouldBe true
                }
                advance(1.minutes)
                findDownloads().map { it.releaseTitle to it.providerId?.value }.distinct() shouldBe listOf(HEVC to "other")
                other.findRequests(SiteRequestKind.SEARCH).isEmpty() shouldBe false
            }
        }

        context("the same release at several sites") {
            suspend fun AutomationFixture.downloadFrom(vararg factors: Double?): String? {
                addMovie()
                factors.forEachIndexed { index, factor -> addSite("site$index").publish(H264, 1) { downloadFactor = factor } }
                feeds.run()
                return findDownloads().singleOrNull()?.providerId?.value
            }

            test("comes from the one where it's free") {
                savePolicy(item(PolicyType.FREELEECH, "yes", "no"))
                AutomationFixture(db).setUp().downloadFrom(1.0, 0.0, 0.5) shouldBe "site1"
            }

            test("comes from the usual one when the policy doesn't care") {
                savePolicy(item(PolicyType.CODEC, "h264"))
                AutomationFixture(db).setUp().downloadFrom(1.0, 0.0) shouldBe "site0"
            }

            test("doesn't come from another one that the policy refuses") {
                savePolicy(item(PolicyType.SITE, "site1", "!site0"))
                AutomationFixture(db).setUp().run {
                    addMovie()
                    addSite("site0").publish(H264, 1)
                    val wanted = addSite("site1")
                    wanted.publish(H264, 1)
                    wanted.beforeAnswer = { request ->
                        wanted.problem = ReleaseProviderProblem.UNREACHABLE.takeIf { request.kind == SiteRequestKind.OPEN }
                    }
                    feeds.run()
                    findDownloads().shouldBeEmpty()
                    wanted.findRequests(SiteRequestKind.OPEN).size shouldBe 1
                }
            }
        }

        test("one that is certain starts instead of the suggestion") {
            savePolicy(item(PolicyType.CODEC, "hevc", missing = PolicyMissing.REFUSE))
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                site.publish(PLAIN, 1)
                feeds.run()
                site.publish(HEVC, 2)
                readFeed()
                findDownloaded() shouldBe listOf(HEVC)
                findStored(version).shouldBeNull()
            }
        }

        test("the first release waits for a better one, but not for long") {
            savePolicy(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.WAIT), waitMinutes = 60)
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                site.publish(H264, 1)
                feeds.run()
                findDownloads().shouldBeEmpty()
                findStored(version).shouldNotBeNull().purpose shouldBe StoredSearchPurpose.WAITING
                advance(50.minutes)
                findDownloads().shouldBeEmpty()
                advance(20.minutes)
                findDownloaded() shouldBe listOf(H264)
            }
        }

        test("a file is replaced once by what the policy asks for") {
            savePolicy(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER))
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                site.publish(H264, 1)
                feeds.run()
                importMovie(findDownloads().single())
                item(version).fileState shouldBe WantedFileState.BELOW_TARGET
                site.publish("Quiet.River.2026.1080p.WEB-DL.x264-SAME", 2)
                readFeed()
                findDownloaded() shouldBe listOf(H264)
                site.publish(HEVC, 3)
                readFeed()
                findDownloaded() shouldBe listOf(H264, HEVC)
                importMovie(findDownloads().last())
                item(version).fileState shouldBe WantedFileState.COMPLETE
                site.publish("Quiet.River.2026.1080p.WEB-DL.x265-LATER", 4)
                readFeed()
                findDownloaded() shouldBe listOf(H264, HEVC)
            }
        }

        test("a file that a person has picked isn't replaced, also when the policy would like another one") {
            savePolicy(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER))
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                site.publish(H264, 1)
                feeds.run()
                val download = findDownloads().single()
                db
                    .update(ACQUISITION)
                    .set(ACQUISITION.CHOSEN_BY, ChosenBy.PERSON)
                    .where(ACQUISITION.ID.eq(download.id))
                    .execute()
                importMovie(download)
                item(version).fileState shouldBe WantedFileState.COMPLETE
                site.publish(HEVC, 2)
                readFeed()
                advance(3.days)
                findDownloaded() shouldBe listOf(H264)
            }
        }

        for (time in listOf(5.minutes, 40.minutes)) {
            test("a better release is used after the next time when its file came during a round that took $time longer") {
                savePolicy(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER))
                AutomationFixture(db).setUp().run {
                    val site = addSite()
                    addMovie()
                    site.publish(H264, 1)
                    feeds.run()
                    val first = findDownloads().single()
                    addMovie("other", "Other River")
                    val other = "Other.River.2026.1080p.WEB-DL.x265-NEW"
                    site.publish(HEVC, 2)
                    site.publish(other, 3)
                    // It's too late for the file to be known, and the time of the round is only stored after it.
                    site.beforeAnswer = { request ->
                        if (request.kind == SiteRequestKind.OPEN && findDownloads().none { it.state.isFinal }) {
                            importMovie(first)
                            clock.advance(time)
                        }
                    }
                    readFeed()
                    findDownloaded() shouldBe listOf(H264, other)
                    findDownloads().first().state shouldBe AcquisitionState.FINISHED
                    readFeed()
                    findDownloaded() shouldBe listOf(H264, other, HEVC)
                    site.findRequests(SiteRequestKind.SEARCH).shouldBeEmpty()
                }
            }
        }

        context("a file that the server hasn't downloaded") {
            suspend fun AutomationFixture.allow(
                version: WantedVersionRow,
                isAllowed: Boolean = true,
            ) {
                tracking.wantedDao.setReplacesOwnFiles(version.metadataId, isAllowed, now)
                items.refresh(listOf(version.metadataId))
            }

            for (isKnown in listOf(true, false)) {
                val release = if (isKnown) "a release that was known before" else "a new release"
                test("is only replaced when the title allows it, by $release") {
                    savePolicy(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER), savedAt = START_OF_DAY)
                    AutomationFixture(db).setUp().run {
                        val site = addSite()
                        val version = addMovie()
                        addForeignFile(version, H264)
                        site.publish(HEVC, 1)
                        advance(3.days)
                        findDownloads().shouldBeEmpty()
                        item(version).run {
                            fileState shouldBe WantedFileState.COMPLETE
                            nextSearchAt.shouldBeNull()
                        }
                        if (!isKnown) site.remove(HEVC)
                        allow(version)
                        item(version).run {
                            fileState shouldBe WantedFileState.BELOW_TARGET
                            improvesUntil shouldBe now + 30.days
                        }
                        if (!isKnown) site.publish(HEVC, 1)
                        readFeed()
                        val download = findDownloads().single()
                        download.releaseTitle shouldBe HEVC
                        // It has to be the same file at the import, and nobody has agreed to anything.
                        download.presentFiles.shouldNotBeNull().single().run {
                            path.shouldNotBeNull()
                            sizeBytes.shouldNotBeNull()
                            isAgreed shouldBe false
                        }
                        importMovie(download)
                        item(version).fileState shouldBe WantedFileState.COMPLETE
                    }
                }
            }

            test("doesn't look like it could be replaced, although the policy compares all files") {
                savePolicy(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER))
                AutomationFixture(db).setUp().run {
                    val version = addMovie()
                    addForeignFile(version, H264)
                    items.refresh(listOf(version.metadataId))
                    item(version).fileState shouldBe WantedFileState.COMPLETE
                    allow(version)
                    item(version).fileState shouldBe WantedFileState.BELOW_TARGET
                }
            }

            test("stays when that was turned off again, was chosen by a person, or is there for longer than the policy looks") {
                savePolicy(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER))
                AutomationFixture(db).setUp().run {
                    val site = addSite()
                    val versions = listOf("off", "kept", "late").map { id -> addMovie(id, "River $id").also { addForeignFile(it, H264) } }
                    val (off, kept, late) = versions
                    allow(late)
                    advance(30.days)
                    item(late).fileState shouldBe WantedFileState.COMPLETE
                    allow(off)
                    allow(off, isAllowed = false)
                    allow(kept)
                    itemDao.update(kept.id, kept.metadataId) { it.copy(keepsFile = true) }
                    items.refresh(versions.map { it.metadataId })
                    listOf("off", "kept", "late").forEachIndexed { index, id ->
                        site.publish("River.$id.2026.1080p.WEB-DL.x265-NEW", index + 1)
                    }
                    advance(3.days)
                    findDownloads().shouldBeEmpty()
                }
            }

            for (duration in listOf(111.minutes, null)) {
                test("isn't looked for when it can be another edition, with a length of $duration") {
                    savePolicy(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER))
                    AutomationFixture(db).setUp().run {
                        val site = addSite()
                        val version = addMovie()
                        addForeignFile(version, H264, duration = duration)
                        allow(version)
                        item(version).run {
                            nextSearchAt.shouldBeNull()
                            improvesUntil.shouldBeNull()
                        }
                        site.publish(HEVC, 1)
                        advance(3.days)
                        findDownloads().shouldBeEmpty()
                        site.findRequests(SiteRequestKind.SEARCH).shouldBeEmpty()
                    }
                }
            }

            test("isn't looked for when somebody has put it in the place of one from the server") {
                savePolicy(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER))
                AutomationFixture(db).setUp().run {
                    val site = addSite()
                    val version = addMovie()
                    site.publish(H264, 1)
                    feeds.run()
                    importMovie(findDownloads().single())
                    allow(version)
                    item(version).nextSearchAt.shouldNotBeNull()
                    val releases = MediaLinkReleaseDao(db)
                    val old = releases.findVideos(version.libraryId, listOf(version.metadataId)).single()
                    MediaLinkDao(db).run {
                        replaceFile(MediaLinkVersion(old.link.id, sizeBytes = 5_000, modifiedAt = 5_000))
                        insertStreamDetails(listOf(createLengthOf(old.link, 100.minutes)))
                    }
                    releases.save(old.release.shouldNotBeNull().copy(origin = ReleaseOrigin.FILE_NAME, acquisitionId = null))
                    items.refresh(listOf(version.metadataId))
                    item(version).nextSearchAt.shouldBeNull()
                    site.publish(HEVC, 2)
                    advance(3.days)
                    findDownloaded() shouldBe listOf(H264)
                }
            }

            test("is only downloaded for once when the import keeps it, until that is allowed again") {
                savePolicy(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER))
                AutomationFixture(db).setUp().run {
                    val site = addSite()
                    val version = addMovie()

                    /** The new file is much shorter than the metadata says, so the present one can be another edition. */
                    suspend fun keepPresent() {
                        val download = findDownloads().last()
                        tracking.states
                            .move(download.id, download.state, AcquisitionState.FINISHED) { it.copy(importedAt = now) }
                            .shouldNotBeNull()
                        tracking.dao.setItemState(download.id, listOf(version.metadataId), AcquisitionItemState.SKIPPED)
                        items.refresh(listOf(version.metadataId))
                    }
                    addForeignFile(version, H264)
                    allow(version)
                    site.publish(HEVC, 1)
                    readFeed()
                    findDownloaded() shouldBe listOf(HEVC)
                    keepPresent()

                    val others = listOf("ONE", "TWO").map { "Quiet.River.2026.1080p.WEB-DL.x265-$it" }
                    site.publish(others[0], 2)
                    advance(3.days)
                    findDownloaded() shouldBe listOf(HEVC)

                    allow(version, isAllowed = false)
                    clock.advance(1.minutes)
                    allow(version)
                    site.publish(others[1], 3)
                    advance(1.days)
                    findDownloaded().size shouldBe 2
                    keepPresent()
                    advance(3.days)
                    findDownloaded().size shouldBe 2
                }
            }

            test("stays for a profile without a policy") {
                AutomationFixture(db).setUp().run {
                    val site = addSite()
                    val version = addMovie()
                    addForeignFile(version, RIVER_720)
                    allow(version)
                    site.publish(RIVER_1080, 1)
                    advance(3.days)
                    findDownloads().shouldBeEmpty()
                    item(version).nextSearchAt.shouldBeNull()
                }
            }
        }

        for (is3d in listOf(false, true)) {
            test("a file from the server is only looked for again when it isn't in 3D: $is3d") {
                savePolicy(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER))
                AutomationFixture(db).setUp().run {
                    addSite()
                    val version = addMovie()
                    val name = if (is3d) H264.replace("1080p", "3D.1080p") else H264
                    addForeignFile(version, name, origin = ReleaseOrigin.IMPORTED)
                    val releases = MediaLinkReleaseDao(db)
                    val file = releases.findVideos(version.libraryId, listOf(version.metadataId)).single()
                    releases.save(file.release.shouldNotBeNull().copy(importedAt = now))
                    items.refresh(listOf(version.metadataId))
                    item(version).run {
                        fileState shouldBe if (is3d) WantedFileState.COMPLETE else WantedFileState.BELOW_TARGET
                        (nextSearchAt == null) shouldBe is3d
                    }
                }
            }
        }

        test("a release that wasn't what its name said doesn't come again") {
            savePolicy(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER))
            AutomationFixture(db).setUp().run {
                val site = addSite()
                addMovie()
                site.publish(HEVC, 1)
                feeds.run()
                fail(findDownloads().single(), AcquisitionReason.WRONG_QUALITY)
                site.publish(HEVC, 2)
                readFeed(3.hours)
                findDownloaded() shouldBe listOf(HEVC)
            }
        }

        test("a file is finished after the days of the policy") {
            savePolicy(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER))
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                site.publish(H264, 1)
                feeds.run()
                importMovie(findDownloads().single())
                clock.advance(31.days)
                items.refresh(listOf(version.metadataId))
                item(version).fileState shouldBe WantedFileState.COMPLETE
            }
        }

        test("a suggestion from days ago doesn't use up the time to wait") {
            savePolicy(
                item(PolicyType.CODEC, "h264", missing = PolicyMissing.REFUSE),
                item(PolicyType.GROUP, "NEW", "OLD", missing = PolicyMissing.WAIT),
                waitMinutes = 60,
            )
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                site.publish(PLAIN, 1)
                feeds.run()
                findStored(version).shouldNotBeNull().purpose shouldBe StoredSearchPurpose.SUGGESTED
                advance(2.days)
                site.publish(H264, 2)
                readFeed()
                findDownloads().shouldBeEmpty()
                findStored(version).shouldNotBeNull().purpose shouldBe StoredSearchPurpose.WAITING
                advance(70.minutes)
                findDownloaded() shouldBe listOf(H264)
            }
        }

        test("a release whose file wasn't better than the present one doesn't come again") {
            savePolicy(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER))
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                site.publish(H264, 1)
                feeds.run()
                importMovie(findDownloads().single())
                site.publish(HEVC, 2)
                readFeed()
                val promised = findDownloads().last()
                tracking.states.move(promised.id, promised.state, AcquisitionState.FINISHED) { it.copy(importedAt = now, finishedAt = now) }
                tracking.dao.setItemState(promised.id, listOf(version.metadataId), AcquisitionItemState.SKIPPED)
                items.refresh(listOf(version.metadataId))
                site.publish(HEVC, 3)
                readFeed(3.hours)
                advance(40.days)
                findDownloaded() shouldBe listOf(H264, HEVC)
            }
        }
    })
