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
package anystream.presentation.manage

import anystream.client.json
import anystream.models.ImageType
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.EditedField
import anystream.models.api.ImageOption
import anystream.models.api.ImageOptionsResponse
import anystream.models.api.ImageOrigin
import anystream.models.api.ItemMatchCandidate
import anystream.models.api.MediaEditBody
import anystream.models.api.MediaEditResponse
import anystream.models.api.MediaField
import anystream.models.api.MusicMatch
import anystream.models.api.MusicMatchesResponse
import anystream.models.api.ProblemGroupResult
import anystream.models.api.ShowMatchProgress
import anystream.models.api.ShowMatchesResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration.Companion.seconds

private val album = ManagedTitle(MetadataId("a"), MediaType.MUSIC_ALBUM, "Album", "Artist")

class ManagementTest :
    FunSpec({
        var changes = 0

        fun manage(
            server: FakeServer,
            permission: Permission = Permission.ManageCollection,
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            changes = 0
            val client = server.client()
            server.session.writePermissions(setOf(permission))
            present({ produceManagement(client, onChange = { changes++ }) }, block)
        }

        suspend fun StateFlow<Any>.open(
            action: ManagementAction,
            title: ManagedTitle = album,
        ) = awaitModel<ManagementModel> { it.actions.isNotEmpty() }.onAction(title, action)

        suspend fun FakeServer.sent() =
            requests
                .filter { it.method != HttpMethod.Get }
                .map { Triple(it.method.value, it.url.encodedPath, it.body.toByteArray().decodeToString()) }

        test("only those who manage the library can change something, and only what fits") {
            manage(FakeServer(), Permission.ViewCollection) { it.awaitModel<ManagementModel>().actions shouldBe emptyList() }
            manage(FakeServer()) { models ->
                val model = models.awaitModel<ManagementModel> { it.actions.isNotEmpty() }
                model.actionsFor(MediaType.MUSIC_ALBUM) shouldBe
                    listOf(ManagementAction.EDIT, ManagementAction.ARTWORK, ManagementAction.MATCH, ManagementAction.REFRESH)
                model.actionsFor(MediaType.MUSIC_TRACK) shouldBe listOf(ManagementAction.EDIT)
                model.actionsFor(MediaType.TV_SHOW) shouldBe
                    listOf(ManagementAction.EDIT, ManagementAction.ARTWORK, ManagementAction.MATCH, ManagementAction.RENAME)
                model.actionsFor(MediaType.TV_SEASON) shouldBe
                    listOf(ManagementAction.EDIT, ManagementAction.ARTWORK, ManagementAction.RENAME)
                model.actionsFor(MediaType.MOVIE) shouldBe listOf(ManagementAction.EDIT, ManagementAction.ARTWORK, ManagementAction.RENAME)
            }
        }

        test("only what was edited is saved, and nothing without a title") {
            val server = FakeServer()
            server.bodies["/api/media/a/edit"] = {
                json.encodeToString(
                    MediaEditResponse(
                        mapOf(
                            MediaField.TITLE to EditedField("Album"),
                            MediaField.ARTIST to EditedField("Mine", isLocked = true, original = "Artist"),
                            MediaField.YEAR to EditedField("1999"),
                        ),
                    ),
                )
            }
            manage(server) { models ->
                suspend fun edited(isReady: (EditDetailsModel) -> Boolean) =
                    models.awaitModel<ManagementModel> { it.editing?.let(isReady) == true }.editing.shouldNotBeNull()

                models.open(ManagementAction.EDIT)
                val (title, artist) = edited { it.fields != null }.fields.shouldNotBeNull()
                artist.isLocked shouldBe true
                title.onChange(" ")
                edited { !it.canSave }.onSave()
                server.sent() shouldBe emptyList()
                title.onChange("Better")
                artist.onUndo()
                val undone = edited { it.canSave && it.fields!![1].text == "Artist" }
                undone.fields!!.map { it.isLocked } shouldBe listOf(true, false, false)

                server.statuses["/api/media/a/edit"] = HttpStatusCode.UnprocessableEntity
                undone.onSave()
                edited { it.error == "One of these values isn't valid. Check them and try again." && !it.isSaving }.onSave
                server.statuses.clear()
                edited { !it.isSaving }.onSave()
                models.awaitModel<ManagementModel> { it.editing == null }
                changes shouldBe 1
            }
            json.decodeFromString<MediaEditBody>(server.sent().last().third).fields shouldBe
                mapOf(MediaField.TITLE to "Better", MediaField.ARTIST to null)
        }

        test("an album is searched for by its names, and another one is chosen") {
            val server = FakeServer()
            val path = "/api/media/a/music-matches"
            server.bodies[path] = {
                val matches = listOf(MusicMatch("1", "Album", "Artist", year = 1999), MusicMatch("2", "Album", description = "Live"))
                json.encodeToString(MusicMatchesResponse(matches, currentId = "1"))
            }
            manage(server) { models ->
                models.open(ManagementAction.MATCH)
                val found = models
                    .awaitModel<ManagementModel> { it.matching?.options != null && !it.matching.isBusy }
                    .matching
                    .shouldNotBeNull()
                found.options!!.map { Triple(it.id, it.detail, it.isCurrent) } shouldBe
                    listOf(Triple("1", "Artist · 1999", true), Triple("2", "Live", false))
                server.requests
                    .last { it.url.encodedPath == path }
                    .url.parameters
                    .run { get("title") to get("artist") } shouldBe
                    ("Album" to "Artist")
                found.options.last().onChoose()
                models.awaitModel<ManagementModel> { it.matching == null }
                changes shouldBe 1

                models.open(ManagementAction.MATCH)
                models.awaitModel<ManagementModel> { it.matching?.options != null && !it.matching.isBusy }.matching!!.onFindAutomatically()
                models.awaitModel<ManagementModel> { it.matching == null }
            }
            server.sent().map { it.first to it.second } shouldBe listOf("PUT" to path, "PUT" to path)
            server.sent().first().third shouldBe """{"id":"2"}"""
        }

        test("the files of a show are matched with another one, which goes on in the background") {
            val server = FakeServer()
            val path = "/api/media/s/show-matches"
            val matches = listOf(
                ItemMatchCandidate("wire:tv:1", "Bleach", year = 2004),
                ItemMatchCandidate("wire:tv:2", "Bleach", year = 2022, posterUrl = "https://a.test/b.jpg"),
            )
            server.bodies[path] = { json.encodeToString(ShowMatchesResponse(matches, currentId = "wire:tv:1")) }
            manage(server) { models ->
                suspend fun finder() =
                    models.awaitModel<ManagementModel> { it.matching?.options != null && !it.matching.isBusy }.matching.shouldNotBeNull()

                models.open(ManagementAction.MATCH, ManagedTitle(MetadataId("s"), MediaType.TV_SHOW, "Bleach"))
                val found = finder()
                found.kind.canFindAutomatically shouldBe false
                found.options!!.map { listOf(it.title, it.detail, it.pictureUrl, it.isCurrent) } shouldBe
                    listOf(listOf("Bleach", "2004", null, true), listOf("Bleach", "2022", "https://a.test/b.jpg", false))

                server.bodies[path] = { json.encodeToString(ProblemGroupResult(files = 0, skipped = 3)) }
                found.options.last().onChoose()
                models
                    .awaitModel<ManagementModel> { it.matching?.message != null && !it.matching.isBusy }
                    .matching!!
                    .message shouldBe "The files are still being processed. Try again later."
                changes shouldBe 0

                server.bodies[path] = { json.encodeToString(ProblemGroupResult(files = 12, skipped = 1)) }
                val progress = "$path/progress"
                server.bodies[progress] = { json.encodeToString(ShowMatchProgress(isMatching = true)) }
                finder().options!!.last().onChoose()
                val done = models.awaitModel<ManagementModel> { it.matching == null && it.feedback != null }
                done.feedback!!.run { title to detail } shouldBe
                    ("Matching 12 files with Bleach" to "1 file skipped, still being processed")
                done.onFeedbackShown()
                models.awaitModel<ManagementModel> { it.feedback == null }
                // The page only changes with the files.
                changes shouldBe 0
                server.bodies[progress] = { json.encodeToString(ShowMatchProgress(isMatching = false)) }
                eventually(10.seconds) { changes shouldBe 1 }
            }
            server.sent().last() shouldBe Triple("PUT", path, """{"remoteId":"wire:tv:2"}""")
        }

        test("the page still follows a match when its dialog was closed too early") {
            val server = FakeServer()
            val path = "/api/media/s/show-matches"
            server.bodies[path] = { json.encodeToString(ShowMatchesResponse(listOf(ItemMatchCandidate("wire:tv:2", "Bleach")))) }
            server.bodies["$path/progress"] = { json.encodeToString(ShowMatchProgress(isMatching = false)) }
            manage(server) { models ->
                models.open(ManagementAction.MATCH, ManagedTitle(MetadataId("s"), MediaType.TV_SHOW, "Bleach"))
                val finder = models.awaitModel<ManagementModel> { it.matching?.options != null && !it.matching.isBusy }.matching!!
                server.bodies[path] = { json.encodeToString(ProblemGroupResult(files = 12)) }
                finder.options!!.single().onChoose()
                finder.onDismiss()
                models.awaitModel<ManagementModel> { it.feedback != null }.feedback!!.title shouldBe "Matching 12 files with Bleach"
                eventually(10.seconds) { changes shouldBe 1 }
            }
        }

        test("a match whose details follow later is told") {
            val server = FakeServer()
            val path = "/api/media/a/music-matches"
            server.bodies[path] = {
                json.encodeToString(MusicMatchesResponse(listOf(MusicMatch("1", "Album"), MusicMatch("2", "Album")), currentId = "1"))
            }
            manage(server) { models ->
                models.open(ManagementAction.MATCH)
                val found = models.awaitModel<ManagementModel> { it.matching?.options != null && !it.matching.isBusy }.matching!!
                server.statuses[path] = HttpStatusCode.Accepted
                found.options!!.last().onChoose()
                val chosen = models.awaitModel<ManagementModel> { it.matching?.message != null && !it.matching.isBusy }.matching!!
                chosen.message shouldBe "The match was changed. Its details will be added as soon as they're available."
                chosen.options!!.map { it.isCurrent } shouldBe listOf(false, true)
                changes shouldBe 1
            }
        }

        test("another search replaces one that takes long") {
            val server = FakeServer()
            val path = "/api/media/a/music-matches"
            server.bodies[path] = { awaitCancellation() }
            manage(server) { models ->
                models.open(ManagementAction.MATCH)
                models.awaitModel<ManagementModel> { it.matching?.isSearching == true }.matching!!.onTitleChange("Better")
                server.bodies[path] = { json.encodeToString(MusicMatchesResponse(listOf(MusicMatch("1", "Better")))) }
                models.awaitModel<ManagementModel> { it.matching?.title == "Better" && it.matching.canSearch }.matching!!.onSearch()
                models
                    .awaitModel<ManagementModel> { it.matching?.isBusy == false }
                    .matching!!
                    .options!!
                    .map { it.title } shouldBe listOf("Better")
            }
        }

        test("that nothing was found is told") {
            val server = FakeServer()
            server.bodies["/api/media/a/music-matches"] = { json.encodeToString(MusicMatchesResponse(emptyList())) }
            manage(server) { models ->
                models.open(ManagementAction.MATCH, album.copy(type = MediaType.MUSIC_ARTIST))
                models
                    .awaitModel<ManagementModel> { it.matching?.message != null }
                    .matching!!
                    .message shouldBe "No matches found. Check the spelling."
            }
        }

        test("logos are listed as wide pictures") {
            val server = FakeServer()
            val logo = ImageOption(ImageType.LOGO, ImageOrigin.PROVIDER, id = "own", isShown = true)
            server.bodies["/api/media/a/images"] = {
                json.encodeToString(ImageOptionsResponse(listOf(ImageType.POSTER, ImageType.LOGO), listOf(logo), emptySet()))
            }
            manage(server) { models ->
                models.open(ManagementAction.ARTWORK)
                val section = models
                    .awaitModel<ManagementModel> { it.artwork?.sections != null }
                    .artwork!!
                    .sections!!
                    .last()
                section.name to section.ratio shouldBe ("Logo" to 16f / 9)
                section.options.single().url shouldContain "/logo.jpg?width=640&image=own"
            }
        }

        test("another cover is chosen and given back") {
            val server = FakeServer()
            val shown = ImageOption(ImageType.POSTER, ImageOrigin.LOCAL, id = "own", isShown = true)
            val other = ImageOption(ImageType.POSTER, ImageOrigin.PROVIDER, url = "https://a.test/b.jpg", width = 600, height = 600)
            server.bodies["/api/media/a/images"] = {
                json.encodeToString(ImageOptionsResponse(listOf(ImageType.POSTER), listOf(shown, other), setOf(ImageType.POSTER)))
            }
            server.bodies["/api/media/a/images/poster"] = { "" }
            manage(server) { models ->
                suspend fun section(): ArtworkSection {
                    // What was changed before is saved then.
                    delay(1.seconds)
                    return models
                        .awaitModel<ManagementModel> { it.artwork?.sections != null }
                        .artwork!!
                        .sections!!
                        .single()
                }
                models.open(ManagementAction.ARTWORK)
                section().run {
                    name to ratio shouldBe ("Cover" to 1f)
                    options.map { it.caption } shouldBe listOf("Local file", "600 × 600")
                    options.first().onChoose()
                }
                server.sent() shouldBe emptyList()
                section().options.last().onChoose()
                section().onReset.shouldNotBeNull()()
                section()
                changes shouldBe 2
                models.awaitModel<ManagementModel>().artwork!!.onDismiss()
                models.awaitModel<ManagementModel> { it.artwork == null }.feedback.shouldBeNull()
            }
            server.sent().map { it.first } shouldBe listOf("PUT", "DELETE")
        }
    })
