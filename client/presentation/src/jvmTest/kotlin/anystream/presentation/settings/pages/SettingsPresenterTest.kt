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
package anystream.presentation.settings.pages

import anystream.client.api.SettingsConnection
import anystream.client.json
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.NumberStyle
import anystream.models.api.SettingChange
import anystream.models.api.SettingChanges
import anystream.models.api.SettingUnit
import anystream.models.api.SettingValue
import anystream.models.api.SettingValues
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

private const val PAGES = "/api/settings/pages"
private const val VALUES = "/api/settings/values"
private const val TEST = "/api/settings/actions/trakt.test"

/** Saves like the real one, with a new version for each change. */
private class SettingsServer {
    val server = FakeServer()
    val values = ConcurrentHashMap(allValues)
    private var version = 1

    /** What the answer to the next changes waits for. */
    var gate = CompletableDeferred(Unit)

    init {
        server.bodies[PAGES] = { json.encodeToString(allPages) }
        accept()
    }

    /** Answers to changes until [refuse]. */
    fun accept() {
        server.statuses.remove(VALUES)
        server.bodies[VALUES] = {
            val request = server.requests.last()
            if (request.method != HttpMethod.Put) {
                json.encodeToString(SettingValues(values.toMap()))
            } else {
                val changes = json.decodeFromString<SettingChanges>((request.body as TextContent).text).changes
                gate.await()
                save(changes)
            }
        }
    }

    private fun save(changes: List<SettingChange>): String {
        val changed = changes.associate { change ->
            version += 1
            val field = allPages.sections
                .flatMap { it.pages }
                .flatMap { it.groups }
                .flatMap { it.fields }
                .first { it.id == change.id }
            val hasNone = change.value == null && change.values == null
            change.id to values.getValue(change.id).copy(
                value = if (hasNone) field.default else change.value,
                values = if (hasNone) field.defaults else change.values,
                note = null,
                version = "$version",
            )
        }
        values += changed
        return json.encodeToString(SettingValues(changed))
    }

    fun refuse(
        status: HttpStatusCode,
        body: String,
    ) {
        server.statuses[VALUES] = status
        server.bodies[VALUES] = { body }
    }

    val saved: List<SettingChange>
        get() = server.requests
            .filter { it.method == HttpMethod.Put }
            .flatMap { json.decodeFromString<SettingChanges>((it.body as TextContent).text).changes }

    fun run(
        props: SettingsProps = SettingsProps(slotsWith(), NumberStyle.English),
        block: suspend (StateFlow<Any>) -> Unit,
    ) {
        val presenter = SettingsPresenter(server.client())
        present({ presenter.model(props) }, block)
    }
}

private fun SettingsModel.group(id: String) = sections.flatMap { it.pages }.flatMap { it.groups + it.advanced }.find { it.id == id }

private fun SettingsModel.row(id: String): SettingRow =
    sections
        .flatMap { it.pages }
        .flatMap { it.groups + it.advanced }
        .flatMap { (it.content as? SettingGroupContent.Rows)?.rows.orEmpty() }
        .first { it.id == id }

private suspend fun StateFlow<Any>.ready() = awaitModel<SettingsModel> { it.connection == SettingsConnection.READY }

private suspend fun StateFlow<Any>.awaitRow(
    id: String,
    isExpected: (SettingRow) -> Boolean,
) = awaitModel<SettingsModel> { isExpected(it.row(id)) }.row(id)

