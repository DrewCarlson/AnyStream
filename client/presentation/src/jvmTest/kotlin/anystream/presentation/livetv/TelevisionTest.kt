/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.presentation.livetv

import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.api.ChannelBlock
import anystream.models.api.ChannelDefinition
import anystream.models.api.ChannelEditor
import anystream.models.api.ChannelPick
import anystream.models.api.ChannelPreview
import anystream.models.api.ChannelTemplate
import anystream.models.api.TvAiring
import anystream.models.api.TvChannel
import anystream.models.api.TvGuide
import anystream.models.api.TvPlayback
import anystream.models.api.TvPreference
import anystream.models.api.TvRow
import anystream.presentation.FakeServer
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val GUIDE = "/api/live-tv/guide"
private const val EDITOR = "/api/live-tv/editor"
private const val TUNE = "/api/live-tv/tune"
private const val SEARCH = "/api/live-tv/search"
private const val PREVIEW = "/api/live-tv/preview"
private const val CHANNELS = "/api/live-tv/channels"
private const val MINUTE = 60_000L
private const val HALF_HOUR = 30 * MINUTE

/** Five minutes after a half hour. */
private const val NOW = 1_000_000 * HALF_HOUR + 5 * MINUTE
private const val START = 1_000_000 * HALF_HOUR
private val clock: ClockText = { "t${(it.toEpochMilliseconds() - START) / MINUTE}" }

private fun airing(
    channel: String,
    start: Int,
    end: Int,
    title: String,
    actions: Set<String> = setOf("watch"),
) = TvAiring("$channel:$start:$title", channel, START + start * MINUTE, START + end * MINUTE, title, actions = actions)

private fun row(
    id: String,
    vararg programs: TvAiring,
    preference: TvPreference = TvPreference(),
    groups: List<String> = emptyList(),
) = TvRow(TvChannel(id, id, groups = groups, actions = setOf("watch")), programs.toList(), preference)

private class Setup(
    vararg rows: TvRow,
) {
    val server = FakeServer()
    val played = mutableListOf<TvPlayback>()
    val client = server.client()
    val tv = Television(client.liveTv, CoroutineScope(Dispatchers.Unconfined), onPlay = played::add, onOpenTitle = {})
    val window get() = tv.window(120.minutes)

    /** The client also loads the libraries by itself. */
    val guideRequests get() = server.requests.filter { it.url.encodedPath == GUIDE }

    init {
        tv.timeZones = TimeZones("Europe/Berlin") { listOf("America/New_York", "Europe/Berlin") }
        showRows(*rows)
    }

    fun showRows(vararg rows: TvRow) {
        server.bodies[GUIDE] = { json.encodeToString(TvGuide(NOW, rows.toList(), canManage = true)) }
    }

    fun answer(
        path: String,
        body: String,
    ) {
        server.bodies[path] = { body }
    }

    /** The answers can arrive on another thread. */
    suspend fun settle() = withContext(Dispatchers.Default) { withTimeout(10.seconds) { while (tv.isBusy) delay(1) } }

    suspend fun edit(
        definitions: List<ChannelDefinition> = emptyList(),
        templates: List<ChannelTemplate> = emptyList(),
        owners: Map<String, String> = emptyMap(),
    ) {
        val counts = templates.associate { it.id to 1 }
        answer(EDITOR, json.encodeToString(ChannelEditor(definitions, templates, counts, zone = "UTC", owners = owners)))
        tv.openEditor()
        settle()
    }

    fun lineKeys(): List<String> = tv.editorLines(clock).map { it.key }

    fun line(key: String): EditorLine = tv.editorLines(clock).first { it.key == key }

    suspend fun press(
        key: String,
        label: String,
    ) {
        line(key).buttons.first { it.label == label }.onClick()
        settle()
    }

    suspend fun press(type: TvActionType) {
        tv.details
            .shouldNotBeNull()
            .actions
            .first { it.type == type }
            .onClick()
        settle()
    }

    suspend fun open(tab: EditorTab) {
        tv.openTab(tab)
        settle()
    }

    suspend fun save() {
        tv.save()
        settle()
    }
}

private fun playback(channel: String) =
    TvPlayback(TvChannel(channel, channel), airing(channel, 0, 60, "Film"), NOW, 0, file = MediaLinkId("file $channel"))

