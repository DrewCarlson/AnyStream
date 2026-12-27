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
package anystream.presentation.settings.things

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.json
import anystream.models.api.NumberStyle
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.core.LastLoaded
import anystream.presentation.present
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.encodeToString

/** A page with the list of the presenter, that opens and closes things like the apps do. */
internal class ShownThings(
    openId: String?,
) {
    var openId: String? by mutableStateOf(openId)
    lateinit var models: StateFlow<Any>

    suspend fun await(isExpected: (ThingsModel) -> Boolean = { true }): ThingsModel = models.awaitModel(isExpected)

    suspend fun awaitPage(isExpected: (ThingPage) -> Boolean = { true }): ThingPage =
        checkNotNull(await { model -> model.open?.let(isExpected) == true }.open)

    /** Of a topic, or the whole one of the web. */
    suspend fun awaitForm(isExpected: (SettingFormModel) -> Boolean = { true }): SettingFormModel =
        checkNotNull(awaitPage { page -> page.form?.let(isExpected) == true }.form)

    suspend fun awaitSteps(isExpected: (StepsModel) -> Boolean = { true }): StepsModel =
        checkNotNull(await { model -> model.steps?.let(isExpected) == true }.steps)

    /** Answers the question of the page, or of the list. */
    suspend fun confirm() = checkNotNull(awaitPage { it.question != null }.question).onConfirm()

    /** Enters it and waits until it is there. */
    suspend fun enter(
        id: String,
        vararg values: String,
    ) {
        val before = awaitForm { form -> form.rows.any { it.id == id } }
        before.row(id).onEdit(SettingInput.Values(values.toList()))
        awaitForm { it !== before }
    }

    /** The same in the steps, when they get to the field. */
    suspend fun fill(
        id: String,
        vararg values: String,
    ) {
        val before = awaitSteps { steps -> steps.form.rows.any { it.id == id } }.form
        before.row(id).onEdit(SettingInput.Values(values.toList()))
        awaitSteps { it.form !== before }
    }

    /** Fills it and goes on. */
    suspend fun answer(
        id: String,
        vararg values: String,
    ) {
        fill(id, *values)
        awaitSteps().form.onSave()
    }
}

internal fun showThings(
    presenter: ThingsPresenter,
    openId: String? = null,
    isOneForm: Boolean = false,
    block: suspend ShownThings.() -> Unit,
) {
    val shown = ShownThings(openId)
    val lastLoaded = LastLoaded()
    present({
        presenter.model(
            ThingsProps(
                isOneForm = isOneForm,
                openId = shown.openId,
                onOpen = { shown.openId = it },
                onClose = { shown.openId = null },
                lastLoaded = lastLoaded,
                numbers = NumberStyle.English,
            ),
        )
    }) { models ->
        shown.models = models
        shown.block()
    }
}

internal fun SettingFormModel.row(id: String): SettingRow = rows.first { it.id == id }

internal val ThingPage.rows: List<ThingRow> get() = (groups + advanced).flatMap { it.rows }

internal val ThingPage.topics: List<String> get() = rows.filterIsInstance<ThingRow.Topic>().map { it.id }

internal fun ThingPage.topic(id: String): ThingRow.Topic = rows.filterIsInstance<ThingRow.Topic>().first { it.id == id }

internal fun ThingPage.switch(id: String): ThingRow.Switch = rows.filterIsInstance<ThingRow.Switch>().first { it.id == id }

internal fun List<ThingAction>.run(id: String) = first { it.id == id }.onRun()

internal fun ThingsModel.item(id: String): ThingItem = checkNotNull(items).first { it.id == id }

internal inline fun <reified T> FakeServer.answer(
    path: String,
    value: T,
) {
    bodies[path] = { json.encodeToString(value) }
}

/** What was sent there with this method, oldest first. */
internal inline fun <reified T> FakeServer.sent(
    method: HttpMethod,
    path: String,
): List<T> =
    requests
        .filter { it.method == method && it.url.encodedPath == path }
        .map { json.decodeFromString((it.body as TextContent).text) }

internal fun FakeServer.count(
    method: HttpMethod,
    path: String,
): Int = requests.count { it.method == method && it.url.encodedPath == path }