class SettingsPresenterTest :
    FunSpec({
        test("pages have what this client can show") {
            SettingsServer().run { models ->
                val model = models.ready()
                model.sections.map { it.title } shouldBe listOf("You", "Server", "More")
                model.findPage("device-downloads").shouldBeNull()
                val libraries = model.findPage("libraries").shouldNotBeNull()
                libraries.groups.map { it.id } shouldBe listOf("libraries", "libraries.scanning")
                libraries.advanced.map { it.id } shouldBe listOf("libraries.files")
                libraries.advancedCount shouldBe 3
                model.group("libraries")?.content shouldBe SettingGroupContent.Screen("libraries")
                model.group("radio")?.content shouldBe SettingGroupContent.Elsewhere("/settings/integrations#radio")
                model.group("integrations.connections")?.content shouldBe SettingGroupContent.Heading
                model.group("account.devices")?.scope shouldBe "On all your devices"
                model.group("device.playback.video")?.scope shouldBe "On this device"
                model.group("libraries.scanning")?.scope.shouldBeNull()

                model.findPlace(delay.id) shouldBe SettingPlace("libraries", "libraries.files", delay.id, isAdvanced = true)
                model.findPlace(user.id) shouldBe SettingPlace("integrations", "integrations.trakt", user.id, isInForm = true)
                model.findPlace("transcoding") shouldBe SettingPlace("transcoding")
                model.findPlace("unknown").shouldBeNull()
            }
        }

        test("the web leaves out screens it doesn't know, with the heading of nothing") {
            SettingsServer().run(SettingsProps(slotsWith(isBrowser = true), NumberStyle.English)) { models ->
                val model = models.ready()
                model.group("radio").shouldBeNull()
                model.group("device.playback.video")?.scope shouldBe "In this browser"
            }
        }

        test("without a server there are the own pages, and somebody who only watches needs no headings") {
            val server = SettingsServer()
            server.server.bodies.clear()
            server.run { models ->
                val failed = models.awaitModel<SettingsModel> { it.connection == SettingsConnection.FAILED }
                failed.sections.map { it.id } shouldBe listOf("you", "end")
                failed.sections.map { it.title } shouldBe listOf(null, null)
                failed.problem.shouldNotBeNull()
                server.server.bodies[PAGES] = { json.encodeToString(allPages) }
                server.accept()
                failed.onRetry()
                models.ready().sections.size shouldBe 3
            }
        }

        test("with an older server there is what works with every one, for those who may use it") {
            val versions = listOf(
                setOf(Permission.ViewCollection) to emptyList(),
                setOf(Permission.ManageCollection) to listOf("overview", "libraries"),
                setOf(Permission.ConfigureSystem) to listOf("overview", "libraries"),
                setOf(Permission.Global) to listOf("overview", "libraries", "users"),
            )
            versions.forEach { (permissions, pages) ->
                val server = SettingsServer()
                server.server.missing += PAGES
                val slots = slotsWith().run {
                    copy(screens = screens + mapOf("overview" to SettingSlot.Screen(), "users" to SettingSlot.Screen()))
                }
                val presenter = SettingsPresenter(server.server.client())
                server.server.session.writePermissions(permissions)
                present({ presenter.model(SettingsProps(slots, NumberStyle.English)) }) { models ->
                    val model = models.awaitModel<SettingsModel> { it.connection == SettingsConnection.UNSUPPORTED }
                    model.sections
                        .find { it.id == "server" }
                        ?.pages
                        .orEmpty()
                        .map { it.id } shouldBe pages
                    model.problem shouldBe "Update the server to change its settings here.".takeIf { pages.isNotEmpty() }
                    model.isLoadingPages shouldBe false
                }
            }
        }

        test("nothing is missing before the server has answered") {
            val server = SettingsServer()
            val gate = CompletableDeferred<Unit>()
            server.server.bodies[PAGES] = {
                gate.await()
                json.encodeToString(allPages)
            }
            server.run { models ->
                models.awaitModel<SettingsModel>().run {
                    isLoadingPages shouldBe true
                    problem.shouldBeNull()
                    findPage("account").shouldNotBeNull()
                }
                gate.complete(Unit)
                models.ready().isLoadingPages shouldBe false
            }
        }

        test("rows are inactive and without a value until the server has sent them") {
            val server = SettingsServer()
            val gate = CompletableDeferred<Unit>()
            server.server.bodies[VALUES] = {
                gate.await()
                json.encodeToString(SettingValues(allValues))
            }
            server.run { models ->
                val row = models.awaitModel<SettingsModel> { it.findPage("libraries") != null }.row(interval.id)
                row.isEnabled shouldBe false
                row.control.shouldBeNull()
                row.text.shouldBeNull()
                gate.complete(Unit)
                models.ready().row(interval.id).run {
                    isEnabled shouldBe true
                    text shouldBe "Every day"
                    range.shouldBeNull()
                }
            }
        }

        test("a value is saved at once and can be undone") {
            val server = SettingsServer()
            server.run { models ->
                models.ready().row(interval.id).onSave(SettingInput.Values("${7 * DAY}"))
                val saved = models.awaitModel<SettingsModel> { it.feedback != null }
                saved.row(interval.id).run {
                    text shouldBe "Every week"
                    default shouldBe "Every day"
                    isSaving shouldBe false
                }
                saved.feedback?.text shouldBe "Saved"
                saved.feedback
                    ?.onUndo
                    .shouldNotBeNull()
                    .invoke()
                models.awaitRow(interval.id) { it.text == "Every day" && !it.isSaving }.default.shouldBeNull()
                models
                    .awaitModel<SettingsModel> { it.feedback?.text == "Undone" }
                    .feedback
                    ?.onUndo
                    .shouldBeNull()
            }
            server.saved shouldBe listOf(
                SettingChange(interval.id, "${7 * DAY}", version = "1"),
                SettingChange(interval.id, "$DAY", version = "2"),
            )
        }

        test("a wrong number stays in the field with the range, and isn't sent") {
            val server = SettingsServer()
            server.run(SettingsProps(slotsWith(), NumberStyle(',', '.'))) { models ->
                models.ready().row(delay.id).onSave(SettingInput.Amounts(SettingAmount("60,5")))
                val wrong = models.awaitRow(delay.id) { it.error != null }
                wrong.error shouldBe "Enter 0 to 60 seconds."
                wrong.range shouldBe "0 to 60 seconds"
                wrong.control.shouldBeInstanceOf<SettingControl.Number>().amount shouldBe SettingAmount("60,5")
                wrong.text shouldBe "2 seconds"
                server.saved.shouldBeEmpty()
                wrong.onSave(SettingInput.Amounts(SettingAmount("0,5")))
                models.awaitRow(delay.id) { it.text == "0,5 seconds" }.error.shouldBeNull()
            }
            server.saved.single().value shouldBe "0.5"
        }

        test("Other opens a field, and leaving it brings the value back") {
            val server = SettingsServer()
            server.run { models ->
                val row = models.ready().row(storage.id)
                row.onEdit(SettingInput.Amounts((row.control as SettingControl.Number).other))
                val opened = models.awaitRow(storage.id) { (it.control as SettingControl.Number).amount != null }
                opened.range shouldBe "1 to 1,000,000 GB"
                opened.onCancel()
                models.awaitRow(storage.id) { (it.control as SettingControl.Number).selected == "0" }
            }
            server.saved.shouldBeEmpty()
        }

        test("the same value isn't saved again") {
            val server = SettingsServer()
            server.run { models ->
                models.ready().row(delay.id).onSave(SettingInput.Amounts(SettingAmount("2.0")))
                models.ready().row(delay.id).isSaving shouldBe false
            }
            server.saved.shouldBeEmpty()
        }

        test("Enter and leaving the field save once, and Undo goes back to the value before") {
            val server = SettingsServer()
            server.gate = CompletableDeferred()
            server.run { models ->
                val five = SettingInput.Amounts(SettingAmount("5"))
                val row = models.ready().row(delay.id)
                row.onSave(five)
                models.awaitRow(delay.id) { it.isSaving }.onSave(SettingInput.Amounts(SettingAmount("5.0")))
                server.gate.complete(Unit)
                val saved = models.awaitModel<SettingsModel> { it.feedback != null && !it.row(delay.id).isSaving }
                // The field can still have the row from before the answer.
                row.onSave(five)
                saved.feedback
                    ?.onUndo
                    .shouldNotBeNull()
                    .invoke()
                models.awaitModel<SettingsModel> { it.feedback?.text == "Undone" }.row(delay.id).text shouldBe "2 seconds"
            }
            server.saved.map { it.value } shouldBe listOf("5", "2")
        }

        test("a value that can't be shown exactly isn't changed by leaving its field") {
            val server = SettingsServer()
            server.values[interval.id] = valueOf("100000")
            server.values[retryDelays.id] = listOfValues("5000", "7")
            server.run { models ->
                val row = models.ready().row(interval.id)
                val other = (row.control as SettingControl.Number).other
                other shouldBe SettingAmount("27.778", SettingUnit.HOURS)
                row.onSave(SettingInput.Amounts(other))
                val entries = (models.ready().row(retryDelays.id).control as SettingControl.Entries).entries
                models.ready().row(retryDelays.id).onSave(SettingInput.Amounts(entries.take(1)))
                models.awaitRow(retryDelays.id) { it.text == "5,000 seconds" && !it.isSaving }
            }
            server.saved.map { it.id to it.values } shouldBe listOf(retryDelays.id to listOf("5000"))
        }

        test("a value that can't be read can be replaced by the default that is shown") {
            val server = SettingsServer()
            val unreadable = "The saved value can't be read, so the default is used."
            server.values[interval.id] = valueOf("$DAY").copy(note = unreadable)
            server.values[delay.id] = valueOf("2").copy(note = unreadable)
            server.run { models ->
                val row = models.ready().row(delay.id)
                row.default shouldBe "2 seconds"
                // Only looking at it changes nothing.
                row.onSave(SettingInput.Amounts(SettingAmount("2")))
                row.onRestore()
                models.awaitModel<SettingsModel> { it.feedback != null }.row(interval.id).onSave(SettingInput.Values("$DAY"))
                models.awaitRow(interval.id) { it.note == null && !it.isSaving }
                models
                    .awaitModel<SettingsModel> { it.feedback != null }
                    .feedback
                    ?.onUndo
                    .shouldBeNull()
            }
            server.saved shouldBe listOf(SettingChange(delay.id, version = "1"), SettingChange(interval.id, "$DAY", version = "1"))
        }

        test("several changes in a row are saved in this order, each on the one before") {
            val server = SettingsServer()
            server.gate = CompletableDeferred()
            server.run { models ->
                models.ready().row(hardware.id).onSave(SettingInput.Values("false"))
                val off = models.awaitRow(hardware.id) { it.control == SettingControl.Switch(false) }
                off.isSaving shouldBe true
                off.onSave(SettingInput.Values("true"))
                val on = models.awaitRow(hardware.id) { it.control == SettingControl.Switch(true) }
                on.onSave(SettingInput.Values("false"))
                models.awaitRow(hardware.id) { it.control == SettingControl.Switch(false) }
                server.gate.complete(Unit)
                val saved = models.awaitModel<SettingsModel> { it.feedback != null && !it.row(hardware.id).isSaving }
                saved.row(hardware.id).control shouldBe SettingControl.Switch(false)
                // Rows that only apply with it are gone.
                saved.group("transcoding.advanced").shouldBeNull()
                saved.feedback
                    ?.onUndo
                    .shouldNotBeNull()
                    .invoke()
                models.awaitRow(hardware.id) { it.control == SettingControl.Switch(true) && !it.isSaving }
            }
            server.saved.map { it.value to it.version } shouldBe
                listOf("false" to "1", "true" to "2", "false" to "3", "true" to "4")
        }

        test("a refused switch shows its saved value again and tells why") {
            val server = SettingsServer()
            server.run { models ->
                val row = models.ready().row(hardware.id)
                server.refuse(
                    HttpStatusCode.UnprocessableEntity,
                    """{"problems":[{"id":"${hardware.id}","reason":"LOCKED","text":"Not now."}]}""",
                )
                row.onSave(SettingInput.Values("false"))
                val refused = models.awaitRow(hardware.id) { it.error != null }
                refused.error shouldBe "Not now."
                refused.control shouldBe SettingControl.Switch(true)
            }
        }

        test("a change of somebody else is shown instead of being overwritten") {
            val server = SettingsServer()
            server.run { models ->
                val row = models.ready().row(delay.id)
                server.refuse(
                    HttpStatusCode.Conflict,
                    """{"problems":[{"id":"${delay.id}","reason":"CHANGED","text":"Changed on another device."}],""" +
                        """"values":{"${delay.id}":{"value":"9","text":"9 seconds","version":"7"}}}""",
                )
                row.onSave(SettingInput.Amounts(SettingAmount("5")))
                val refused = models.awaitRow(delay.id) { it.error != null }
                refused.error shouldBe "Changed on another device."
                refused.control.shouldBeInstanceOf<SettingControl.Number>().amount shouldBe SettingAmount("9")
                server.accept()
                refused.onSave(SettingInput.Amounts(SettingAmount("5")))
                models.awaitRow(delay.id) { it.text == "5 seconds" }.error.shouldBeNull()
            }
            server.saved.map { it.version } shouldBe listOf("1", "7")
        }

        test("what was typed isn't lost when saving fails") {
            val server = SettingsServer()
            server.run { models ->
                val row = models.ready().row(delay.id)
                server.refuse(HttpStatusCode.InternalServerError, "")
                row.onSave(SettingInput.Amounts(SettingAmount("5")))
                val failed = models.awaitRow(delay.id) { it.error != null }
                failed.error shouldBe "Couldn't save. Try again."
                failed.control.shouldBeInstanceOf<SettingControl.Number>().amount shouldBe SettingAmount("5")
            }
        }

        test("the default is restored") {
            val server = SettingsServer()
            server.values[retryDelays.id] = listOfValues("5")
            server.run { models ->
                val row = models.ready().row(retryDelays.id)
                row.default shouldBe "30 seconds, 2 minutes"
                row.onRestore()
                models.awaitRow(retryDelays.id) { it.text == "30 seconds, 2 minutes" }
            }
            server.saved.single() shouldBe SettingChange(retryDelays.id, version = "1")
        }

        test("locked and unknown settings can only be read") {
            val server = SettingsServer()
            server.values[hardware.id] = valueOf("false").copy(lockedBy = "Turned off in the server configuration")
            server.run { models ->
                val model = models.ready()
                model.row(hardware.id).run {
                    isEnabled shouldBe false
                    lockedBy shouldBe "Turned off in the server configuration"
                }
                model.row(color.id).run {
                    isEnabled shouldBe false
                    control shouldBe SettingControl.Unsupported("Red")
                }
            }
        }

        test("settings of the device are saved there, also without a server") {
            val server = SettingsServer()
            server.server.bodies.clear()
            val stored = MutableStateFlow("8")
            val changes = mutableListOf<SettingChange>()
            val video = SettingSlot.Rows(listOf(quality), mapOf(quality.id to valueOf(stored.value))) { changes += it }
            server.run(SettingsProps(slotsWith(video), NumberStyle.English)) { models ->
                val row = models.awaitModel<SettingsModel> { it.connection == SettingsConnection.FAILED }.row(quality.id)
                row.isEnabled shouldBe true
                row.text shouldBe "1080p, 8 Mbps"
                row.onRestore()
                models
                    .awaitModel<SettingsModel> { it.feedback != null }
                    .feedback
                    ?.onUndo
                    .shouldNotBeNull()
                    .invoke()
                models.awaitModel<SettingsModel> { it.feedback?.text == "Undone" }
            }
            changes.map { it.value } shouldBe listOf(null, "8")
            server.saved.shouldBeEmpty()
        }

        test("a form is saved as a whole, without secrets that weren't entered") {
            val server = SettingsServer()
            server.run { models ->
                val form = models
                    .ready()
                    .group("integrations.trakt")
                    ?.content
                    .shouldBeInstanceOf<SettingGroupContent.Form>()
                form.text shouldBe "Saved"
                form.onOpen()
                val opened = models.awaitModel<SettingsModel> { it.form != null }.form.shouldNotBeNull()
                opened.hasChanges shouldBe false
                opened.rows[0].onSave(SettingInput.Values(""))
                opened.rows[1].onEdit(SettingInput.Values("kim"))
                val edited = models.awaitModel<SettingsModel> { it.form?.hasChanges == true }.form.shouldNotBeNull()
                server.saved.shouldBeEmpty()

                server.server.bodies[TEST] = { """{"isSuccessful":false,"text":"Wrong client ID."}""" }
                edited.onTest.shouldNotBeNull().invoke()
                val tested = models.awaitModel<SettingsModel> { it.form?.testResult != null && !it.form.isBusy }.form.shouldNotBeNull()
                tested.testResult?.text shouldBe "Wrong client ID."
                val body = server.server.requests
                    .last()
                    .body as TextContent
                body.text shouldBe """{"values":[{"id":"${user.id}","value":"kim","values":null,"version":null}]}"""

                tested.rows[0].onRestore()
                val removed = models.awaitModel<SettingsModel> { it.form?.testResult == null }.form.shouldNotBeNull()
                removed.rows[0]
                    .control
                    .shouldBeInstanceOf<SettingControl.Secret>()
                    .isRemoved shouldBe true
                removed.onSave()
                val saved = models.awaitModel<SettingsModel> { it.form == null && it.feedback != null }
                saved.feedback?.text shouldBe "Saved"
                saved.feedback?.onUndo.shouldBeNull()
            }
            server.saved shouldBe listOf(SettingChange(key.id, version = "1"), SettingChange(user.id, "kim", version = "1"))
        }

        test("problems of a form are at their fields") {
            val server = SettingsServer()
            server.run { models ->
                (models.ready().group("integrations.trakt")?.content as SettingGroupContent.Form).onOpen()
                val opened = models.awaitModel<SettingsModel> { it.form != null }.form.shouldNotBeNull()
                opened.rows[0].onEdit(SettingInput.Values("wrong"))
                server.refuse(
                    HttpStatusCode.UnprocessableEntity,
                    """{"problems":[{"id":"${key.id}","reason":"INVALID","text":"Enter the whole value again."}]}""",
                )
                models
                    .awaitModel<SettingsModel> { it.form?.hasChanges == true }
                    .form
                    ?.onSave
                    ?.invoke()
                val refused = models
                    .awaitModel<SettingsModel> {
                        it.form
                            ?.rows
                            ?.get(0)
                            ?.error != null
                    }.form
                    .shouldNotBeNull()
                refused.rows[0].error shouldBe "Enter the whole value again."
                refused.error.shouldBeNull()
                refused.onDismiss()
                models.awaitModel<SettingsModel> { it.form == null }
            }
        }

        test("a form can be left while it is tested, and the late answer is dropped") {
            val server = SettingsServer()
            val gate = CompletableDeferred<Unit>()
            server.server.bodies[TEST] = {
                gate.await()
                """{"isSuccessful":false,"text":"Wrong client ID."}"""
            }
            server.run { models ->
                val open = (models.ready().group("integrations.trakt")?.content as SettingGroupContent.Form).onOpen
                open()
                models
                    .awaitModel<SettingsModel> { it.form != null }
                    .form!!
                    .rows[0]
                    .onEdit(SettingInput.Values("typed"))
                models
                    .awaitModel<SettingsModel> { it.form?.hasChanges == true }
                    .form!!
                    .onTest!!
                    .invoke()
                models
                    .awaitModel<SettingsModel> { it.form?.isBusy == true }
                    .form!!
                    .onDismiss()
                models.awaitModel<SettingsModel> { it.form == null }
                open()
                models.awaitModel<SettingsModel> { it.form != null }.form!!.run {
                    isBusy shouldBe false
                    hasChanges shouldBe false
                    rows[1].onEdit(SettingInput.Values("kim"))
                }
                gate.complete(Unit)
                delay(200.milliseconds)
                models
                    .awaitModel<SettingsModel> { it.form?.hasChanges == true }
                    .form!!
                    .testResult
                    .shouldBeNull()
            }
        }

        test("a form that is left while it is saved only tells the result, and another one stays open") {
            val server = SettingsServer()
            server.gate = CompletableDeferred()
            server.run { models ->
                fun open(
                    model: SettingsModel,
                    id: String,
                ) = (model.group(id)?.content as SettingGroupContent.Form).onOpen()
                open(models.ready(), "integrations.trakt")
                models
                    .awaitModel<SettingsModel> { it.form != null }
                    .form!!
                    .rows[1]
                    .onEdit(SettingInput.Values("kim"))
                models
                    .awaitModel<SettingsModel> { it.form?.hasChanges == true }
                    .form!!
                    .onSave()
                models
                    .awaitModel<SettingsModel> { it.form?.isBusy == true }
                    .form!!
                    .onDismiss()
                open(models.awaitModel<SettingsModel> { it.form == null }, "integrations.music")
                models
                    .awaitModel<SettingsModel> { it.form != null }
                    .form!!
                    .rows[0]
                    .onEdit(SettingInput.Values("https://example.com"))
                models.awaitModel<SettingsModel> { it.form?.hasChanges == true }
                server.gate.complete(Unit)
                val saved = models.awaitModel<SettingsModel> { it.feedback != null }
                saved.feedback?.text shouldBe "Saved"
                saved.form?.title shouldBe "Music"
                saved.form?.hasChanges shouldBe true
                saved.form?.isBusy shouldBe false

                val gate = CompletableDeferred<Unit>()
                server.server.statuses[VALUES] = HttpStatusCode.InternalServerError
                server.server.bodies[VALUES] = {
                    gate.await()
                    ""
                }
                saved.form?.onSave()
                saved.form?.onDismiss()
                gate.complete(Unit)
                val failed = models.awaitModel<SettingsModel> { it.feedback?.text?.startsWith("Music") == true }
                failed.feedback?.text shouldBe "Music: Couldn't save. Try again."
                failed.form.shouldBeNull()
            }
        }

        test("nothing changes its place while something is edited") {
            val server = SettingsServer()
            server.run { models ->
                val model = models.ready()
                model.row(delay.id).onEdit(SettingInput.Amounts(SettingAmount("5")))
                server.server.bodies[PAGES] = { json.encodeToString(allPages.copy(sections = listOf(serverSection.copy(title = "New")))) }
                model.onRetry()
                val edited = models.awaitRow(delay.id) { (it.control as? SettingControl.Number)?.amount?.text == "5" }
                models.awaitModel<SettingsModel>().sections.map { it.title } shouldBe listOf("You", "Server", "More")
                edited.onCancel()
                models.awaitModel<SettingsModel> { model -> model.sections.map { it.title } == listOf("New") }
            }
        }

        test("the next user doesn't see what somebody entered") {
            val server = SettingsServer()
            server.run { models ->
                models.ready().search.onQuery("scan")
                models.awaitModel<SettingsModel> { it.search.results?.isNotEmpty() == true }.row(delay.id).onEdit(
                    SettingInput.Amounts(SettingAmount("5")),
                )
                server.server.session.writeUser(UserPublic(UserId("other"), "other", "Other"))
                val next = models.awaitModel<SettingsModel> { it.search.query.isEmpty() && it.connection == SettingsConnection.READY }
                next
                    .row(delay.id)
                    .control
                    .shouldBeInstanceOf<SettingControl.Number>()
                    .amount shouldBe SettingAmount("2")
            }
        }

        test("search and the advanced settings") {
            val server = SettingsServer()
            server.values[delay.id] = SettingValue("5", text = "5 seconds", version = "1")
            server.run { models ->
                val model = models.ready()
                model.isAdvancedShown shouldBe false
                model.onShowAdvanced(true)
                models.awaitModel<SettingsModel> { it.isAdvancedShown }.search.onChangedOnly(true)
                val changed = models.awaitModel<SettingsModel> { it.search.isChangedOnly }.search
                changed.results?.map { it.title } shouldBe listOf(delay.title)
                changed.onQuery("nothing")
                models
                    .awaitModel<SettingsModel> { it.search.results?.isEmpty() == true }
                    .search.emptyText shouldBe "Nothing found"
            }
        }
    })
