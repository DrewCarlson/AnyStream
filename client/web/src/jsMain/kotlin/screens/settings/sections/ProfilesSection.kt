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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.Avatar
import anystream.components.Dialog
import anystream.components.ErrorBar
import anystream.components.css
import anystream.models.AvatarColor
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.Permission
import anystream.models.api.MANAGED_PROFILES_MAX
import anystream.models.api.PIN_LENGTH_MAX
import anystream.models.api.PIN_LENGTH_MIN
import anystream.models.api.PROFILE_NAME_LENGTH_MAX
import anystream.models.api.Profile
import anystream.models.api.ProfileBody
import anystream.models.api.isValidPin
import anystream.presentation.profile.PinPrompt
import anystream.presentation.profile.ProfilesScreenModel
import anystream.presentation.profile.ProfilesScreenPresenter
import anystream.presentation.profile.ProfilesScreenProps
import anystream.screens.settings.AccessChoice
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.label
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.web.attributes.AutoComplete
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.autoComplete
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.name
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

private val PROFILE_PERMISSIONS = setOf(Permission.ViewCollection)

/** The people who use this browser. */
@Composable
fun ProfilesSection() {
    val client = LocalAnyStreamClient.current
    val presenter = remember(client) { ProfilesScreenPresenter(client) }
    // The whole page starts over for the next user.
    val props = remember { ProfilesScreenProps(onSwitched = {}, zoneId = browserZoneId()) }
    SettingsSection(
        title = "Profiles",
        subtitle = "Everyone who shares your account can have their own history, lists and limits.",
    ) {
        when (val model = presenter.model(props)) {
            ProfilesScreenModel.Loading -> {
                LoadingText()
            }

            is ProfilesScreenModel.LoadingFailed -> {
                ErrorBar(model.message, model.onRetry)
            }

            is ProfilesScreenModel.Loaded -> {
                Profiles(model)
                model.pinPrompt?.let { PinDialog(it, model.isSwitching) }
                model.viewingTime?.let { ViewingTimeDialog(it) }
            }
        }
    }
}

@Composable
private fun Profiles(model: ProfilesScreenModel.Loaded) {
    val client = LocalAnyStreamClient.current
    val libraries by client.library.libraries.collectAsState()
    var edited by remember { mutableStateOf<Profile?>(null) }
    var isCreating by remember { mutableStateOf(false) }
    model.message?.let { FormMessage(it, isError = true) }
    val canOnlyWatch = client.user.userPermissions().all { it == Permission.ViewCollection }
    val owner = model.profiles.firstOrNull { !it.user.isManaged }
    if (model.canManage && !canOnlyWatch && owner?.hasPin == false && model.profiles.size > 1) {
        FormMessage(
            "Set a PIN for yourself. As you can manage the server, nobody can switch back to you without one.",
            isError = false,
        )
    }
    Ul({ classes("list-unstyled", "mb-3") }) {
        model.profiles.forEach { profile ->
            key(profile.user.id) {
                ProfileRow(
                    profile = profile,
                    isCurrent = profile.user.id == model.currentUserId,
                    isSwitching = model.isSwitching,
                    libraries = libraries,
                    onSwitch = { model.onSelect(profile) },
                    onViewingTime = model.onShowViewingTime?.takeIf { profile.user.isManaged }?.let { show -> { show(profile) } },
                    onEdit = if (model.canManage) ({ edited = profile }) else null,
                )
            }
        }
    }
    if (model.canManage && model.profiles.size <= MANAGED_PROFILES_MAX) SettingsButton("Add profile") { isCreating = true }
    if (isCreating) ProfileDialog(profile = null, libraries, onChanged = model.onReload, onClose = { isCreating = false })
    edited?.let { ProfileDialog(it, libraries, onChanged = model.onReload, onClose = { edited = null }) }
}

@Composable
private fun ProfileRow(
    profile: Profile,
    isCurrent: Boolean,
    isSwitching: Boolean,
    libraries: List<Library>,
    onSwitch: () -> Unit,
    onViewingTime: (() -> Unit)?,
    onEdit: (() -> Unit)?,
) {
    val name = profile.user.displayName
    Li({ classes("as-setting-row") }) {
        Avatar(name, size = 40, color = profile.user.avatarColor)
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text(if (isCurrent) "$name (in use)" else name) }
            val details = listOfNotNull(
                if (profile.hasPin) "Needs a PIN" else null,
                profile.access?.label(PROFILE_PERMISSIONS, libraries),
            )
            if (details.isNotEmpty()) Div({ classes("as-setting-hint") }) { Text(details.joinToString(" · ")) }
        }
        if (onViewingTime != null) SettingsButton("Viewing time", "Viewing time of $name", onClick = onViewingTime)
        if (onEdit != null) SettingsButton("Edit", "Edit $name", onClick = onEdit)
        if (!isCurrent) SettingsButton("Switch", "Switch to $name", isEnabled = !isSwitching, onClick = onSwitch)
    }
}

@Composable
private fun PinDialog(
    prompt: PinPrompt,
    isSwitching: Boolean,
) {
    var pin by remember { mutableStateOf("") }
    LaunchedEffect(prompt.error) { if (prompt.error != null) pin = "" }
    val canConfirm = isValidPin(pin) && !isSwitching
    Dialog("PIN of ${prompt.profile.user.displayName}", prompt.onDismiss) {
        Form(attrs = {
            onSubmit {
                it.preventDefault()
                if (canConfirm) prompt.onConfirm(pin)
            }
        }) {
            PinField("PIN", pin) { pin = it }
            prompt.error?.let { FormMessage(it, isError = true) }
            DialogButtons {
                SettingsButton("Cancel", onClick = prompt.onDismiss)
                SubmitButton("Switch", canConfirm)
            }
        }
    }
}

