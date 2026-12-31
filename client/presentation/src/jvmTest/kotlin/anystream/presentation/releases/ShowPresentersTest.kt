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
package anystream.presentation.releases

import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.TvSeason
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionEpisode
import anystream.models.api.AcquisitionInfo
import anystream.models.api.ChooseFileConflict
import anystream.models.api.MonitoringPreview
import anystream.models.api.SearchNowResponse
import anystream.models.api.SearchWantedBody
import anystream.models.api.SeasonWanted
import anystream.models.api.UpdateEpisodesBody
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.WantedCount
import anystream.models.api.WantedEpisodeItem
import anystream.models.api.WantedEpisodesResponse
import anystream.models.api.WantedKey
import anystream.models.api.WantedListItem
import anystream.models.api.WantedListResponse
import anystream.models.api.WantedStatus
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.presentation.settings.things.answer
import anystream.presentation.settings.things.count
import anystream.presentation.settings.things.sent
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlin.time.Clock

private const val MONITORING = "/api/wanted/monitoring"
private const val EPISODES = "/api/wanted/show/episodes"
private val show = MetadataId("show")
private val versionId = WantedVersionId("v")
private val seasons = listOf(1, 2).map { TvSeason(MetadataId("s$it"), "Season $it", "", it, airDate = null, tmdbId = null) }

