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
package anystream.presentation.server

import anystream.client.json
import anystream.commands.CommandAcceptance
import anystream.commands.JobId
import anystream.commands.RejectionReason
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.api.EpisodeOption
import anystream.models.api.EpisodeOptionSeason
import anystream.models.api.EpisodeOptionShow
import anystream.models.api.EpisodeOptions
import anystream.models.api.ItemMatchCandidate
import anystream.models.api.ItemMatchRequest
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.content.TextContent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val ITEM = "/api/activity/items/file"

class EpisodePickerTest :
    FunSpec({
        fun episode(
            season: Int,
            number: Int,
            title: String,
            vararg files: String,
        ) = EpisodeOption(
            remoteId = "wire:tv:1-$season-$number",
            seasonNumber = season,
            number = number,
            title = title,
            airDate = Instant.parse("2015-07-17T00:00:00Z"),
            fileNames = files.toList(),
        )

        val options = EpisodeOptions(
            fileName = "S11E18 - Key 4.mkv",
            showName = "Whose Line",
            show = EpisodeOptionShow("wire:tv:1", "Whose Line Is It Anyway?", 1998),
            seasons = listOf(
                EpisodeOptionSeason(10, "Blood War", (1..70).map { episode(10, it, "Part $it") }),
                EpisodeOptionSeason(11, "Season 11", listOf(episode(11, 17, "Key 4"), episode(11, 18, "Key 5", "S12E02.mkv"))),
            ),
            currentIds = listOf("wire:tv:1-11-18"),
            suggestedIds = listOf("wire:tv:1-11-17"),
        )

        val done = mutableListOf<String>()
        beforeTest { done.clear() }

        fun open(
            server: FakeServer,
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            val client = server.client()
            present({ produceEpisodePicker(client, MediaLinkId("file"), "file.mkv", onDone = { done += it }, onDismiss = {}) }, block)
        }

        suspend fun StateFlow<Any>.await(isReady: (EpisodePickerModel) -> Boolean) = awaitModel(isReady)

        suspend fun awaitDone() = withTimeout(5.seconds) { while (done.isEmpty()) delay(5.milliseconds) }

        fun FakeServer.offers(options: EpisodeOptions) {
            bodies["$ITEM/episodes"] = { json.encodeToString(options) }
        }

        fun FakeServer.answersWith(acceptance: CommandAcceptance) {
            bodies["$ITEM/match"] = { json.encodeToString(acceptance) }
        }

        fun FakeServer.sentMatch(): ItemMatchRequest =
            json.decodeFromString((requests.last { it.url.encodedPath == "$ITEM/match" }.body as TextContent).text)

        test("the present match is compared with what the name of the file means") {
            val server = FakeServer()
            server.offers(options)
            server.answersWith(CommandAcceptance.Accepted(JobId(1)))
            open(server) { models ->
                val model = models.await { it.hasEpisodes }
                model.showTitle shouldBe "Whose Line Is It Anyway? (1998)"
                model.fileName shouldBe "S11E18 - Key 4.mkv"
                model.seasons.single { it.isSelected }.name shouldBe "Season 11"
                model.seasons.first().name shouldBe "Season 10 · Blood War"
                val current = model.current.single()
                current.run { listOf(number, title, airDate, otherFiles) } shouldBe
                    listOf("S11 E18", "Key 5", "Jul 17, 2015", "Also matched with S12E02.mkv")
                current.isChosen shouldBe true
                model.saveLabel shouldBe "Keep this match"
                model.extraLabel.shouldBeNull()

                model.suggested.single().onChoose()
                val chosen = models.await { it.chosenLabel == "S11 E17 · Key 4" }
                chosen.saveLabel shouldBe "Choose episode"
                chosen.onSave()
                awaitDone()
            }
            done shouldBe listOf("S11 E17 · Key 4")
            server.sentMatch() shouldBe ItemMatchRequest("wire:tv:1", listOf("wire:tv:1-11-17"))
        }

        test("a match with an episode that the show doesn't have anymore isn't kept as it is") {
            val server = FakeServer()
            server.offers(options.copy(currentIds = listOf("wire:tv:1-11-18", "wire:tv:1-11-19")))
            server.answersWith(CommandAcceptance.Accepted(JobId(1)))
            open(server) { models ->
                val model = models.await { it.hasEpisodes && it.chosenLabel != null }
                model.chosenLabel shouldBe "S11 E18 · Key 5"
                model.saveLabel shouldBe "Choose episode"
                model.onSave()
                awaitDone()
            }
            server.sentMatch().episodeIds shouldBe listOf("wire:tv:1-11-18")
        }

        test("episodes are found in all seasons by title or number") {
            val server = FakeServer()
            server.offers(options)
            open(server) { models ->
                suspend fun find(filter: String): List<String> {
                    models.value.let { it as EpisodePickerModel }.onFilterChange(filter)
                    return models.await { it.filter == filter }.episodes.map { it.number }
                }
                models.await { it.hasEpisodes }
                find("key 5") shouldBe listOf("S11 E18")
                find("S10 E7") shouldBe listOf("S10 E7")
                find("s11") shouldBe listOf("S11 E17", "S11 E18")
                find("17") shouldBe listOf("S10 E17", "S11 E17")
                find("nothing").shouldBeEmpty()
                models
                    .await { it.message == "No episodes found." }
                    .seasons
                    .first()
                    .onSelect()

                val first = models.await { it.filter.isEmpty() && it.hasMore }
                first.episodes.size shouldBe 60
                first.onShowMore()
                models.await { !it.hasMore }.episodes.size shouldBe 70
            }
        }

        test("several episodes are chosen in their order, and a busy file can be tried again") {
            val server = FakeServer()
            server.offers(options)
            server.answersWith(CommandAcceptance.Rejected(RejectionReason.InvalidTransition(LifecycleState.SCANNED)))
            open(server) { models ->
                models.await { it.hasEpisodes }.onMultipleChange(true)
                models
                    .await { it.isMultiple }
                    .suggested
                    .single()
                    .onChoose()
                val both = models.await { it.chosenLabel == "2 episodes: S11 E17, S11 E18" }
                both.saveLabel shouldBe "Choose 2 episodes"
                both.onSave()
                models.await { it.error != null }.error shouldBe "The file is being processed. Try again in a moment."
                server.sentMatch().episodeIds shouldBe listOf("wire:tv:1-11-17", "wire:tv:1-11-18")
                done.shouldBeEmpty()

                models
                    .await { it.canSave }
                    .current
                    .single()
                    .onChoose()
                models
                    .await { it.chosenLabel == "S11 E17 · Key 4" }
                    .current
                    .single()
                    .onChoose()
                models.await { it.chosenLabel == "2 episodes: S11 E17, S11 E18" }.onMultipleChange(false)
                models.await { !it.isMultiple }.chosenLabel shouldBe "S11 E18 · Key 5"
            }
        }

        test("another show is searched for with the name in the folder") {
            val server = FakeServer()
            server.offers(EpisodeOptions("Making of.mkv", "I Love Lucy", isExtra = true))
            server.bodies["$ITEM/matches"] = {
                json.encodeToString(listOf(ItemMatchCandidate("wire:tv:1", "Whose Line", 1998, mediaKind = MediaKind.TV)))
            }
            server.answersWith(CommandAcceptance.Accepted(JobId(1)))
            open(server) { models ->
                val search = models.await { it.showSearch?.options != null }.showSearch.shouldNotBeNull()
                search.query shouldBe "I Love Lucy"
                search.onBack.shouldBeNull()
                server.offers(options.copy(currentIds = emptyList(), suggestedIds = emptyList(), seasonNumber = 11, isExtra = true))
                search.options
                    .shouldNotBeNull()
                    .single()
                    .onChoose()
                val model = models.await { it.hasEpisodes }
                model.showSearch.shouldBeNull()
                model.chosenLabel.shouldBeNull()
                model.canSave shouldBe false
                model.seasons.single { it.isSelected }.number shouldBe 11
                server.requests
                    .last { it.url.encodedPath == "$ITEM/episodes" }
                    .url.parameters["show"] shouldBe "wire:tv:1"

                model.onChangeShow()
                models
                    .await { it.showSearch != null }
                    .showSearch
                    .shouldNotBeNull()
                    .onBack
                    .shouldNotBeNull()()
                val back = models.await { it.showSearch == null }
                back.extraLabel shouldBe "Use as an extra of Whose Line Is It Anyway?"
                back.onSaveAsExtra()
                awaitDone()
            }
            server.sentMatch() shouldBe ItemMatchRequest("wire:tv:1")
        }

        test("episodes that couldn't be loaded are asked for again") {
            val server = FakeServer()
            open(server) { models ->
                val failed = models.await { it.onRetry != null }
                failed.run { listOf(isLoading, canChangeShow, showTitle) } shouldBe listOf(false, true, null)
                server.offers(options)
                failed.onRetry.shouldNotBeNull()()
                models.await { it.hasEpisodes }.error.shouldBeNull()
            }
        }

        test("a show that can't be loaded is left again") {
            val server = FakeServer()
            server.offers(options)
            server.bodies["$ITEM/matches"] = {
                json.encodeToString(listOf(ItemMatchCandidate("wire:tv:2", "Whose Line UK", 1988, mediaKind = MediaKind.TV)))
            }
            open(server) { models ->
                models.await { it.hasEpisodes }.onChangeShow()
                val search = models.await { it.showSearch?.options != null }.showSearch.shouldNotBeNull()
                server.bodies -= "$ITEM/episodes"
                search.options
                    .shouldNotBeNull()
                    .single()
                    .onChoose()
                val failed = models.await { it.onRetry != null }
                failed.error shouldBe "Couldn't load the episodes. Try again."
                failed.showSearch?.onBack.shouldNotBeNull()()
                val model = models.await { it.showSearch == null }
                model.showTitle shouldBe "Whose Line Is It Anyway? (1998)"
                model.onRetry.shouldBeNull()
                model.error.shouldBeNull()
            }
        }

        test("a missing file isn't taken for an older server") {
            val server = FakeServer()
            server.missing += "$ITEM/episodes"
            server.bodies[ITEM] = { "" }
            open(server) { models ->
                val failed = models.await { it.error != null }
                failed.error shouldBe "Update your server to choose episodes."
                failed.canChangeShow shouldBe false
            }
            server.missing += ITEM
            open(server) { models -> models.await { it.error != null }.error shouldBe "This file doesn't exist anymore." }
        }
    })