/** @param profile null for a new one. */
@Composable
private fun ProfileDialog(
    profile: Profile?,
    libraries: List<Library>,
    onChanged: () -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(profile?.user?.displayName.orEmpty()) }
    var color by remember { mutableStateOf(profile?.user?.avatarColor) }
    var limits by remember { mutableStateOf(profile?.limits ?: ContentAccess.All) }
    var error by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }

    /** @param request returns why it was refused. */
    fun change(request: suspend () -> String?) {
        if (isBusy) return
        isBusy = true
        error = null
        scope.launch {
            try {
                // Closing the dialog doesn't take it back.
                error = withContext(NonCancellable) { request().also { if (it == null) onChanged() } }
                if (error == null) onClose()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                error = "The change couldn't be saved."
            } finally {
                isBusy = false
            }
        }
    }

    suspend fun save(): String? {
        if (profile == null) {
            val created = client.household.createProfile(ProfileBody(name.trim(), color, limits))
            return if (created == null) "You can't have more than $MANAGED_PROFILES_MAX profiles." else null
        }
        val body = ProfileBody(name.trim(), color, limits.takeIf { it != profile.limits && profile.user.isManaged })
        client.household.updateProfile(profile.user.id, body)
        return null
    }
    val canSave = name.isNotBlank() && !isBusy
    Dialog(if (profile == null) "New profile" else "Edit ${profile.user.displayName}", onClose) {
        Form(attrs = {
            onSubmit {
                it.preventDefault()
                if (canSave) change(::save)
            }
        }) {
            Label(attrs = { classes("d-block", "mb-3") }) {
                Text("Name")
                Input(InputType.Text) {
                    value(name)
                    autoComplete(AutoComplete.off)
                    maxLength(PROFILE_NAME_LENGTH_MAX)
                    classes("form-control", "mt-1")
                    onInput { name = it.value }
                }
            }
            ColorChoice(color) { color = it }
            if (profile == null || profile.user.isManaged) {
                AccessChoice("What the profile can see", limits, PROFILE_PERMISSIONS, libraries) { limits = it }
                P({ classes("small", "text-secondary") }) { Text("It never sees more than you do yourself.") }
            }
            error?.let { FormMessage(it, isError = true) }
            DialogButtons {
                SettingsButton("Cancel", onClick = onClose)
                SubmitButton(if (profile == null) "Add" else "Save", canSave)
            }
        }
        if (profile != null) {
            PinForm(profile, isBusy) { newPin ->
                change {
                    client.household.setPin(profile.user.id, newPin)
                    null
                }
            }
            if (profile.user.isManaged) {
                SettingsButton("Delete profile", isEnabled = !isBusy, isDangerous = true) {
                    val deleted = "${profile.user.displayName} and everything they have watched"
                    if (window.confirm("Delete $deleted? This can't be undone.")) {
                        change {
                            client.household.deleteProfile(profile.user.id)
                            null
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PinForm(
    profile: Profile,
    isBusy: Boolean,
    onChange: (String?) -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    val canSave = isValidPin(pin) && !isBusy
    Form(attrs = {
        classes("my-4")
        onSubmit {
            it.preventDefault()
            if (canSave) onChange(pin)
        }
    }) {
        PinField("New PIN with $PIN_LENGTH_MIN to $PIN_LENGTH_MAX digits", pin) { pin = it }
        DialogButtons {
            if (profile.hasPin) SettingsButton("Remove PIN", isEnabled = !isBusy) { onChange(null) }
            SubmitButton(if (profile.hasPin) "Change PIN" else "Set PIN", canSave)
        }
    }
}

@Composable
private fun PinField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
) {
    Label(attrs = { classes("d-block", "mb-3") }) {
        Text(label)
        Input(InputType.Password) {
            value(value)
            // Browsers would offer the password of the account.
            attr("autocomplete", "one-time-code")
            attr("inputmode", "numeric")
            maxLength(PIN_LENGTH_MAX)
            classes("form-control", "mt-1")
            onInput { onChange(it.value) }
        }
    }
}

@Composable
private fun ColorChoice(
    selected: AvatarColor?,
    onChange: (AvatarColor?) -> Unit,
) {
    Fieldset({ classes("mb-3") }) {
        Legend({ classes("fs-6") }) { Text("Color") }
        Div({
            classes("d-flex", "flex-wrap")
            style { gap(8.px, 16.px) }
        }) {
            (listOf(null) + AvatarColor.entries).forEach { color ->
                Label(attrs = { classes("d-flex", "align-items-center", "gap-2") }) {
                    RadioInput(checked = color == selected) {
                        name("profile-color")
                        onChange { onChange(color) }
                    }
                    Span({
                        style {
                            width(16.px)
                            height(16.px)
                            borderRadius(50.percent)
                            property("background", color?.css ?: "var(--bs-primary)")
                        }
                    })
                    Text(color?.label ?: "Standard")
                }
            }
        }
    }
}

@Composable
private fun DialogButtons(content: @Composable () -> Unit) {
    Div({
        classes("d-flex", "flex-wrap", "justify-content-end")
        style { gap(10.px) }
    }) { content() }
}

@Composable
private fun SubmitButton(
    text: String,
    isEnabled: Boolean,
) {
    Button({
        type(ButtonType.Submit)
        classes("as-btn-primary")
        if (!isEnabled) disabled()
    }) { Text(text) }
}