class ShowPresentersTest :
    FunSpec({
        fun wanted(
            isMonitored: Boolean = true,
            rule: MonitoringRule? = MonitoringRule.ALL,
            chosenSeasons: Map<Int, Boolean> = emptyMap(),
            managedBy: String? = null,
            hasNamesake: Boolean = false,
            hasOtherOrder: Boolean = false,
            chosenEpisodeCount: Int = 0,
        ) = WantedTitleInfo(
            show,
            rule = rule,
            versions = listOf(WantedVersion(versionId, LibraryId("shows"), isMonitored = isMonitored, managedBy = managedBy)),
            chosenSeasons = chosenSeasons,
            hasNamesake = hasNamesake,
            hasOtherOrder = hasOtherOrder,
            chosenEpisodeCount = chosenEpisodeCount,
        )

        fun FakeServer.monitor(
            wanted: WantedTitleInfo?,
            season: Int? = null,
            block: suspend (suspend ((ShowMonitoringModel) -> Boolean) -> ShowMonitoringModel) -> Unit,
        ) {
            val presenter = ShowMonitoringPresenter(client())
            val props = ShowMonitoringProps(show, wanted, seasons, season, onSaved = {})
            present({ presenter.model(props) }) { models -> block { models.awaitModel(it) } }
        }

        test("a present show is only monitored from now on, unless a person wants the missing ones too") {
            val server = FakeServer()
            val preview = MonitoringPreview(missingCount = 5)
            server.answer("$MONITORING/preview", preview)
            server.bodies[MONITORING] = { "" }
            server.monitor(WantedTitleInfo(show)) { await ->
                val model = await { it.canSave && it.missing?.includesMissing != null }
                model.episodes.selected shouldBe EpisodeSelection.ALL
                model.missing.shouldNotBeNull().includesMissing shouldBe false
                model.choices.shouldBeNull()
                model.onSave()
                await { !it.isSaving && server.count(HttpMethod.Put, MONITORING) == 1 }
            }
            server.sent<UpdateMonitoringBody>(HttpMethod.Put, MONITORING).single() shouldBe
                UpdateMonitoringBody(listOf(show), isMonitored = true, rule = MonitoringRule.ALL, expected = preview)
        }

        test("chosen seasons end the rule") {
            val server = FakeServer()
            server.answer("$MONITORING/preview", MonitoringPreview())
            server.bodies[MONITORING] = { "" }
            server.monitor(wanted(isMonitored = false, rule = null), season = 2) { await ->
                val model = await { it.canSave }
                model.episodes.selected shouldBe EpisodeSelection.SEASONS
                model.seasons.shouldNotBeNull().map { it.switch.isOn } shouldContainExactly listOf(false, true)
                model.onSave()
                await { !it.isSaving && server.count(HttpMethod.Put, MONITORING) == 1 }
            }
            val body = server.sent<UpdateMonitoringBody>(HttpMethod.Put, MONITORING).single()
            body.rule shouldBe MonitoringRule.NONE
            body.seasons shouldBe setOf(2)
            body.isMonitored shouldBe true
        }

        test("what was chosen separately is only lost when a person says so") {
            val server = FakeServer()
            server.answer("$MONITORING/preview", MonitoringPreview())
            server.bodies[MONITORING] = { "" }
            server.monitor(wanted(chosenSeasons = mapOf(1 to false))) { await ->
                val model = await { it.canSave }
                model.choices.shouldNotBeNull().text shouldBe "1 season was chosen separately"
                model.choices.shouldNotBeNull().areKept shouldBe true
                model.choices.shouldNotBeNull().onSelect(false)
                await { it.canSave && it.choices?.areKept == false }.onSave()
                await { !it.isSaving && server.count(HttpMethod.Put, MONITORING) == 1 }
            }
            server.sent<UpdateMonitoringBody>(HttpMethod.Put, MONITORING).single().keepsChoices shouldBe false
        }

        for (count in listOf(0, 10)) {
            test("seasons of another order are chosen again, and all episodes take their place: $count") {
                val server = FakeServer()
                server.answer("$MONITORING/preview", MonitoringPreview())
                server.bodies[MONITORING] = { "" }
                server.monitor(wanted(rule = MonitoringRule.NONE, hasOtherOrder = true, chosenEpisodeCount = count)) { await ->
                    val model = await { true }
                    model.episodes.selected shouldBe EpisodeSelection.SEASONS
                    model.canSave shouldBe false
                    model.episodes.onSelect(EpisodeSelection.ALL)
                    await { it.canSave && it.episodes.selected == EpisodeSelection.ALL }.onSave()
                    await { !it.isSaving && server.count(HttpMethod.Put, MONITORING) == 1 }
                }
                val body = server.sent<UpdateMonitoringBody>(HttpMethod.Put, MONITORING).single()
                body.rule shouldBe MonitoringRule.ALL
                body.keepsChoices shouldBe false
            }
        }

        test("nothing old is downloaded when nobody knows how much it is") {
            val server = FakeServer()
            server.bodies[MONITORING] = { "" }
            server.monitor(WantedTitleInfo(show)) { await ->
                val model = await { it.missing?.hasFailed == true }
                model.missing
                    .shouldNotBeNull()
                    .includesMissing
                    .shouldBeNull()
                model.onSave()
                await { !it.isSaving && server.count(HttpMethod.Put, MONITORING) == 1 }
            }
            server.sent<UpdateMonitoringBody>(HttpMethod.Put, MONITORING).single().includesMissing shouldBe false
        }

        test("several shows get the same episodes, and only from now on") {
            val server = FakeServer()
            val preview = MonitoringPreview(missingCount = 7)
            server.answer("$MONITORING/preview", preview)
            server.bodies[MONITORING] = { "" }
            val shows = listOf("show", "b", "c").map(::MetadataId)
            val presenter = ShowMonitoringPresenter(server.client())
            val props = ShowMonitoringProps(shows.first(), wanted = null, emptyList(), otherShows = shows.drop(1), onSaved = {})
            present({ presenter.model(props) }) { models ->
                val model = models.awaitModel<ShowMonitoringModel> { it.canSave && it.missing?.includesMissing != null }
                // Each show has other seasons.
                model.episodes.options.map { it.first } shouldContainExactly
                    listOf(EpisodeSelection.ALL, EpisodeSelection.NEW, EpisodeSelection.NONE)
                model.numbering.shouldBeNull()
                model.onSave()
                models.awaitModel<ShowMonitoringModel> { !it.isSaving && server.count(HttpMethod.Put, MONITORING) == 1 }
            }
            server.sent<UpdateMonitoringBody>(HttpMethod.Put, MONITORING).single() shouldBe
                UpdateMonitoringBody(shows, isMonitored = true, rule = MonitoringRule.ALL, expected = preview)
        }

        test("a season says when it began and how many episodes it has") {
            val began = LocalDate(2019, 1, 1).atStartOfDayIn(TimeZone.UTC)
            val shown = listOf(
                TvSeason(MetadataId("s1"), "Season 1", "", 1, began, tmdbId = null, episodeCount = 10),
                TvSeason(MetadataId("s2"), "Season 2", "", 2, airDate = null, tmdbId = null, episodeCount = 1),
                TvSeason(MetadataId("s3"), "Season 3", "", 3, airDate = null, tmdbId = null),
            )
            shown.toOptions(emptySet()) {}.map { it.details } shouldContainExactly listOf("2019 · 10 episodes", "1 episode", null)
        }

        test("a season is only asked about when some of it has aired") {
            for (missing in listOf(0, 3)) {
                val server = FakeServer()
                server.answer("$EPISODES/preview", MonitoringPreview(missingCount = missing))
                server.bodies[EPISODES] = { "" }
                var saves = 0
                val presenter = EpisodeMonitoringPresenter(server.client())
                val props = EpisodeMonitoringProps(show, seasons = setOf(2), onSaved = { saves++ })
                present({ presenter.model(props) }) { models ->
                    if (missing > 0) {
                        val model = models.awaitModel<EpisodeMonitoringModel> { it.isAsked }
                        server.count(HttpMethod.Put, EPISODES) shouldBe 0
                        model.missing.shouldNotBeNull().includesMissing shouldBe false
                        model.onSave()
                    }
                    models.awaitModel<EpisodeMonitoringModel> { saves == 1 && it.canSave }
                }
                server.sent<UpdateEpisodesBody>(HttpMethod.Put, EPISODES).single() shouldBe UpdateEpisodesBody(
                    seasons = setOf(2),
                    isMonitored = true,
                    expected = MonitoringPreview(missingCount = missing),
                )
            }
        }

        fun FakeServer.showWanted(
            props: ShowWantedProps,
            block: suspend (suspend ((ShowWantedModel) -> Boolean) -> ShowWantedModel) -> Unit,
        ) {
            val presenter = ShowWantedPresenter(client())
            present({ presenter.model(props) }) { models -> block { models.awaitModel(it) } }
        }

        test("the page of a show offers what fits its state") {
            val season = ShownSeason(MetadataId("s1"), 1, SeasonWanted(isMonitored = true, goneCount = 2))
            val props = ShowWantedProps(show, "Harbor", wanted(hasNamesake = true), season = season, onChanged = {})
            FakeServer().showWanted(props) { await ->
                val model = await { true }
                model.details shouldContainExactly listOf("All episodes")
                model.notices shouldContainExactly listOf(ShowNotice.NAMESAKE)
                model.season
                    .shouldNotBeNull()
                    .item.actions shouldContainExactly listOf(
                    WantedAction.SEARCH,
                    WantedAction.SHOW_RELEASES,
                    WantedAction.DOWNLOAD_AGAIN,
                    WantedAction.STOP_MONITORING,
                )
            }
            val off = ShowWantedProps(show, "Harbor", wanted(isMonitored = false), season = season, onChanged = {})
            FakeServer().showWanted(off) { await ->
                val model = await { true }
                model.isMonitored shouldBe false
                model.season
                    .shouldNotBeNull()
                    .item.actions shouldContainExactly
                    listOf(WantedAction.SHOW_RELEASES, WantedAction.MONITOR)
            }
            val managed = ShowWantedProps(show, "Harbor", wanted(managedBy = "Sonarr"), season = season, onChanged = {})
            FakeServer().showWanted(managed) { await ->
                val model = await { true }
                model.canChange shouldBe false
                model.season.shouldBeNull()
            }
        }

        test("deleted episodes of a season are only downloaded again on request, and a single episode is stopped alone") {
            val server = FakeServer()
            server.answer("/api/wanted/search", SearchNowResponse())
            server.bodies[EPISODES] = { "" }
            val episode = ShownEpisode(MetadataId("e3"), 1, 3, WantedStatus(WantedState.MISSING), file = null)
            val season = ShownSeason(MetadataId("s1"), 1, SeasonWanted(isMonitored = true, goneCount = 2))
            val props = ShowWantedProps(show, "Harbor", wanted(), season = season, episodes = listOf(episode), onChanged = {})
            server.showWanted(props) { await ->
                val model = await { true }
                model.season
                    .shouldNotBeNull()
                    .item
                    .run(WantedAction.DOWNLOAD_AGAIN)
                await { it.feedback.message != null }.feedback.message.shouldNotBeNull() shouldStartWith "Searching for Harbor Season 1."
                model.episodes.getValue(MetadataId("e3")).run(WantedAction.STOP_MONITORING)
                await { it.feedback.message == "Harbor S1 E3 is no longer monitored" }
            }
            server.sent<SearchWantedBody>(HttpMethod.Post, "/api/wanted/search").single() shouldBe
                SearchWantedBody(listOf(WantedKey(versionId, MetadataId("s1"))), ignoresDate = true, downloadsAgain = true, isGroup = true)
            server.sent<UpdateEpisodesBody>(HttpMethod.Put, EPISODES).single() shouldBe
                UpdateEpisodesBody(episodeIds = setOf(MetadataId("e3")), isMonitored = false)
        }

        test("a file that has other episodes too can be refused") {
            val server = FakeServer()
            server.answer("/api/wanted/show/file", ChooseFileConflict(listOf(AcquisitionEpisode(MetadataId("e4"), 1, 4))))
            server.statuses["/api/wanted/show/file"] = HttpStatusCode.Conflict
            val status = WantedStatus(WantedState.COMPLETE)
            val episode = ShownEpisode(MetadataId("e3"), 1, 3, status, file = MediaLinkId("f"))
            val props = ShowWantedProps(show, "Harbor", wanted(), episodes = listOf(episode), onChanged = {})
            server.showWanted(props) { await ->
                val item = await { true }.episodes.getValue(MetadataId("e3"))
                item.actions shouldContainExactly listOf(WantedAction.KEEP_FILE, WantedAction.STOP_MONITORING)
                item.run(WantedAction.KEEP_FILE)
                await { it.feedback.message == "Not chosen, as the file belongs to S1 E4" }.feedback.isError shouldBe true
            }
        }

        test("a show is one row of the wanted list") {
            val server = FakeServer()
            val counts = listOf(WantedCount(WantedState.MISSING, 3), WantedCount(WantedState.SUGGESTED, 1))
            val version = WantedVersion(versionId, LibraryId("shows"), isMonitored = true)
            val item = WantedListItem(show, "Harbor", 2020, "Shows", version, MediaKind.TV, counts)
            server.answer("/api/wanted", WantedListResponse(listOf(item), counts))
            val presenter = WantedListPresenter(server.client())
            present({ presenter.model(WantedListProps) }) { models ->
                val row = models.awaitModel<WantedListModel> { it.items?.isNotEmpty() == true }.items!!.single()
                row.isShow shouldBe true
                row.details shouldContainExactly listOf("3 missing", "1 suggested")
                row.actions shouldContainExactly listOf(WantedAction.SEARCH, WantedAction.STOP_MONITORING)
            }
        }

        test("the wanted episodes of a show are grouped by season, the specials last") {
            fun episode(
                season: Int,
                number: Int,
                state: WantedState = WantedState.MISSING,
            ) = WantedEpisodeItem(MetadataId("s${season}e$number"), season, number, "Part $number", true, WantedStatus(state))
            val server = FakeServer()
            val items = listOf(episode(0, 1), episode(2, 2), episode(2, 1), episode(2, 3, WantedState.FILE_GONE), episode(1, 5))
            server.answer(EPISODES, WantedEpisodesResponse(items))
            server.answer("/api/wanted/search", SearchNowResponse())
            val counts = listOf(WantedCount(WantedState.MISSING, 4))
            val presenter = WantedEpisodesPresenter(server.client())
            present({ presenter.model(WantedEpisodesProps(show, versionId, "Harbor", null, counts)) }) { models ->
                val loaded = models.awaitModel<WantedEpisodesModel> { it.seasons != null }
                val shown = loaded.seasons.shouldNotBeNull()
                shown.map { it.number } shouldContainExactly listOf(1, 2, 0)
                shown[0].all.shouldBeNull()
                shown[0].episodes.single().label shouldBe "S1 E5 · Part 5"
                val group = shown[1].all.shouldNotBeNull()
                group.label shouldBe "Season 2"
                group.wholeSeason shouldBe 2
                group.details shouldContainExactly listOf("2 episodes missing", "1 deleted")
                group.label(WantedAction.SEARCH) shouldBe "Search for this season"
                loaded.hasMore shouldBe false
                group.run(WantedAction.SEARCH)
                models.awaitModel<WantedEpisodesModel> { it.feedback.message != null }
            }
            // The deleted one stays away.
            server
                .sent<SearchWantedBody>(HttpMethod.Post, "/api/wanted/search")
                .single()
                .items
                .map { it.metadataId.value }
                .toSet() shouldBe setOf("s2e1", "s2e2")
        }

        test("episodes with a problem are listed as well") {
            val server = FakeServer()
            val broken = WantedStatus(WantedState.NEEDS_ATTENTION, isSearchPaused = true)
            val item = WantedEpisodeItem(MetadataId("s2e1"), 2, 1, "Part 1", true, broken)
            server.answer(EPISODES, WantedEpisodesResponse(listOf(item)))
            val counts = listOf(WantedCount(WantedState.NEEDS_ATTENTION, 1), WantedCount(WantedState.COMPLETE, 4))
            val presenter = WantedEpisodesPresenter(server.client())
            present({ presenter.model(WantedEpisodesProps(show, versionId, "Harbor", null, counts)) }) { models ->
                val loaded = models.awaitModel<WantedEpisodesModel> { it.seasons != null }
                loaded.seasons
                    .shouldNotBeNull()
                    .single()
                    .episodes
                    .single()
                    .details shouldBe
                    listOf("The download needs attention", "The search is paused until it's fixed")
            }
        }

        test("a long season is searched in parts, but never with a single episode") {
            for ((count, sizes) in mapOf(100 to listOf(100), 101 to listOf(99, 2), 102 to listOf(100, 2), 201 to listOf(100, 99, 2))) {
                val server = FakeServer()
                val items = (1..count).map { number ->
                    WantedEpisodeItem(MetadataId("e$number"), 1, number, null, true, WantedStatus(WantedState.MISSING))
                }
                server.answer(EPISODES, WantedEpisodesResponse(items))
                server.answer("/api/wanted/search", SearchNowResponse())
                val presenter = WantedEpisodesPresenter(server.client())
                val props = WantedEpisodesProps(show, versionId, "Harbor", null, listOf(WantedCount(WantedState.MISSING, count)))
                present({ presenter.model(props) }) { models ->
                    val loaded = models.awaitModel<WantedEpisodesModel> { it.seasons != null }
                    loaded.seasons
                        .shouldNotBeNull()
                        .single()
                        .all
                        .shouldNotBeNull()
                        .run(WantedAction.SEARCH)
                    models.awaitModel<WantedEpisodesModel> { it.feedback.message != null }
                }
                val bodies = server.sent<SearchWantedBody>(HttpMethod.Post, "/api/wanted/search")
                bodies.all { it.isGroup } shouldBe true
                val searches = bodies.map { it.items }
                searches.map { it.size } shouldContainExactly sizes
                searches.flatten().map { it.metadataId } shouldContainExactly items.map { it.id }
            }
        }

        test("a removed pack only stops the episodes that it was for") {
            val server = FakeServer()
            server.bodies[EPISODES] = { "" }
            val episodes = listOf(AcquisitionItemState.WANTED, null).mapIndexed { index, state ->
                AcquisitionEpisode(MetadataId("e$index"), 1, index + 1, state = state)
            }
            server.client().stopMonitoring(
                AcquisitionInfo(
                    id = AcquisitionId("a"),
                    protocol = null,
                    metadataId = show,
                    episodes = episodes,
                    versionId = versionId,
                    state = null,
                    releaseTitle = "Harbor.S01",
                    createdAt = Clock.System.now(),
                ),
            )
            server.sent<UpdateEpisodesBody>(HttpMethod.Put, EPISODES).single() shouldBe
                UpdateEpisodesBody(episodeIds = setOf(MetadataId("e0")), isMonitored = false)
            server.requests.filter { it.url.encodedPath == MONITORING }.shouldBeEmpty()
        }
    })