class TelevisionTest :
    FunSpec({
        test("the guide starts at the last half hour and tells what is missing") {
            runTest {
                val setup = Setup(row("a", airing("a", 30, 60, "Film")))
                setup.tv.refresh()
                setup.window shouldBe GuideWindow(START, START + 120 * MINUTE)
                setup.guideRequests
                    .last()
                    .url.parameters["from"] shouldBe START.toString()
                setup.tv.cells(setup.tv.rows(setup.window).single(), setup.window).map { it.text } shouldContainExactly
                    listOf("No listings", "Film", "No listings")
            }
        }

        test("a channel that moves to the next page while the guide is loaded is only shown once") {
            runTest {
                val setup = Setup()
                setup.server.bodies[GUIDE] = {
                    val isFirst = setup.guideRequests
                        .last()
                        .url.parameters["page"] == "0"
                    val rows = if (isFirst) listOf(row("a"), row("b")) else listOf(row("b"), row("c"))
                    json.encodeToString(TvGuide(NOW, rows, nextPage = if (isFirst) 1 else null))
                }
                setup.tv.refresh()
                setup.tv.rows(setup.window).map { it.channel.id } shouldBe listOf("a", "b", "c")
            }
        }

        test("a guide that can't be updated tells it until it can") {
            runTest {
                val setup = Setup(row("a"))
                setup.tv.refresh()
                setup.tv.isOutdated.shouldBeFalse()
                setup.server.bodies.remove(GUIDE)
                setup.tv.refresh()
                setup.tv.isOutdated.shouldBeTrue()
                setup.showRows(row("a"))
                setup.tv.refresh()
                setup.tv.isOutdated.shouldBeFalse()
            }
        }

        test("what isn't loaded isn't called empty") {
            runTest {
                val setup = Setup(row("a"))
                setup.tv.refresh()
                setup.server.bodies.remove(GUIDE)
                repeat(3) { setup.tv.goLater(setup.window) }
                setup.tv.refresh()
                val cells = setup.tv.cells(setup.tv.rows(setup.window).single(), setup.window)
                cells.map { it.text } shouldContainExactly listOf("Couldn't load")
            }
        }

        test("a server without live TV is only asked once") {
            runTest {
                val setup = Setup()
                setup.server.missing += GUIDE
                setup.tv.keepCurrent()
                setup.tv.isUnsupported.shouldBeTrue()
                setup.guideRequests.size shouldBe 1
            }
        }

        test("only filters that change something are offered") {
            runTest {
                val setup = Setup(row("a"), row("b"))
                setup.tv.refresh()
                setup.tv.filters shouldBe listOf(GuideFilter.ALL)
                // A group can be called like one of the others.
                val favorite = TvPreference(favorite = true)
                setup.showRows(
                    row("a", preference = favorite),
                    row("b", groups = listOf("Favorites")),
                    row("c", preference = TvPreference(hidden = true)),
                )
                setup.tv.refresh()
                setup.tv.filters.map { it.type } shouldContainExactly
                    listOf(GuideFilter.Type.ALL, GuideFilter.Type.FAVORITES, GuideFilter.Type.GROUP, GuideFilter.Type.HIDDEN)
                setup.tv.choose(setup.tv.filters[2])
                setup.tv.rows(setup.window).map { it.channel.id } shouldBe listOf("b")
                setup.tv.choose(setup.tv.filters[1])
                setup.tv.rows(setup.window).map { it.channel.id } shouldBe listOf("a")
                // Nothing is left of it.
                setup.showRows(row("a"), row("b"))
                setup.tv.refresh()
                setup.tv.rows(setup.window).size shouldBe 2
            }
        }

        test("the search finds channels and what is on in the shown time") {
            runTest {
                val late = airing("c", 150, 180, "Late news")
                val setup = Setup(row("News"), row("b", airing("b", 0, 60, "Old news")), row("c", late))
                setup.tv.refresh()
                setup.tv.search = "news"
                setup.tv.rows(setup.window).map { it.channel.id } shouldBe listOf("News", "b")
            }
        }

        test("the focus starts at the channel that was watched last") {
            runTest {
                fun watched(
                    id: String,
                    at: Long,
                ) = row(id, preference = TvPreference(lastViewed = at))
                val setup = Setup(row("a"), watched("b", at = 5), watched("c", at = 3))
                setup.tv.refresh()
                setup.tv.lastChannel(setup.tv.rows(setup.window)) shouldBe "b"
            }
        }

        test("a channel that is off air tells until when") {
            runTest {
                val setup = Setup(row("a"))
                setup.tv.refresh()
                val next = airing("a", 90, 120, "Film")
                val offAir = TvPlayback(TvChannel("a", "a"), airing("a", 0, 90, "Off air"), NOW, 0, next = next)
                setup.answer(TUNE, json.encodeToString(offAir))
                var failed = 0
                setup.tv.watch("a") { failed++ }
                setup.settle()
                setup.played.size shouldBe 0
                failed shouldBe 1
                setup.tv.notice?.text(clock) shouldBe "Off air until t90. Next: Film at t90."
            }
        }

        test("a channel isn't played anymore after its details were closed, or when the user has gone on") {
            runTest {
                val setup = Setup(row("a", airing("a", 0, 60, "Film")))
                setup.tv.refresh()
                val answer = CompletableDeferred<String>()
                setup.server.bodies[TUNE] = { answer.await() }
                setup.tv.select(setup.tv.rows(setup.window).single(), null)
                setup.tv.details
                    .shouldNotBeNull()
                    .actions
                    .first { it.type == TvActionType.WATCH }
                    .onClick()
                setup.tv.isBusy.shouldBeTrue()
                setup.tv.dismiss()
                setup.tv.isBusy.shouldBeFalse()
                var isWanted = true
                setup.tv.watch("a", isWanted = { isWanted })
                isWanted = false
                answer.complete(json.encodeToString(playback("a")))
                setup.settle()
                setup.played.size shouldBe 0
                setup.tv.watch("a")
                setup.settle()
                setup.played.map { it.channel.id } shouldBe listOf("a")
            }
        }

        test("a channel is played while something else is loaded") {
            runTest {
                val setup = Setup()
                setup.edit()
                setup.press("new", "New channel")
                val preview = CompletableDeferred<String>()
                setup.server.bodies[PREVIEW] = { preview.await() }
                setup.answer(TUNE, json.encodeToString(playback("a")))
                setup.tv.openTab(EditorTab.PREVIEW)
                setup.tv.watch("a")
                preview.complete(json.encodeToString(ChannelPreview(emptyList(), emptyList(), hours = 0)))
                setup.settle()
                setup.played.map { it.channel.id } shouldBe listOf("a")
                setup.tv.draft?.tab shouldBe EditorTab.PREVIEW
            }
        }

        test("a favorite is saved although watching has changed the preferences") {
            runTest {
                val setup = Setup(row("a", preference = TvPreference(revision = 1)))
                setup.tv.refresh()
                setup.tv.select(setup.tv.rows(setup.window).single(), null)
                val path = "/api/live-tv/preferences/a"
                setup.server.statuses[path] = HttpStatusCode.Conflict
                setup.server.bodies[path] = {
                    // The guide that is loaded after the conflict has the latest.
                    setup.showRows(row("a", preference = TvPreference(revision = 2, lastViewed = NOW)))
                    val isFirst = setup.server.requests.count { it.method == HttpMethod.Put } == 1
                    if (!isFirst) setup.server.statuses.remove(path)
                    json.encodeToString(TvPreference(favorite = true, revision = 3))
                }
                setup.press(TvActionType.FAVORITE)
                setup.server.requests.count { it.method == HttpMethod.Put } shouldBe 2
                setup.tv.notice.shouldBeNull()
            }
        }

        test("a failed change is told and can be tried again") {
            runTest {
                val setup = Setup(row("a"))
                setup.tv.refresh()
                setup.tv.select(setup.tv.rows(setup.window).single(), null)
                setup.press(TvActionType.HIDE)
                setup.tv.notice.shouldBeInstanceOf<TvNotice.Message>()
                setup.tv.isBusy.shouldBeFalse()
                setup.tv.details.shouldNotBeNull()
            }
        }

        test("going back asks before changes are lost") {
            runTest {
                val setup = Setup()
                setup.edit()
                setup.press("new", "New channel")
                setup.tv.goBack()
                setup.tv.draft.shouldBeNull()
                setup.press("new", "New channel")
                setup
                    .line("name")
                    .field
                    .shouldNotBeNull()
                    .onChange("Cinema")
                setup.tv.goBack()
                setup.tv.draft?.title shouldBe "Cinema"
                val question = setup.tv.question.shouldNotBeNull()
                question.title shouldBe "Discard your changes?"
                question.onConfirm()
                setup.tv.draft.shouldBeNull()
                setup.tv.isEditing.shouldBeTrue()
                setup.tv.goBack()
                setup.tv.isEditing.shouldBeFalse()
            }
        }

        test("a new channel uses the time zone of the device, another one can be searched") {
            runTest {
                val setup = Setup()
                setup.edit()
                setup.press("new", "New channel")
                setup.open(EditorTab.SCHEDULE)
                setup.line("zone").run { text to detail } shouldBe ("Time zone: Europe/Berlin" to null)
                setup.press("zone", "Change")
                setup
                    .line("zone search")
                    .field
                    .shouldNotBeNull()
                    .onChange("new york")
                setup.press("zones", "America/New York")
                setup.line("zone").text shouldBe "Time zone: America/New York"
                setup.line("zone").detail.shouldNotBeNull()
            }
        }

        test("the server tells why a channel can't be saved") {
            runTest {
                val setup = Setup()
                setup.edit()
                setup.press("new", "New channel")
                setup.save()
                setup.tv.notice shouldBe TvNotice.Message("Enter a name for the channel.")
                setup
                    .line("name")
                    .field
                    .shouldNotBeNull()
                    .onChange("Cinema")
                setup.answer(CHANNELS, "Two blocks start at the same time.")
                setup.server.statuses[CHANNELS] = HttpStatusCode.UnprocessableEntity
                setup.save()
                setup.tv.notice shouldBe TvNotice.Message("Two blocks start at the same time.")
                setup.tv.draft?.title shouldBe "Cinema"
            }
        }

        test("the guide shows at once what was saved or deleted") {
            runTest {
                val setup = Setup()
                setup.tv.refresh()
                setup.tv.goTo(setup.tv.days[2])
                setup.edit()
                setup.press("new", "New channel")
                setup
                    .line("name")
                    .field
                    .shouldNotBeNull()
                    .onChange("Cinema")
                val saved = ChannelDefinition("a", 1, "Cinema")
                setup.answer(CHANNELS, json.encodeToString(saved))
                setup.showRows(row("a"))
                setup.save()
                setup.tv.offset shouldBe 0
                setup.tv.hasChannels.shouldBeTrue()
                setup.guideRequests
                    .last()
                    .url.parameters["from"] shouldBe START.toString()

                setup.edit(listOf(saved))
                setup.press("channel a", "Edit")
                setup.open(EditorTab.CHANNEL)
                setup.press("delete", "Delete channel")
                setup.answer("$CHANNELS/a", "")
                setup.showRows()
                setup.tv.question
                    .shouldNotBeNull()
                    .onConfirm()
                setup.settle()
                setup.tv.isEditing.shouldBeFalse()
                setup.tv.hasChannels.shouldBeFalse()
            }
        }

        test("a conflict keeps what was entered until the user decides") {
            runTest {
                val setup = Setup()
                setup.edit(listOf(ChannelDefinition("a", 1, "Old")))
                setup.press("channel a", "Edit")
                setup
                    .line("name")
                    .field
                    .shouldNotBeNull()
                    .onChange("Mine")
                val latest = ChannelEditor(listOf(ChannelDefinition("a", 2, "Theirs")), emptyList(), emptyMap(), "UTC")
                setup.answer(EDITOR, json.encodeToString(latest))
                setup.answer(CHANNELS, "")
                setup.server.statuses[CHANNELS] = HttpStatusCode.Conflict
                setup.save()
                setup.tv.draft?.title shouldBe "Mine"
                setup.server.statuses.remove(CHANNELS)
                setup.answer(CHANNELS, json.encodeToString(ChannelDefinition("a", 3, "Mine")))
                setup.press("conflict", "Save my version")
                setup.tv.isEditing.shouldBeFalse()
            }
        }

        test("the channels of others name their owner") {
            runTest {
                val setup = Setup()
                setup.edit(listOf(ChannelDefinition("a", 1, "Own"), ChannelDefinition("b", 1, "Shared")), owners = mapOf("b" to "Anna"))
                setup.line("channel a").detail.shouldBeNull()
                setup.line("channel b").detail shouldBe "Created by Anna"
            }
        }

        test("everybody but the owner can be chosen to watch, and the search is for the owner's playlists") {
            runTest {
                val setup = Setup()
                val editor = ChannelEditor(
                    definitions = listOf(ChannelDefinition("a", 1, "Own"), ChannelDefinition("b", 1, "Shared", viewers = setOf("child"))),
                    templates = emptyList(),
                    counts = emptyMap(),
                    zone = "UTC",
                    profiles = mapOf("me" to "Ben", "anna" to "Anna", "child" to "Emma"),
                    owners = mapOf("b" to "Anna"),
                    userId = "me",
                )
                setup.answer(EDITOR, json.encodeToString(editor))
                setup.answer(SEARCH, "[]")

                suspend fun open(channel: String) {
                    setup.tv.openEditor()
                    setup.settle()
                    setup.press("channel $channel", "Edit")
                    setup.open(EditorTab.CHANNEL)
                }
                open("a")
                setup.line("viewers").buttons.map { it.label } shouldBe listOf("Anna", "Emma")
                setup.line("viewers").detail shouldBe "You can always watch it"
                setup.tv.closeEditor()
                open("b")
                setup.line("viewers").buttons.map { it.label } shouldBe listOf("Ben", "Emma")
                setup.line("viewers").detail shouldBe "Anna can always watch it"
                setup.open(EditorTab.CONTENT)
                setup.press("search", "Search")
                setup.server.requests
                    .last()
                    .url.parameters["channel"] shouldBe "b"
            }
        }

        test("another revision of a template keeps what the user has changed") {
            val former = ChannelTemplate("t", "Old", turns = 1, blocks = listOf(ChannelBlock(60)), formats = setOf("Shows", "Movies"))
            val next = former.copy(name = "New", revision = 2, turns = 3, blocks = listOf(ChannelBlock(120)), continuous = false)
            val channel = former.toDefinition("UTC")
            channel.withTemplate(former, next) shouldBe next.toDefinition("UTC")
            val changed = channel.copy(name = "Mine", turns = 2).withTemplate(former, next)
            changed.name shouldBe "Mine"
            changed.turns shouldBe 2
            changed.blocks shouldBe next.blocks
            changed.continuous shouldBe false
        }

        test("an update of a template can be undone") {
            runTest {
                val former = ChannelTemplate("t", "Old", turns = 1)
                val next = former.copy(name = "New", revision = 2, turns = 3)
                val setup = Setup()
                setup.edit(listOf(former.toDefinition("UTC").copy(id = "a", revision = 1)), templates = listOf(next))
                setup.press("channel a", "Edit")
                setup.press("template", "Update")
                setup.tv.draft?.title shouldBe "New"
                setup.line("template").buttons.map { it.label } shouldNotContain "Update"
                setup.press("template", "Undo update")
                setup.tv.draft?.title shouldBe "Old"
                setup.line("template").buttons.map { it.label } shouldContain "Update"
            }
        }

        test("the preview tells what never plays, and excluding a title stays there") {
            runTest {
                val setup = Setup()
                setup.edit()
                setup.press("new", "New channel")
                val preview = ChannelPreview(
                    matches = listOf(ChannelPick("film", "Film", "Genre")),
                    programs = listOf(airing("", 0, 60, "Film")),
                    hours = 1,
                    omitted = listOf("Long film"),
                )
                setup.answer(PREVIEW, json.encodeToString(preview))
                setup.open(EditorTab.PREVIEW)
                setup.line("omitted").detail shouldBe "Long film"
                setup.lineKeys() shouldNotContain "zone note"
                setup.server.bodies.remove(PREVIEW)
                setup.press("match film", "Exclude")
                setup.lineKeys().first() shouldBe "outdated"
                // The list would lose its place without its lines.
                var keysMeanwhile = emptyList<String>()
                setup.server.bodies[PREVIEW] = {
                    keysMeanwhile = setup.lineKeys()
                    json.encodeToString(preview.copy(matches = emptyList()))
                }
                setup.press("outdated", "Update preview")
                keysMeanwhile shouldContain "match film"
                keysMeanwhile shouldNotContain "outdated"
                setup.lineKeys() shouldNotContain "match film"
                setup.tv.draft?.tab shouldBe EditorTab.PREVIEW
                setup.tv.draft
                    ?.config
                    ?.exclude shouldBe setOf("film")
            }
        }

        test("only shows that take turns can come more often") {
            runTest {
                val setup = Setup()
                setup.edit()
                setup.press("new", "New channel")
                setup.open(EditorTab.SCHEDULE)
                val episode = airing("", 0, 30, "Show").copy(episode = "Pilot")
                val preview = ChannelPreview(
                    matches = listOf(ChannelPick("show", "Show", "Genre"), ChannelPick("film", "Film", "Genre")),
                    programs = listOf(episode, airing("", 30, 60, "Film")),
                    hours = 1,
                )
                setup.answer(PREVIEW, json.encodeToString(preview))
                setup.press("weights", "Choose shows")
                setup.tv.draft?.tab shouldBe EditorTab.SCHEDULE
                setup.tv
                    .editorLines(clock)
                    .map { it.key }
                    .filter { it.startsWith("weight ") } shouldBe listOf("weight show")
                setup.press("weight show", "+")
                setup.tv.draft
                    ?.config
                    ?.weights shouldBe mapOf("show" to 2)
                setup.press("order", "Marathon")
                setup.tv
                    .editorLines(clock)
                    .none { it.key.startsWith("weight") }
                    .shouldBeTrue()
            }
        }

        test("only what has an effect on the order is offered") {
            runTest {
                val setup = Setup()
                setup.edit()
                setup.press("new", "New channel")
                setup.press("format", "Movies")
                setup.open(EditorTab.SCHEDULE)
                setup.lineKeys() shouldContain "turns"
                setup.lineKeys() shouldNotContain "weights"
                setup.press("order", "In order")
                setup.lineKeys() shouldNotContain "turns"
                setup.lineKeys() shouldNotContain "movies"
                setup.lineKeys() shouldContain "cooldown"
            }
        }

        test("a channel without shows tells that there are none to choose") {
            runTest {
                val setup = Setup()
                setup.edit()
                setup.press("new", "New channel")
                setup.open(EditorTab.SCHEDULE)
                val preview = ChannelPreview(listOf(ChannelPick("film", "Film", "Genre")), listOf(airing("", 0, 60, "Film")), hours = 1)
                setup.answer(PREVIEW, json.encodeToString(preview))
                setup.press("weights", "Choose shows")
                setup.line("weights").detail shouldBe "No shows play on this channel."
                setup.line("weights").buttons.size shouldBe 0
            }
        }

        test("many shows are only listed while some are chosen") {
            runTest {
                val setup = Setup()
                setup.edit()
                setup.press("new", "New channel")
                val preview = ChannelPreview(
                    matches = (1..30).map { ChannelPick("$it", "Show $it", "Genre") },
                    programs = (1..30).map { airing("", it, it + 1, "Show $it").copy(episode = "Pilot") },
                    hours = 1,
                )
                setup.answer(PREVIEW, json.encodeToString(preview))
                setup.open(EditorTab.PREVIEW)
                setup.open(EditorTab.SCHEDULE)

                fun shown() = setup.lineKeys().filter { it.startsWith("weight ") }
                shown().size shouldBe 0
                setup.press("weights", "Choose shows")
                shown().size shouldBe 24
                setup.press("more shows", "Show more")
                shown().size shouldBe 30
                setup.press("weight 30", "+")
                shown().last() shouldBe "weight 30"
                setup.press("weights", "Done")
                shown() shouldBe listOf("weight 30")
                setup.press("weights", "Choose shows")
                shown().first() shouldBe "weight 30"
            }
        }

        test("a block is either weekly or on one day, which replaces the others") {
            runTest {
                val setup = Setup()
                setup.tv.refresh()
                setup.edit()
                setup.press("new", "New channel")
                setup.open(EditorTab.SCHEDULE)
                setup.press("blocks", "Add block")
                setup.line("block 0 repeat").detail.shouldBeNull()
                setup.press("block 0 repeat", "One time only")
                setup.line("block 0 repeat").detail.shouldNotBeNull()
                setup.line("block 0 date").text shouldBe "Day: Tomorrow"
                // It can't be in the past.
                setup.press("block 0 date", "A week earlier")
                setup.line("block 0 date").text shouldBe "Day: Today"
                setup.press("block 0 repeat", "Every week")
                setup.tv.draft
                    ?.config
                    ?.blocks
                    ?.single()
                    ?.date
                    .shouldBeNull()
            }
        }
    })
