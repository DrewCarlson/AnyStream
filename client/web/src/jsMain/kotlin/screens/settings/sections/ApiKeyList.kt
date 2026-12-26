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
import anystream.models.api.API_KEY_NAME_LENGTH_MAX
import anystream.models.api.CreateApiKeyBody
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.account.details
import io.ktor.http.HttpStatusCode
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ATarget
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.readOnly
import org.jetbrains.compose.web.attributes.target
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLInputElement
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

@Composable
internal fun ApiKeyList(model: AccountScreenModel) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var isFormOpen by remember { mutableStateOf(false) }
    var isCreating by remember { mutableStateOf(false) }
    var newKey by remember { mutableStateOf<String?>(null) }

    val keys = model.apiKeys.orEmpty()
    if (keys.isNotEmpty()) {
        Ul({
            classes("list-unstyled", "mb-3")
            attr("aria-label", "API keys")
        }) {
            keys.forEach { apiKey ->
                key(apiKey.id) {
                    SettingsRow(apiKey.name, listOf(apiKey.details(Clock.System.now()))) {
                        SettingsButton("Revoke", "Revoke ${apiKey.name}", isDangerous = true) {
                            if (window.confirm("Revoke ${apiKey.name}? Apps that use it will stop working.")) model.onRevokeApiKey(apiKey)
                        }
                    }
                }
            }
        }
    }
    if (model.hasFailedToRevoke) FormMessage("Couldn't revoke the key. Try again.", isError = true)
    newKey?.let { SecretField("Your new key", it) }
    if (!isFormOpen) {
        SettingsButton("Create a key") {
            newKey = null
            isFormOpen = true
        }
        P({ classes("as-setting-hint", "mt-3", "mb-0") }) {
            A("${client.core.serverUrl.orEmpty()}/api/openapi.json", { target(ATarget.Blank) }) { Text("OpenAPI description") }
        }
        return
    }
    ApiKeyForm(isCreating, onCancel = { isFormOpen = false }) { name, isReadOnly, lifetime ->
        if (isCreating) return@ApiKeyForm
        isCreating = true
        scope.launch {
            try {
                val expiresAt = lifetime?.let { Clock.System.now() + it }
                newKey = client.user.createApiKey(CreateApiKeyBody(name, isReadOnly, expiresAt)).key
                isFormOpen = false
                model.onRetry()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // The server tells why nobody can create one here.
                val reason = (e as? AnyStreamClientException)?.takeIf { it.response?.status == HttpStatusCode.Forbidden }?.message
                toaster.show("Couldn't create the key", ToastLevel.Error, reason)
            } finally {
                isCreating = false
            }
        }
    }
}

@Composable
private fun ApiKeyForm(
    isCreating: Boolean,
    onCancel: () -> Unit,
    onCreate: (name: String, isReadOnly: Boolean, lifetime: Duration?) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var isReadOnly by remember { mutableStateOf(true) }
    var lifetime by remember { mutableStateOf<Duration?>(null) }
    Form(attrs = {
        onSubmit {
            it.preventDefault()
            if (name.isNotBlank()) onCreate(name.trim(), isReadOnly, lifetime)
        }
    }) {
        Label(attrs = { classes("d-block", "mb-3") }) {
            Text("What's this key for?")
            Input(InputType.Text) {
                value(name)
                maxLength(API_KEY_NAME_LENGTH_MAX)
                classes("form-control", "mt-1")
                onInput { name = it.value }
            }
        }
        SelectRow(
            label = "Access",
            description = "Keys can't do more than your account or change your password",
            options = listOf(true to "Read-only", false to "Read and write"),
            selected = isReadOnly,
            isEnabled = !isCreating,
        ) { isReadOnly = it }
        SelectRow(
            label = "Expires",
            description = null,
            options = listOf(null to "Never", 30.days to "In 30 days", 90.days to "In 90 days", 365.days to "In 1 year"),
            selected = lifetime,
            isEnabled = !isCreating,
        ) { lifetime = it }
        FormActions("Create key", isEnabled = !isCreating && name.isNotBlank(), onCancel)
    }
}

@Composable
internal fun FormActions(
    submit: String,
    isEnabled: Boolean,
    onCancel: () -> Unit,
) {
    Div({
        classes("d-flex", "mt-3")
        style { gap(12.px) }
    }) {
        Button({
            type(ButtonType.Submit)
            classes("as-btn-primary")
            if (!isEnabled) disabled()
        }) { Text(submit) }
        SettingsButton("Cancel", onClick = onCancel)
    }
}

/** Something that the server only tells once. */
@Composable
internal fun SecretField(
    label: String,
    secret: String,
) {
    Div({
        classes("border", "rounded-3", "p-3", "mb-3")
        attr("role", "status")
    }) {
        Label(attrs = { classes("d-block") }) {
            Text(label)
            Input(InputType.Text) {
                value(secret)
                readOnly()
                classes("form-control", "mt-1", "font-monospace")
                // One click is enough to copy it.
                onFocus { it.target.unsafeCast<HTMLInputElement>().select() }
            }
        }
        Small({ classes("text-secondary") }) { Text("Copy it now. It won't be shown again.") }
    }
}
