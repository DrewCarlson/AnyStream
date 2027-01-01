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
package anystream.presentation.policies

import anystream.client.json
import anystream.models.Permission
import anystream.models.api.NumberStyle
import anystream.models.api.PoliciesResponse
import anystream.models.api.PolicyChoice
import anystream.models.api.PolicyEffect
import anystream.models.api.PolicyInfo
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.PolicyPreview
import anystream.models.api.PolicyPreviewBody
import anystream.models.api.ReleasePolicy
import anystream.models.api.SavePolicyBody
import anystream.models.api.SettingUnit
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.presentation.settings.things.NEW_THING
import anystream.presentation.settings.things.answer
import anystream.presentation.settings.things.count
import anystream.presentation.settings.things.sent
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.encodeToString
import kotlin.time.Duration.Companion.seconds

private const val POLICIES = "/api/policies"
private const val PREVIEW = "$POLICIES/preview"

class PolicyEditorPresenterTest :
    FunSpec({
        fun server() =
            FakeServer().apply {
                answer(POLICIES, FakePolicies.response)
                answer(PREVIEW, FakePolicies.preview)
                listOf("shows", "movies", "4k").forEach {
                    bodies["$POLICIES/$it"] = { "" }
                    answer("$POLICIES/$it/effect", PolicyEffect(0, 0))
                    bodies["$POLICIES/$it/replace"] = { "" }
                }
            }

        class Editor(
            val models: StateFlow<Any>,
            val done: List<String?>,
        ) {
            suspend fun await(isExpected: (PolicyEditorModel.Ready) -> Boolean = { true }) =
                models.awaitModel<PolicyEditorModel.Ready>(isExpected)

            suspend fun item(type: String) = await { model -> model.items.any { it.type == type } }.items.first { it.type == type }

            suspend fun awaitItem(
                type: String,
                isExpected: (PolicyItemModel) -> Boolean,
            ) = await { model -> model.items.any { it.type == type && isExpected(it) } }.items.first { it.type == type }
        }

        fun FakeServer.edit(
            id: String = "shows",
            drafts: PolicyDrafts? = null,
            block: suspend Editor.() -> Unit,
        ) {
            val presenter = PolicyEditorPresenter(client())
            session.writePermissions(setOf(Permission.Global))
            val done = mutableListOf<String?>()
            val props = PolicyEditorProps(id, onDone = { done += it }, numbers = NumberStyle.English, drafts = drafts)
            present({ presenter.model(props) }) { Editor(it, done).block() }
        }

        fun FakeServer.saved(id: String = "shows") = sent<SavePolicyBody>(HttpMethod.Put, "$POLICIES/$id").last()

        test("somebody who can't change policies doesn't get to edit one") {
            val server = server()
            val presenter = PolicyEditorPresenter(server.client())
            server.session.writePermissions(setOf(Permission.ManageTorrents))
            present({ presenter.model(PolicyEditorProps("shows", onDone = {})) }) { models ->
                models.awaitModel<PolicyEditorModel.Failed>().isForbidden shouldBe true
            }
            server.requests.none { it.url.encodedPath.startsWith(POLICIES) } shouldBe true
        }

        test("a policy shows its items, and those of newer servers only as a number") {
            server().edit {
                val model = await { it.preview.releases.isNotEmpty() }
                model.title shouldBe "Shows"
                model.items.map { it.name } shouldContainExactly
                    listOf("Picture quality", "Language", "Same group as before", "Video codec")
                model.keptText shouldBe "One item is of a newer version. It stays, but can't be changed here."
                model.items.map { it.importanceText } shouldContainExactly listOf("Highest", "High", "High", "Medium")
                model.addable.map { it.id } shouldContainExactly listOf("group", "speakers")
                model.hasChanges shouldBe false
                model.canSave shouldBe false
                model.times.map { "${it.amount} ${it.unit.plural}" } shouldContainExactly listOf("10 minutes", "30 minutes", "30 days")
                model.preview.shortText shouldBe "FOX would be taken, 87% match"
                model.preview.explanation shouldBe
                    "FOX wins over LYNX because of the same group, although LYNX is better in video codec."
                model.preview.releases.map { it.score.text } shouldContainExactly listOf("87%", "72%", "Refused: 4K")
                model.preview.releases.map { it.isBest } shouldContainExactly listOf(true, false, false)
            }
        }

        test("choices move past those that are never taken") {
            server().edit {
                val picture = item("picture")
                picture.choices.map { it.place } shouldContainExactly listOf(1, 2, null)
                picture.choices
                    .first()
                    .onMoveUp
                    .shouldBeNull()
                picture.choices
                    .last()
                    .onMoveUp
                    .shouldBeNull()
                picture.choices[1].onMoveDown.shouldBeNull()
                picture.choices[0].onNever.shouldNotBeNull()()
                val without = awaitItem("picture") { it.choices[0].isNever }
                without.choices.map { it.place } shouldContainExactly listOf(null, 1, null)
                without.choices[2].onNever.shouldNotBeNull()()
                val changed = awaitItem("picture") { !it.choices[2].isNever }
                changed.choices[2].onMoveUp.shouldNotBeNull()()
                awaitItem("picture") { it.choices[1].value == "2160p" }.summary shouldBe "4K, then 720p · never 1080p · replaced later"
                await().hasChanges shouldBe true
            }
        }

        test("yes and no can't be moved, removed or turned off") {
            server().edit {
                val same = item("group_before")
                same.choices.forEach {
                    listOf(it.onMoveUp, it.onMoveDown, it.onNever, it.onRemove).filterNotNull().shouldBeEmpty()
                }
                same.addable.shouldBeEmpty()
            }
        }

        test("importance is a name or exact points") {
            val server = server()
            server.edit {
                item("codec").onImportance(PolicyImportance.HIGH)
                awaitItem("codec") { it.points == 5 }.onPoints(99)
                val most = awaitItem("codec") { it.points == 20 }
                most.importance.shouldBeNull()
                most.importanceText shouldBe "20 points"
                most.onMissing(PolicyMissing.REFUSE)
                awaitItem("codec") { it.missing == PolicyMissing.REFUSE }.summary shouldBe "AV1, then HEVC, then H.264 · required"
                await().onSave()
                await { done.isNotEmpty() }
                done shouldContainExactly listOf("Shows was saved")
            }
            server
                .saved()
                .policy.items
                .last() shouldBe
                PolicyItem("codec", 20, listOf("av1", "hevc", "h264").map { PolicyChoice(it) }, PolicyMissing.REFUSE)
        }

        test("what this version doesn't know is saved as it was") {
            val server = server()
            server.edit {
                await().onName("Series")
                await { it.name == "Series" }.items.first { it.type == "language" }.onRemove()
                await { it.items.size == 3 }.onSave()
                await { done.isNotEmpty() }
            }
            val body = server.saved()
            body.name shouldBe "Series"
            body.policy.items shouldContainExactly
                FakePolicies.shows.policy.items
                    .filter { it.type != "language" }
        }

        test("own texts are added once, and an item without any can't be saved") {
            val server = server()
            server.edit {
                await().addable.first { it.id == "group" }.onSelect()
                val added = item("group")
                await().addedId shouldBe added.id
                await().addable.map { it.id } shouldNotContain "group"
                await().onSave()
                val problem = await { it.error != null }
                problem.error shouldBe "Check the marked fields."
                problem.items.last().error shouldBe "Add at least one choice, or remove this item."
                added.textInput.shouldNotBeNull().label shouldBe "Group"
                added.textInput.onAdd(" FOX ")
                awaitItem("group") { it.choices.size == 1 }.textInput?.onAdd("fox")
                awaitItem("group") { it.choices.size == 1 }.textInput?.onAdd("OWL")
                val both = awaitItem("group") { it.choices.size == 2 }
                both.summary shouldBe "FOX, then OWL"
                both.error.shouldBeNull()
                await().onSave()
                await { done.isNotEmpty() }
            }
            server
                .saved()
                .policy.items
                .last() shouldBe FakePolicies.item("group", 3, "FOX", "OWL")
        }

        test("languages are chosen from a list, also together with the original one") {
            server().edit {
                val language = item("language")
                language.textInput.shouldBeNull()
                language.addable.first().name shouldBe "English only"
                language.addable.map { it.name } shouldContain "German"
                language.addable.first { it.name == "Original and German" }.onSelect()
                awaitItem("language") { it.choices.size == 3 }.choices.last().value shouldBe "original+deu"
            }
        }

        test("a policy that refuses everything isn't saved") {
            val server = server()
            server.edit("movies") {
                item("picture")
                    .choices
                    .single()
                    .onNever
                    .shouldNotBeNull()()
                awaitItem("picture") { it.choices.single().isNever }
                await().onSave()
                await { it.error != null }.items.first().error shouldBe "Everything is set to Never, so nothing could be downloaded."
            }
            server.count(HttpMethod.Put, "$POLICIES/movies") shouldBe 0
        }

        test("times have units, and decimals are understood") {
            val server = server()
            server.edit("movies") {
                val wait = await().times.first()
                "${wait.amount} ${wait.unit}" shouldBe "90 MINUTES"
                wait.isUsed shouldBe false
                wait.onUnit(SettingUnit.HOURS)
                await { it.times.first().unit == SettingUnit.HOURS }.times.first().onAmount("many")
                await { it.times.first().amount == "many" }.onSave()
                await { it.times.first().error != null }.times.first().error shouldBe "Enter 0 minutes to 30 days."
                await().times.first().onAmount("2.5")
                await { it.times.first().error == null }.onSave()
                await { done.isNotEmpty() }
            }
            server.saved("movies").policy.waitMinutes shouldBe 150
        }

        test("the preview follows changes after a short pause") {
            val server = server()
            server.edit {
                await { it.preview.releases.isNotEmpty() }
                server.count(HttpMethod.Post, PREVIEW) shouldBe 1
                item("codec").onPoints(6)
                awaitItem("codec") { it.points == 6 }.onPoints(7)
                awaitItem("codec") { it.points == 7 }
                delay(1.seconds)
            }
            val sent = server.sent<PolicyPreviewBody>(HttpMethod.Post, PREVIEW)
            sent.map { body ->
                body.policy.items
                    .last()
                    .points
            } shouldContainExactly listOf(3, 7)
            sent.all { it.isForShows } shouldBe true
        }

        test("a made-up title is called an example") {
            val server = server()
            server.answer(PREVIEW, PolicyPreview(releases = FakePolicies.preview.releases))
            server.edit { await { it.preview.releases.isNotEmpty() }.preview.shortText shouldBe "Example: FOX would be taken, 87% match" }
        }

        test("known titles come before examples, and another one can be tried") {
            val server = server()
            val examples = PolicyPreview(titles = listOf(FakePolicies.title), releases = listOf(FakePolicies.lynx))
            server.bodies[PREVIEW] = {
                val body = server.sent<PolicyPreviewBody>(HttpMethod.Post, PREVIEW).last()
                json.encodeToString(if (body.metadataId == null) examples else FakePolicies.preview)
            }
            server.edit {
                val model = await { it.preview.releases.size == 3 }
                model.preview.titles.map { it.name to it.isSelected } shouldContainExactly
                    listOf(FakePolicies.title.name to true, "Examples" to false)
                model.preview.titles
                    .last()
                    .onSelect()
                await { it.preview.releases.size == 1 }
                    .preview.titles
                    .last()
                    .isSelected shouldBe true
                delay(1.seconds)
                await()
                    .preview.titles
                    .last()
                    .isSelected shouldBe true
            }
        }

        test("without a preview the last one stays, and saving still works") {
            val server = server()
            server.edit {
                await { it.preview.releases.isNotEmpty() }
                server.bodies.remove(PREVIEW)
                item("codec").onPoints(6)
                await { it.preview.hasFailed }.preview.releases.size shouldBe 3
                server.answer(PREVIEW, FakePolicies.preview)
                await().preview.onRetry()
                await { !it.preview.hasFailed }.onSave()
                await { done.isNotEmpty() }
            }
        }

        test("files are only replaced after another question") {
            val server = server()
            server.answer("$POLICIES/shows/effect", PolicyEffect(12, 85_000_000_000, listOf("Winter Bakery")))
            server.edit {
                item("codec").onPoints(6)
                await { it.canSave }.onSave()
                val offer = await { it.offer != null }.offer.shouldNotBeNull()
                offer.text shouldContain "12 files (85.0 GB)"
                offer.titles shouldContainExactly listOf("Winter Bakery")
                await().hasChanges shouldBe false
                server.count(HttpMethod.Post, "$POLICIES/shows/replace") shouldBe 0
                offer.onReplace()
                await { done.isNotEmpty() }
                done shouldContainExactly listOf("Better releases are being looked for")
            }
            server
                .sent<ReleasePolicy>(HttpMethod.Post, "$POLICIES/shows/effect")
                .single()
                .items
                .last()
                .points shouldBe 6
            server.count(HttpMethod.Post, "$POLICIES/shows/replace") shouldBe 1
        }

        test("files can stay as they are") {
            val server = server()
            server.answer("$POLICIES/shows/effect", PolicyEffect(1, 1_000_000_000))
            server.edit {
                item("codec").onPoints(6)
                await { it.canSave }.onSave()
                val offer = await { it.offer != null }.offer.shouldNotBeNull()
                offer.confirm shouldBe "Replace 1 file"
                offer.onKeep()
                done shouldContainExactly listOf("Shows was saved")
            }
            server.count(HttpMethod.Post, "$POLICIES/shows/replace") shouldBe 0
        }

        test("it's saved even if nobody knows what it could replace") {
            val server = server()
            server.bodies.remove("$POLICIES/shows/effect")
            server.edit {
                item("codec").onPoints(6)
                await { it.canSave }.onSave()
                await { done.isNotEmpty() }
                done shouldContainExactly listOf("Shows was saved")
            }
        }

        test("a refusal of the server leaves everything as entered") {
            val server = server()
            server.bodies["$POLICIES/shows"] = { "There is another policy with this name" }
            server.statuses["$POLICIES/shows"] = HttpStatusCode.UnprocessableEntity
            server.edit {
                await().onName("Movies")
                await { it.canSave }.onSave()
                val model = await { it.error != null }
                model.error shouldBe "There is another policy with this name."
                model.name shouldBe "Movies"
                model.isSaving shouldBe false
                done.shouldBeEmpty()
            }
        }

        test("one of an older version can be saved without a change") {
            val server = server()
            server.edit("4k") {
                val model = await()
                model.notice.shouldNotBeNull()
                model.canSave shouldBe true
                model.onSave()
                await { done.isNotEmpty() }
            }
            server.saved("4k").name shouldBe "4K"
        }

        test("a new one starts like another and needs a name") {
            val server = server()
            server.edit(NEW_THING) {
                val model = await()
                model.starts.map { it.name to it.isSelected } shouldContainExactly
                    listOf("Movies" to true, "Shows" to false, "4K" to false)
                model.delete.shouldBeNull()
                model.onSave()
                await { it.nameError != null }.nameError shouldBe "Enter a name."
                await().starts[1].onSelect()
                await { it.items.size == 4 }.onName("Kids")
                await { it.name == "Kids" }.onSave()
                await { done.isNotEmpty() }
                done shouldContainExactly listOf("Kids was added")
            }
            val body = server.sent<SavePolicyBody>(HttpMethod.Post, POLICIES).single()
            body.name shouldBe "Kids"
            // The unknown item is part of the one it starts with.
            body.policy shouldBe FakePolicies.shows.policy
        }

        test("what isn't saved is still there after leaving, until it's saved or discarded") {
            val server = server()
            val drafts = PolicyDrafts()
            server.edit(drafts = drafts) {
                await().notice.shouldBeNull()
                await().onName("Series")
                await { it.name == "Series" }
            }
            server.edit("movies", drafts) { await().name shouldBe "Movies" }
            server.edit(drafts = drafts) {
                val kept = await()
                kept.name shouldBe "Series"
                kept.hasChanges shouldBe true
                kept.notice shouldBe "Your changes from before aren't saved yet."
                kept.onDiscard()
            }
            server.edit(drafts = drafts) {
                await().name shouldBe "Shows"
                await().onName("Series")
                await { it.name == "Series" }.onSave()
                await { done.isNotEmpty() }
            }
            server.edit(drafts = drafts) { await().hasChanges shouldBe false }
        }

        test("what isn't saved is gone once somebody else has changed the policy") {
            val server = server()
            val drafts = PolicyDrafts()
            server.edit(drafts = drafts) {
                await().onName("Series")
                await { it.name == "Series" }
            }
            val changed = FakePolicies.shows.run {
                PolicyInfo(id, "Serials", ReleasePolicy(policy.items.drop(1)), titleCount = titleCount, uses = uses)
            }
            server.answer(
                POLICIES,
                FakePolicies.response.run { PoliciesResponse(listOf(FakePolicies.movies, changed), assignments, items) },
            )
            server.edit(drafts = drafts) {
                await().run {
                    name shouldBe "Serials"
                    hasChanges shouldBe false
                    notice.shouldBeNull()
                }
            }
        }

        test("a new policy is still there after leaving") {
            val drafts = PolicyDrafts()
            val server = server()
            server.edit(NEW_THING, drafts) {
                await().starts[1].onSelect()
                await { it.items.size == 4 }.onName("Kids")
                await { it.name == "Kids" }
            }
            server.edit(NEW_THING, drafts) {
                val kept = await()
                kept.name shouldBe "Kids"
                kept.items.size shouldBe 4
                kept.starts[1].isSelected shouldBe true
            }
        }

        test("a new policy is still there when the one it was started with has changed or is gone") {
            val shows = FakePolicies.shows.run {
                PolicyInfo(id, name, ReleasePolicy(policy.items.drop(1)), titleCount = titleCount, uses = uses)
            }
            listOf(listOf(FakePolicies.movies, shows), listOf(FakePolicies.movies)).forEach { policies ->
                val drafts = PolicyDrafts()
                val server = server()
                server.edit(NEW_THING, drafts) {
                    await().starts[1].onSelect()
                    await { it.items.size == 4 }.onName("Kids")
                    await { it.name == "Kids" }
                }
                server.answer(POLICIES, FakePolicies.response.run { PoliciesResponse(policies, assignments, items) })
                server.edit(NEW_THING, drafts) {
                    val kept = await()
                    kept.name shouldBe "Kids"
                    kept.items.size shouldBe 4
                    kept.hasChanges shouldBe true
                    kept.notice shouldBe "Your changes from before aren't saved yet."
                }
            }
        }

        test("changes of somebody else are only replaced after a question") {
            val server = server()
            server.statuses["$POLICIES/shows"] = HttpStatusCode.Conflict
            server.edit {
                await().onName("Series")
                await { it.name == "Series" }.onSave()
                val question = await { it.question != null }.question.shouldNotBeNull()
                question.title shouldBe "Replace the other changes?"
                question.onDismiss()
                await { it.question == null }.run {
                    name shouldBe "Series"
                    error.shouldBeNull()
                    onSave()
                }
                val again = await { it.question != null }.question.shouldNotBeNull()
                server.statuses.clear()
                again.onConfirm()
                await { done.isNotEmpty() }
                done shouldContainExactly listOf("Series was saved")
            }
            server.sent<SavePolicyBody>(HttpMethod.Put, "$POLICIES/shows").map { it.version } shouldContainExactly
                listOf("first", "first", null)
        }

        test("a used policy can't be deleted, another one after a question") {
            server().edit {
                val delete = await().delete.shouldNotBeNull()
                delete.isEnabled shouldBe false
                delete.onRun()
                await().question.shouldBeNull()
            }
            val server = server()
            server.statuses["$POLICIES/4k"] = HttpStatusCode.Conflict
            server.edit("4k") {
                await().delete?.onRun?.invoke()
                await { it.question != null }.question?.onConfirm?.invoke()
                await { it.question?.error != null }.question?.error shouldBe "This policy is still used. Choose another one first."
                server.statuses.clear()
                await().question?.onConfirm?.invoke()
                await { done.isNotEmpty() }
                done shouldContainExactly listOf("4K was deleted")
            }
            server.count(HttpMethod.Delete, "$POLICIES/4k") shouldBe 2
        }

        test("a missing policy, an older server and a failure") {
            server().edit("gone") {
                models.awaitModel<PolicyEditorModel.Loading>()
                delay(100)
                done shouldContainExactly listOf("This policy no longer exists.")
            }
            val old = server()
            old.missing += POLICIES
            old.edit { models.awaitModel<PolicyEditorModel.Unsupported>() }
            val broken = server()
            broken.bodies.remove(POLICIES)
            broken.edit {
                val failed = models.awaitModel<PolicyEditorModel.Failed>()
                broken.answer(POLICIES, FakePolicies.response)
                failed.onRetry()
                await().title shouldBe "Shows"
            }
        }

        test("items for shows aren't offered for movies") {
            server().edit("movies") {
                await().addable.map { it.id } shouldNotContain "group_before"
            }
        }

        test("a policy without items for its kind of titles is tried with the right ones") {
            val server = server()
            server.answer(
                POLICIES,
                FakePolicies.response.run {
                    anystream.models.api.PoliciesResponse(
                        listOf(PolicyInfo(FakePolicies.shows.id, "Shows", FakePolicies.movies.policy, uses = FakePolicies.shows.uses)),
                        items = items,
                    )
                },
            )
            server.edit { await { it.preview.releases.isNotEmpty() } }
            server.sent<PolicyPreviewBody>(HttpMethod.Post, PREVIEW).single().isForShows shouldBe true
        }
    })
