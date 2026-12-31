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

import anystream.acquisition.importing.ImportFixture
import anystream.acquisition.importing.TitleLocks
import anystream.acquisition.importing.ids
import anystream.db.DeletedTitleDao
import anystream.db.ImportSourceDao
import anystream.db.MediaRequestDao
import anystream.db.MonitoringChange
import anystream.db.MonitoringChoiceDao
import anystream.db.QualityProfileDao
import anystream.db.SeasonGroupDao
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createImportSource
import anystream.db.tables.references.METADATA
import anystream.library.observability.NotificationBus
import anystream.models.AvailabilityBasis
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.MonitoredEpisodeRow
import anystream.models.MonitoredSeasonRow
import anystream.models.MonitoringRule
import anystream.models.QualityProfileId
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import anystream.models.api.WantedKey
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import org.jooq.DSLContext
import org.jooq.ExecuteContext
import org.jooq.ExecuteListener
import org.jooq.impl.DSL
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

private const val WEB_720 = "Dark.Harbor.S01E01.720p.WEB-DL.x264-GROUP"
private const val WEB_720_PATH = "/tv/Dark Harbor/Season 01/$WEB_720.mkv"
private val WRITES = Regex("""^(insert into|update) "?wanted""")

/** The show of [ImportFixture] has three episodes that aired in 2020. */
class ShowItemsTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val show = MetadataId("show")

        class Fixture(
            val files: ImportFixture,
        ) {
            val clock = files.clock
            val now get() = clock.now()
            val dao = files.wantedItems
            val choices = MonitoringChoiceDao(db)
            val wantedItems = create(db)

            fun create(dsl: DSLContext) =
                WantedItems(
                    wantedDao = WantedTitleDao(dsl),
                    itemDao = WantedItemDao(dsl),
                    dateDao = TitleReleaseDateDao(dsl),
                    searchDao = TitleSearchDao(dsl),
                    metadataDao = files.metadata,
                    profileDao = QualityProfileDao(dsl),
                    releaseDao = files.releases,
                    mediaLinkDao = files.links,
                    libraryDao = files.libraries,
                    requestDao = MediaRequestDao(dsl),
                    deletedTitles = DeletedTitles(DeletedTitleDao(dsl), files.libraries, files.library, fs),
                    seasonGroups = SeasonGroups(SeasonGroupDao(dsl), WantedTitleDao(dsl)),
                    library = files.library,
                    states = files.states,
                    bus = NotificationBus(),
                    titleLocks = TitleLocks(),
                    fs = fs,
                    clock = clock,
                )

            suspend fun addOff(): WantedVersionRow = files.addVersion("show") { it.copy(isMonitored = false, monitoredAt = null) }

            suspend fun createChange(
                version: WantedVersionRow,
                rule: MonitoringRule? = MonitoringRule.ALL,
                includesMissing: Boolean = false,
                change: MonitoringChange = MonitoringChange(),
            ): ShowChange {
                val present = files.wanted.find(show).shouldNotBeNull()
                val title = present.title.copy(rule = rule, ruleSetAt = now.takeIf { rule == MonitoringRule.NEW })
                val versions = present.versions.map { if (it.id == version.id) it.copy(isMonitored = true) else it }
                return ShowChange(WantedTitle(title, versions), setOf(version.id), change, includesMissing)
            }

            suspend fun turnOn(
                version: WantedVersionRow,
                rule: MonitoringRule? = MonitoringRule.ALL,
                includesMissing: Boolean = false,
                change: MonitoringChange = MonitoringChange(),
            ) = wantedItems.changeShows(listOf(createChange(version, rule, includesMissing, change)))

            suspend fun change(
                change: MonitoringChange,
                includesMissing: Boolean = false,
            ) {
                val title = files.wanted.find(show).shouldNotBeNull()
                wantedItems.changeShows(listOf(ShowChange(title, choices = change, includesMissing = includesMissing)))
            }

            suspend fun item(
                version: WantedVersionRow,
                episode: String,
            ): WantedItemRow = dao.find(version.id, MetadataId(episode)).shouldNotBeNull()

            suspend fun reasons(version: WantedVersionRow): Map<String, SuggestReason?> =
                dao.findByVersions(listOf(version.id)).associate { it.metadataId.value to it.suggestsBecause }

            fun setDate(
                episode: String,
                airsAt: Instant?,
            ) {
                db
                    .update(METADATA)
                    .set(METADATA.FIRST_AVAILABLE_AT, airsAt)
                    .where(METADATA.ID.eq(MetadataId(episode)))
                    .execute()
            }

            suspend fun addEpisode(
                number: Int,
                airsAt: Instant?,
            ) {
                val last = files.metadata.find(MetadataId("e3")).shouldNotBeNull()
                val id = MetadataId("e$number")
                val episode = last.copy(id = id, title = "Title $number", index = number, remoteId = "tmdb:tv:7-1-$number")
                files.metadata.insertMetadata(episode.copy(firstAvailableAt = airsAt))
            }

            suspend fun addFile(
                version: WantedVersionRow?,
                vararg episodes: String,
                path: String = WEB_720_PATH,
            ): MediaLink = files.addPresent(path, ids(*episodes), release = version?.let { files.releaseOf(it.id, WEB_720) })

            fun markMissing(link: MediaLink) {
                db.execute("UPDATE media_link SET missing_since = ? WHERE id = ?", "$now", link.id.value)
            }

            fun season(
                isMonitored: Boolean,
                order: String = "",
            ) = MonitoringChange(seasons = listOf(MonitoredSeasonRow(show, 1, order, isMonitored, now)))

            fun episode(
                id: String,
                isMonitored: Boolean,
            ) = MonitoringChange(episodes = listOf(MonitoredEpisodeRow(MetadataId(id), show, isMonitored, now)))
        }

        suspend fun fixture() = Fixture(ImportFixture(db, fs).prepare())

        test("each episode has a state, also when the show is off") {
            fixture().run {
                val version = addOff()
                addFile(null, "e1")
                wantedItems.repair()
                item(version, "e1").fileState shouldBe WantedFileState.BELOW_TARGET
                item(version, "e2") shouldBe WantedItemRow(
                    versionId = version.id,
                    metadataId = MetadataId("e2"),
                    availableAt = Instant.parse("2020-01-03T00:00:00Z"),
                    availabilityBasis = AvailabilityBasis.AIR_DATE,
                    fileState = WantedFileState.NONE,
                    keepsFile = false,
                    isMonitored = false,
                )
            }
        }

        test("episodes that have aired are only suggested unless a person wants them") {
            fixture().run {
                val version = addOff()
                setDate("e3", now + 5.days)
                wantedItems.previewChange(createChange(version)).run {
                    missing.map { it.episode.id } shouldBe ids("e1", "e2")
                    upgradeCount shouldBe 0
                }
                turnOn(version)
                reasons(version) shouldBe mapOf("e1" to SuggestReason.EXISTING, "e2" to SuggestReason.EXISTING, "e3" to null)
                files.wanted.findVersion(version.id).shouldNotBeNull().run {
                    monitoredAt shouldBe now
                    takesOldUntil.shouldBeNull()
                }
                item(version, "e3").nextSearchAt shouldBe Instant.parse("2027-01-01T06:00:00Z")
            }
        }

        test("what is missing is searched at once when a person wants it") {
            fixture().run {
                val version = addOff()
                turnOn(version, includesMissing = true)
                reasons(version).values.toSet() shouldBe setOf(null)
                item(version, "e1").nextSearchAt shouldBe now
                files.wanted.findVersion(version.id)?.takesOldUntil shouldBe now + 24.hours
                // Metadata that is still being loaded brings the rest.
                addEpisode(4, now - 900.days)
                wantedItems.refresh(listOf(show))
                item(version, "e4").run {
                    suggestsBecause.shouldBeNull()
                    isMonitored shouldBe true
                }
                clock.advance(25.hours)
                addEpisode(5, now - 900.days)
                wantedItems.refresh(listOf(show))
                item(version, "e5").suggestsBecause shouldBe SuggestReason.ADDED_LATER
            }
        }

        test("old episodes that appear later are only suggested, new ones aren't") {
            fixture().run {
                val version = addOff()
                turnOn(version)
                clock.advance(1.hours)
                addEpisode(4, now - 900.days)
                addEpisode(5, now + 1.days)
                addEpisode(6, null)
                wantedItems.refresh(listOf(show))
                item(version, "e4").suggestsBecause shouldBe SuggestReason.ADDED_LATER
                item(version, "e5").suggestsBecause.shouldBeNull()
                item(version, "e6").suggestsBecause.shouldBeNull()
                setDate("e6", now - 40.days)
                wantedItems.refresh(listOf(show))
                item(version, "e6").suggestsBecause shouldBe SuggestReason.ADDED_LATER
            }
        }

        test("nothing is marked while another program takes care of the show") {
            fixture().run {
                val source = createImportSource()
                ImportSourceDao(db).save(source)
                val version = files.addVersion("show") { it.copy(managedBy = source.id) }
                files.wanted.update(
                    files.wanted
                        .find(show)
                        .shouldNotBeNull()
                        .title
                        .copy(rule = MonitoringRule.ALL),
                )
                wantedItems.refresh(listOf(show))
                addEpisode(4, now - 900.days)
                wantedItems.refresh(listOf(show))
                item(version, "e4").run {
                    isMonitored shouldBe true
                    suggestsBecause.shouldBeNull()
                    nextSearchAt.shouldBeNull()
                }
            }
        }

        test("a file that was deleted before the show was added stays away") {
            fixture().run {
                markMissing(addFile(null, "e1"))
                val version = addOff()
                val change = createChange(version, includesMissing = true)
                wantedItems.previewChange(change).run {
                    missing.map { it.episode.id } shouldBe ids("e2", "e3")
                    goneCount shouldBe 1
                }
                wantedItems.changeShows(listOf(change))
                item(version, "e1").run {
                    fileState shouldBe WantedFileState.GONE
                    nextSearchAt.shouldBeNull()
                }
                change(season(true), includesMissing = true)
                change(episode("e1", true), includesMissing = true)
                item(version, "e1").fileState shouldBe WantedFileState.GONE
            }
        }

        test("a disk that is away changes nothing") {
            fixture().run {
                val link = addFile(null, "e1", "e2")
                markMissing(link)
                files.library.isConnected = false
                val version = addOff()
                turnOn(version, includesMissing = true)
                item(version, "e1").fileState shouldBe WantedFileState.UNCLEAR
                item(version, "e2").nextSearchAt.shouldBeNull()
                item(version, "e3").fileState shouldBe WantedFileState.NONE
                files.library.isConnected = true
                wantedItems.refresh(listOf(show))
                item(version, "e1").fileState shouldBe WantedFileState.GONE
                item(version, "e2").fileState shouldBe WantedFileState.GONE
            }
        }

        test("a file with two episodes is that of both") {
            fixture().run {
                val version = addOff()
                val link = addFile(null, "e1", "e2")
                turnOn(version)
                listOf("e1", "e2").forEach { item(version, it).fileState shouldBe WantedFileState.BELOW_TARGET }
                files.releases.find(link.id)?.versionId shouldBe version.id
                markMissing(link)
                wantedItems.refresh(listOf(show))
                listOf("e1", "e2").forEach { item(version, it).fileState shouldBe WantedFileState.GONE }
                item(version, "e3").fileState shouldBe WantedFileState.NONE
            }
        }

        test("episodes whose numbers have moved are only suggested, with and without a file") {
            fixture().run {
                val version = addOff()
                (1..3).forEach { setDate("e$it", Instant.parse("2020-01-01T00:00:00Z") + (it * 7).days) }
                addFile(null, "e2")
                turnOn(version, includesMissing = true)
                // One was added in between, so the others have the dates of those before them.
                (2..3).forEach { setDate("e$it", Instant.parse("2020-01-01T00:00:00Z") + (it * 7 - 4).days) }
                addEpisode(4, Instant.parse("2020-01-22T00:00:00Z"))
                wantedItems.refresh(listOf(show))
                reasons(version) shouldBe mapOf(
                    "e1" to null,
                    "e2" to SuggestReason.RENUMBERED,
                    "e3" to SuggestReason.RENUMBERED,
                    "e4" to SuggestReason.RENUMBERED,
                )
                change(season(true), includesMissing = true)
                // Nothing was turned on by that.
                item(version, "e3").suggestsBecause shouldBe SuggestReason.RENUMBERED
                val file = files.releases.findVideos(version.libraryId, ids("e2")).single()
                wantedItems.chooseFile(version, MetadataId("e2"), file).shouldBeEmpty()
                item(version, "e2").suggestsBecause.shouldBeNull()
            }
        }

        test("a date that moves by a day is still the same episode") {
            fixture().run {
                val version = addOff()
                turnOn(version, includesMissing = true)
                setDate("e1", Instant.parse("2020-01-04T00:00:00Z"))
                wantedItems.refresh(listOf(show))
                item(version, "e1").suggestsBecause.shouldBeNull()
            }
        }

        test("a new order starts nothing when seasons were chosen in another one") {
            fixture().run {
                val version = addOff()
                val chosen = MonitoringChange(
                    seasons = season(false).seasons,
                    episodes = (1..3).flatMap { episode("e$it", false).episodes },
                )
                turnOn(version, change = chosen)
                item(version, "e1").isMonitored shouldBe false
                db.execute("INSERT INTO show_order (metadata_id, applied_order) VALUES ('show', 'dvd')")
                addEpisode(4, now + 5.days)
                wantedItems.refresh(listOf(show))
                item(version, "e1").isMonitored shouldBe false
                item(version, "e4").run {
                    isMonitored shouldBe true
                    suggestsBecause shouldBe SuggestReason.ADDED_LATER
                }
                change(season(true, order = "dvd"))
                item(version, "e4").suggestsBecause.shouldBeNull()
            }
        }

        test("only what is turned off ends a search") {
            fixture().run {
                val version = addOff()
                turnOn(version, includesMissing = true)
                dao.updateAll(version.id) { it.copy(searchRequestedAt = now) }
                change(episode("e1", false))
                item(version, "e1").run {
                    isMonitored shouldBe false
                    searchRequestedAt.shouldBeNull()
                    nextSearchAt.shouldBeNull()
                }
                item(version, "e2").searchRequestedAt shouldBe now
            }
        }

        test("what was on already stays as it is when more is turned on") {
            fixture().run {
                val version = addOff()
                turnOn(version, MonitoringRule.NONE, change = episode("e1", true))
                item(version, "e1").suggestsBecause shouldBe SuggestReason.EXISTING
                item(version, "e2").isMonitored shouldBe false
                change(season(true), includesMissing = true)
                reasons(version) shouldBe mapOf("e1" to SuggestReason.EXISTING, "e2" to null, "e3" to null)
                dao.update(version.id, MetadataId("e2")) { it.copy(suggestsBecause = SuggestReason.CANCELLED) }
                change(episode("e2", false))
                change(episode("e2", true), includesMissing = true)
                item(version, "e2").run {
                    suggestsBecause.shouldBeNull()
                    attemptsResetAt shouldBe now
                }
            }
        }

        test("episodes and seasons are mapped to their show") {
            fixture().run {
                val version = addOff()
                val changed = coroutineScope {
                    val changes = async(start = CoroutineStart.UNDISPATCHED) { wantedItems.changes.first() }
                    wantedItems.refresh(ids("e2", "show-s1"))
                    changes.await()
                }
                changed shouldBe setOf(show)
                dao.findByVersions(listOf(version.id)) shouldHaveSize 3
            }
        }

        test("another profile tells how many complete files it would replace") {
            fixture().run {
                val version = addOff()
                addFile(version, "e1")
                addFile(version, "e2", path = "/tv/Dark Harbor/Season 01/two.mkv")
                val profiles = QualityProfileDao(db)
                val profile = profiles.find(checkNotNull(version.qualityProfileId)).shouldNotBeNull()
                profiles.save(profile.copy(targetTier = null))
                turnOn(version)
                item(version, "e1").fileState shouldBe WantedFileState.COMPLETE
                val higher = profile.copy(id = QualityProfileId("higher"), name = "Higher", isDefault = false)
                profiles.save(higher)
                val title = files.wanted.find(show).shouldNotBeNull()
                dao.update(version.id, MetadataId("e2")) { it.copy(keepsFile = true) }

                fun changeTo(id: QualityProfileId) =
                    ShowChange(WantedTitle(title.title, title.versions.map { it.copy(qualityProfileId = id) }))
                wantedItems.previewChange(changeTo(higher.id)).upgradeCount shouldBe 1
                wantedItems.previewChange(changeTo(checkNotNull(version.qualityProfileId))).upgradeCount shouldBe 0
            }
        }

        test("a preview changes nothing") {
            fixture().run {
                val version = addOff()
                addFile(null, "e1")
                wantedItems.previewChange(createChange(version, includesMissing = true)).run {
                    missing shouldHaveSize 2
                    upgradeCount shouldBe 1
                }
                dao.findAll().shouldBeEmpty()
                val found = wantedItems.preview(listOf(createChange(version).title))
                found.keys shouldBe ids("e1", "e2", "e3").map { WantedKey(version.id, it) }.toSet()
                dao.findAll().shouldBeEmpty()
                files.wanted
                    .find(show)
                    ?.title
                    ?.rule
                    .shouldBeNull()
            }
        }

        test("a person can have a deleted episode again") {
            fixture().run {
                val version = addOff()
                val link = addFile(null, "e1")
                turnOn(version, includesMissing = true)
                markMissing(link)
                wantedItems.refresh(ids("e1"))
                wantedItems.allowAgain(listOf(WantedKey(version.id, MetadataId("e1"))))
                item(version, "e1").run {
                    fileState shouldBe WantedFileState.NONE
                    releasesResetAt shouldBe now
                }
            }
        }

        test("a large library is only read when nothing has changed, without a query for each episode") {
            fixture().run {
                files.users.addShow("large", (1..20).associateWith { 50 }, hasFile = { _, _ -> false }, airedAt = now - 900.days)
                val version = files.addVersion("large")
                files.wanted.update(
                    files.wanted
                        .find(MetadataId("large"))
                        .shouldNotBeNull()
                        .title
                        .copy(rule = MonitoringRule.ALL),
                )
                val queries = CopyOnWriteArrayList<String>()
                val listener = object : ExecuteListener {
                    override fun executeStart(ctx: ExecuteContext) {
                        ctx.query()?.let { queries += it.sql.lowercase() }
                    }
                }
                val recorded = create(DSL.using(db.configuration().derive(listener)))
                recorded.repair()
                dao.findByVersions(listOf(version.id)) shouldHaveSize 1000
                queries.clear()
                recorded.repair()
                queries.filter { WRITES.containsMatchIn(it) }.shouldBeEmpty()
                queries.size shouldBeLessThan 40
            }
        }
    })
