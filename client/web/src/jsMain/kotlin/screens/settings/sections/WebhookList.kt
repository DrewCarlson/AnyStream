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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.models.api.WEBHOOK_NAME_LENGTH_MAX
import anystream.models.api.WEBHOOK_URL_LENGTH_MAX
import anystream.models.api.WebhookBody
import anystream.models.api.WebhookEvent
import anystream.models.api.WebhookInfo
import io.ktor.http.HttpStatusCode
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.dom.*

private class WebhookSecret(
    val name: String,
    val secret: String,
)

@Composable
internal fun WebhookList() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val webhooks = rememberLoaded { client.admin.getWebhooks() }
    var isBusy by remember { mutableStateOf(false) }

    /** The id of the webhook in the form, empty for a new one. */
    var edited by remember { mutableStateOf<String?>(null) }
    var created by remember { mutableStateOf<WebhookSecret?>(null) }

    fun change(
        failure: String,
        request: suspend () -> Unit,
    ) {
        if (isBusy) return
        isBusy = true
        scope.launch {
            try {
                request()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val isExplained = (e as? AnyStreamClientException)?.response?.status == HttpStatusCode.UnprocessableEntity
                toaster.show(failure, ToastLevel.Error, e.message.takeIf { isExplained })
            } finally {
                isBusy = false
            }
            webhooks.load()
        }
    }

    P {
        Text(
            "The server can tell other programs what happens, like a home automation that dims the lights. " +
                "They get the names of users and of all titles, also of those that others can't see.",
        )
    }
    LoadingState(webhooks, "The webhooks could not be loaded.")
    val list = webhooks.value ?: return
    if (list.isNotEmpty()) {
        Ul({
            classes("list-unstyled", "mb-3")
            attr("aria-label", "Webhooks")
        }) {
            list.forEach { webhook ->
                key(webhook.id) {
                    WebhookRow(
                        webhook = webhook,
                        isEnabled = !isBusy,
                        onTest = {
                            change("The test could not be sent") {
                                val problem = client.admin.testWebhook(webhook.id).problem
                                if (problem == null) {
                                    toaster.show("The test has arrived", ToastLevel.Success)
                                } else {
                                    toaster.show("The test didn't arrive", ToastLevel.Warning, problem)
                                }
                            }
                        },
                        onEdit = { edited = webhook.id },
                        onToggle = {
                            change("The webhook could not be changed") {
                                val body = WebhookBody(webhook.name, webhook.url, webhook.events, isEnabled = !webhook.isEnabled)
                                client.admin.updateWebhook(webhook.id, body)
                            }
                        },
                        onDelete = {
                            change("The webhook could not be deleted") {
                                client.admin.deleteWebhook(webhook.id)
                                if (edited == webhook.id) edited = null
                            }
                        },
                    )
                }
            }
        }
    }
    created?.let { SecretField("Secret of ${it.name}, to check that messages are from this server", it.secret) }
    val id = edited
    if (id == null) {
        SettingsButton("Add a webhook") {
            created = null
            edited = ""
        }
        return
    }
    key(id) {
        WebhookForm(list.firstOrNull { it.id == id }, isBusy, onCancel = { edited = null }) { body ->
            change("The webhook could not be saved") {
                if (id.isEmpty()) {
                    created = WebhookSecret(body.name, client.admin.createWebhook(body).secret)
                } else {
                    client.admin.updateWebhook(id, body)
                }
                edited = null
            }
        }
    }
}

@Composable
private fun WebhookRow(
    webhook: WebhookInfo,
    isEnabled: Boolean,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
) {
    val result = webhook.lastResult
    val lastSent = result?.let { "Last sent ${it.sentAt.toLocalText()} (${it.event?.label ?: "Test"})" }
    val problem = listOfNotNull(
        "Turned off, because too many events in a row didn't arrive.".takeIf { webhook.hasGivenUp },
        result?.problem,
    ).joinToString(" ")
    SettingsRow(
        title = webhook.name,
        details = listOfNotNull(webhook.url, webhook.events.joinToString { it.label }.ifEmpty { null }, lastSent),
        problem = problem.ifEmpty { null },
        label = { if (!webhook.isEnabled) Span({ classes("badge", "text-bg-secondary", "ms-2") }) { Text("Off") } },
    ) {
        SettingsButton("Test", "Test ${webhook.name}", isEnabled, onClick = onTest)
        SettingsButton("Edit", "Edit ${webhook.name}", isEnabled, onClick = onEdit)
        val action = if (webhook.isEnabled) "Turn off" else "Turn on"
        SettingsButton(action, "$action ${webhook.name}", isEnabled, onClick = onToggle)
        SettingsButton("Delete", "Delete ${webhook.name}", isEnabled, isDangerous = true) {
            if (window.confirm("Delete ${webhook.name}?")) onDelete()
        }
    }
}

/** @param webhook null to create one. */
@Composable
private fun WebhookForm(
    webhook: WebhookInfo?,
    isBusy: Boolean,
    onCancel: () -> Unit,
    onSave: (WebhookBody) -> Unit,
) {
    var name by remember { mutableStateOf(webhook?.name.orEmpty()) }
    var url by remember { mutableStateOf(webhook?.url.orEmpty()) }
    var events by remember { mutableStateOf(webhook?.events.orEmpty()) }
    val canSave = !isBusy && name.isNotBlank() && url.isNotBlank() && events.isNotEmpty()
    Form(attrs = {
        onSubmit {
            it.preventDefault()
            if (canSave) onSave(WebhookBody(name.trim(), url.trim(), events, webhook?.isEnabled ?: true))
        }
    }) {
        Label(attrs = { classes("d-block", "mb-3") }) {
            Text("Name")
            Input(InputType.Text) {
                value(name)
                maxLength(WEBHOOK_NAME_LENGTH_MAX)
                classes("form-control", "mt-1")
                onInput { name = it.value }
            }
        }
        Label(attrs = { classes("d-block", "mb-3") }) {
            Text("Address")
            Input(InputType.Url) {
                value(url)
                maxLength(WEBHOOK_URL_LENGTH_MAX)
                placeholder("http://192.168.1.10:8123/api/webhook/…")
                classes("form-control", "mt-1")
                onInput { url = it.value }
            }
        }
        Fieldset({ classes("mb-2") }) {
            Legend({ classes("fs-6") }) { Text("Events") }
            WebhookEvent.entries.forEach { event ->
                Label(attrs = { classes("form-check") }) {
                    CheckboxInput(checked = event in events) {
                        classes("form-check-input")
                        onChange { events = if (it.value) events + event else events - event }
                    }
                    Text(event.label)
                }
            }
        }
        FormActions(if (webhook == null) "Add webhook" else "Save webhook", canSave, onCancel)
    }
}

private val WebhookEvent.label: String
    get() = when (this) {
        WebhookEvent.PLAYBACK_STARTED -> "Playback started"
        WebhookEvent.PLAYBACK_PAUSED -> "Playback paused"
        WebhookEvent.PLAYBACK_RESUMED -> "Playback resumed"
        WebhookEvent.PLAYBACK_STOPPED -> "Playback stopped"
        WebhookEvent.PLAYBACK_WATCHED -> "Title watched"
        WebhookEvent.TITLES_ADDED -> "Titles added"
        WebhookEvent.USER_NEW_DEVICE -> "User signed in on a new device"
        WebhookEvent.JOB_FAILED -> "Work of the server failed"
    }
