/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.service.requests

import anystream.acquisition.wanted.WantedStatuses
import anystream.data.MetadataDbQueries
import anystream.data.UserMediaStateQueries
import anystream.db.ACQUISITION_TIME
import anystream.db.MediaLinkDao
import anystream.db.PlaybackStatesDao
import anystream.db.TagsDao
import anystream.db.WatchedMediaDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindPooledTestDatabase
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.RequestScope
import anystream.models.UserId
import anystream.models.WantedState
import anystream.models.WantedVersionRow
import anystream.models.api.AwaitedEpisode
import anystream.models.api.AwaitedState
import anystream.models.api.TitleAcquisition
import anystream.models.api.WantedKey
import anystream.models.api.WantedStatus
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val SHOW = "tmdb:tv:show"

class AwaitedEpisodesTest :
    FunSpec({
        val db by bindPooledTestDatabase()
        val fs by bindFileSystem()
        val fixture by bindForTest({ RequestFixture(db, fs, ACQUISITION_TIME) }, { it.close() })
        val lea = UserId("lea")
        val show = MetadataId("show")

        /** What the server looks for, by the ids of episodes. */
        val states = mutableMapOf<String, WantedState>()

        beforeTest {
            states.clear()
            with(fixture) {
                addUser("lea")
                addUser("tom")
                setUp()
                addShow("show")
            }
        }

        suspend fun find(access: ContentAccess = ContentAccess.All): AwaitedEpisode? =
            with(fixture) {
                val positions = PlaybackStatesDao(db)
                val watched = WatchedMediaDao(db)
                val links = MediaLinkDao(db)
                val userStates = UserMediaStateQueries(db, metadata, positions, watched)
                val queries = MetadataDbQueries(db, metadata, TagsDao(db), links, positions, watched, userStates)
                val wantedStatuses = mockk<WantedStatuses> {
                    coEvery { findEpisodeStates(any(), any()) } answers {
                        val version = firstArg<Collection<WantedVersionRow>>().first().id
                        states.entries.associate { (id, state) -> WantedKey(version, MetadataId(id)) to state }
                    }
                    coEvery { find(any(), any()) } answers {
                        firstArg<Collection<WantedKey>>()
                            .mapNotNull { key -> states[key.metadataId.value]?.let { key to WantedStatus(it) } }
                            .toMap()
                    }
                }
                AwaitedEpisodes(queries, dao, statuses, wanted, wantedStatuses, queue).find(show, lea, access, canManage = false)
            }

        suspend fun watch(vararg episodes: String) =
            episodes.forEachIndexed { index, id ->
                WatchedMediaDao(db).markWatched(lea, MetadataId(id), ACQUISITION_TIME - 1.days + index.minutes)
            }

        fun AwaitedEpisode?.summary() = this?.run { Triple(episode.id.value, mediaLinkId != null, state) }

        test("of a show that was never watched it's the first one that is here, and nothing without any") {
            with(fixture) {
                find().shouldBeNull()
                val file = addFile("show-s1e2", "show")
                addFile("show-s0e1", "show")
                find().summary() shouldBe Triple("show-s1e2", true, null)
                find()?.mediaLinkId shouldBe file
                // Others have to wait until it's in one of their libraries.
                find(ContentAccess(setOf(movies()))).shouldBeNull()
            }
        }

        test("what was requested counts before it's here") {
            with(fixture) {
                addFile("show-s2e2", "show")
                find().summary() shouldBe Triple("show-s2e2", true, null)
                ask(lea, SHOW, RequestScope.LATEST_SEASON)
                find().summary() shouldBe Triple("show-s2e1", false, AwaitedState.WAITING_FOR_APPROVAL)
                ask(lea, SHOW, RequestScope.ALL_EPISODES)
                find().summary() shouldBe Triple("show-s1e1", false, AwaitedState.WAITING_FOR_APPROVAL)
            }
        }

        test("requests of others don't count") {
            with(fixture) {
                ask(UserId("tom"), SHOW, RequestScope.ALL_EPISODES)
                addFile("show-s1e3", "show")
                find().summary() shouldBe Triple("show-s1e3", true, null)
            }
        }

        test("an approved request says how far its episode is") {
            with(fixture) {
                val id = ask(lea, SHOW, RequestScope.LATEST_SEASON, canApprove = true).request.id
                eventually(10.seconds) { stored(id).appliedAt.shouldNotBeNull() }
                awaitBackground()
                find().summary() shouldBe Triple("show-s2e1", false, AwaitedState.SEARCHING)
                progress[MetadataId("show-s2e1")] = TitleAcquisition(AcquisitionState.DOWNLOADING, 0.5f)
                find().run {
                    summary() shouldBe Triple("show-s2e1", false, AwaitedState.LOADING)
                    this?.acquisition?.progress shouldBe 0.5f
                }
                progress[MetadataId("show-s2e1")] = TitleAcquisition(AcquisitionState.NEEDS_ATTENTION)
                find()?.state shouldBe AwaitedState.PROBLEM
                progress.clear()
                airsAt("show-s2e1", now + 3.days)
                refresh(show)
                find().run {
                    this?.state shouldBe AwaitedState.NOT_RELEASED
                    this?.availableAt.shouldNotBeNull() shouldBeGreaterThan now
                }
            }
        }

        test("a show goes on after the last one that was watched, also when that isn't part of the request") {
            with(fixture) {
                watch("show-s0e1", "show-s1e1")
                addFile("show-s1e3", "show")
                find().summary() shouldBe Triple("show-s1e2", false, AwaitedState.NOT_WANTED)
                ask(lea, SHOW, RequestScope.LATEST_SEASON)
                find().summary() shouldBe Triple("show-s1e2", false, AwaitedState.NOT_WANTED)
                watch("show-s1e1", "show-s1e2", "show-s1e3")
                find().summary() shouldBe Triple("show-s2e1", false, AwaitedState.WAITING_FOR_APPROVAL)
                watch("show-s1e1", "show-s1e2", "show-s1e3", "show-s2e1", "show-s2e2")
                find().shouldBeNull()
            }
        }

        test("without a request it's what the server looks for") {
            with(fixture) {
                want(show, shows())
                states["show-s1e1"] = WantedState.NOT_MONITORED
                states["show-s1e2"] = WantedState.MISSING
                find().summary() shouldBe Triple("show-s1e2", false, AwaitedState.SEARCHING)
                states["show-s1e2"] = WantedState.SUGGESTED
                find()?.state shouldBe AwaitedState.PROBLEM
                progress[MetadataId("show-s1e1")] = TitleAcquisition(AcquisitionState.IMPORTING)
                find().summary() shouldBe Triple("show-s1e1", false, AwaitedState.LOADING)
            }
        }
    })
