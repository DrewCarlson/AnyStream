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
import anystream.models.Library
import anystream.models.Permission
import anystream.models.api.PIN_LENGTH_MAX
import anystream.models.api.PIN_LENGTH_MIN
import anystream.models.api.PROFILE_NAME_LENGTH_MAX
import anystream.models.api.Profile
import anystream.models.api.isValidPin
import anystream.presentation.profile.AddAccountModel
import anystream.presentation.profile.PinPrompt
import anystream.presentation.profile.ProfileDraft
import anystream.presentation.profile.ProfileEditorModel
import anystream.presentation.profile.ProfilesScreenModel
import anystream.presentation.profile.ProfilesScreenPresenter
import anystream.presentation.profile.ProfilesScreenProps
import anystream.presentation.profile.REMOVE_ACCOUNT_TEXT
import anystream.presentation.profile.label
import anystream.presentation.profile.saveProfile
import anystream.screens.settings.AccessChoice
import anystream.screens.settings.SettingsSection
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
private const val NEW_PIN = "New PIN with $PIN_LENGTH_MIN to $PIN_LENGTH_MAX digits"

/** The people who use this browser. */
@Composable
fun ProfilesSection() {
    val client = LocalAnyStreamClient.current
    val presenter = remember(client) { ProfilesScreenPresenter(client) }
    // The whole page starts over for the next user.
    val props = remember { ProfilesScreenProps(onSwitched = {}, zoneId = browserZoneId()) }
    SettingsSection(
        title = "Profiles",
        subtitle = "Everyone who shares your devices can have their own history, lists and limits.",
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
                model.pinPrompt?.let {
                    PinDialog(it, model.isSwitching, title = "PIN for ${it.profile.user.displayName}", action = "Switch")
                }
                model.ownPin?.let { PinDialog(it, model.isSwitching, title = "Set a PIN for yourself", action = "Continue", isNew = true) }
                // Others are changed in the dialogs of this section.
                model.editor?.let { NewProfileDialog(it) }
                model.addAccount?.let { AddAccountDialog(it) }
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
    var isAdding by remember { mutableStateOf(false) }
    model.message?.let { FormMessage(it, isError = true) }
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
                    onEdit = if (model.canEdit(profile)) ({ edited = profile }) else null,
                )
            }
        }
    }
    if (model.canAdd) SettingsButton("Add profile") { isAdding = true }
    if (isAdding) AddProfileDialog(model.onAdd, model.onAddAccount, onClose = { isAdding = false })
    edited?.let {
        ProfileDialog(
            profile = it,
            isOwn = it.user.id == model.currentUserId,
            pinReason = model.pinReason(it),
            libraries = libraries,
            onChanged = model.onReload,
            onClose = { edited = null },
        )
    }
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
                if (profile.addedTo != null) "Own account" else null,
                profile.access?.label(PROFILE_PERMISSIONS, libraries),
            )
            if (details.isNotEmpty()) Div({ classes("as-setting-hint") }) { Text(details.joinToString(" · ")) }
        }
        if (onViewingTime != null) SettingsButton("Viewing time", "Viewing time for $name", onClick = onViewingTime)
        if (onEdit != null) SettingsButton("Edit", "Edit $name", onClick = onEdit)
        if (!isCurrent) SettingsButton("Switch", "Switch to $name", isEnabled = !isSwitching, onClick = onSwitch)
    }
}

@Composable
private fun PinDialog(
    prompt: PinPrompt,
    isSwitching: Boolean,
    title: String,
    action: String,
    isNew: Boolean = false,
) {
    var pin by remember { mutableStateOf("") }
    LaunchedEffect(prompt.error) { if (prompt.error != null && !isNew) pin = "" }
    val canConfirm = isValidPin(pin) && !isSwitching
    Dialog(title, prompt.onDismiss) {
        prompt.hint?.let { P { Text(it) } }
        Form(attrs = {
            onSubmit {
                it.preventDefault()
                if (canConfirm) prompt.onConfirm(pin)
            }
        }) {
            PinField(if (isNew) NEW_PIN else "PIN", pin) { pin = it }
            prompt.error?.let { FormMessage(it, isError = true) }
            DialogButtons {
                SettingsButton("Cancel", onClick = prompt.onDismiss)
                SubmitButton(action, canConfirm)
            }
        }
    }
}

/** Asks who the new profile is for. */
@Composable
private fun AddProfileDialog(
    onAdd: () -> Unit,
    onAddAccount: () -> Unit,
    onClose: () -> Unit,
) {
    Dialog("Add profile", onClose) {
        Ul({ classes("list-unstyled", "mb-3") }) {
            SettingsRow("Someone without an account", listOf("The profile has no password. You choose what it can see.")) {
                SettingsButton("New profile") {
                    onClose()
                    onAdd()
                }
            }
            SettingsRow("Someone with an account", listOf("It keeps its own password and history. It can only watch on your devices.")) {
                SettingsButton("Add existing account") {
                    onClose()
                    onAddAccount()
                }
            }
        }
        DialogButtons { SettingsButton("Cancel", onClick = onClose) }
    }
}

@Composable
private fun NewProfileDialog(model: ProfileEditorModel) {
    Dialog("New profile", model.onClose) {
        Form(attrs = {
            onSubmit {
                it.preventDefault()
                if (model.canSave) model.onSave()
            }
        }) {
            ProfileFields(model.draft, isManaged = true, model.libraries, model.onDraftChange)
            model.error?.let { FormMessage(it, isError = true) }
            DialogButtons {
                SettingsButton("Cancel", onClick = model.onClose)
                SubmitButton("Add", model.canSave)
            }
        }
    }
}

@Composable
private fun AddAccountDialog(model: AddAccountModel) {
    val draft = model.draft
    Dialog("Add existing account", model.onClose) {
        P { Text("The other person signs in here once to agree.") }
        Form(attrs = {
            onSubmit {
                it.preventDefault()
                model.onAdd()
            }
        }) {
            // The browser would fill in the account of the user.
            AccountField("Username", draft.username, InputType.Text) { username -> model.onDraftChange { it.copy(username = username) } }
            AccountField("Password", draft.password, InputType.Password, "new-password") { password ->
                model.onDraftChange { it.copy(password = password) }
            }
            if (model.needsPin) {
                P { Text("Choose a PIN that others in the household need to switch to this account.") }
                PinField(NEW_PIN, draft.pin) { pin -> model.onDraftChange { it.copy(pin = pin) } }
            }
            if (model.needsCode) {
                P { Text("Enter the code from the authenticator app, or a recovery code.") }
                AccountField("Code", draft.code, InputType.Text, "one-time-code") { code -> model.onDraftChange { it.copy(code = code) } }
            }
            model.error?.let { FormMessage(it, isError = true) }
            DialogButtons {
                SettingsButton("Cancel", onClick = model.onClose)
                SubmitButton("Add", model.canAdd)
            }
        }
    }
}

@Composable
private fun AccountField(
    label: String,
    value: String,
    type: InputType<String>,
    autoComplete: String = "off",
    onChange: (String) -> Unit,
) {
    Label(attrs = { classes("d-block", "mb-3") }) {
        Text(label)
        Input(type) {
            value(value)
            attr("autocomplete", autoComplete)
            attr("autocapitalize", "none")
            classes("form-control", "mt-1")
            onInput { onChange(it.value) }
        }
    }
}

@Composable
private fun ProfileFields(
    draft: ProfileDraft,
    isManaged: Boolean,
    libraries: List<Library>,
    onChange: ((ProfileDraft) -> ProfileDraft) -> Unit,
) {
    Label(attrs = { classes("d-block", "mb-3") }) {
        Text("Name")
        Input(InputType.Text) {
            value(draft.name)
            autoComplete(AutoComplete.off)
            maxLength(PROFILE_NAME_LENGTH_MAX)
            classes("form-control", "mt-1")
            onInput { event -> onChange { it.copy(name = event.value) } }
        }
    }
    ColorChoice(draft.avatarColor) { avatarColor -> onChange { it.copy(avatarColor = avatarColor) } }
    if (isManaged) {
        AccessChoice(
            "What the profile can see",
            draft.limits,
            PROFILE_PERMISSIONS,
            libraries,
        ) { limits -> onChange { it.copy(limits = limits) } }
        P({ classes("small", "text-secondary") }) { Text("A profile never sees more than you do.") }
    }
}

@Composable
private fun ProfileDialog(
    profile: Profile,
    isOwn: Boolean,
    pinReason: String?,
    libraries: List<Library>,
    onChanged: () -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(ProfileDraft(profile)) }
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
                error = "Couldn't save your change. Try again."
            } finally {
                isBusy = false
            }
        }
    }

    val removeAccount = @Composable {
        SettingsButton(if (isOwn) "Leave household" else "Remove from household", isEnabled = !isBusy, isDangerous = true) {
            val question = if (isOwn) "Leave ${profile.addedTo}'s household?" else "Remove ${profile.user.displayName}?"
            if (window.confirm("$question $REMOVE_ACCOUNT_TEXT")) {
                change {
                    client.household.removeAccount(profile.user.id)
                    null
                }
            }
        }
    }
    val canSave = draft.name.isNotBlank() && !isBusy
    Dialog("Edit ${profile.user.displayName}", onClose) {
        if (profile.addedTo != null && !isOwn) {
            P { Text("${profile.user.displayName} has their own account, so only they can change it.") }
            error?.let { FormMessage(it, isError = true) }
            removeAccount()
            return@Dialog
        }
        Form(attrs = {
            onSubmit {
                it.preventDefault()
                if (canSave) change { client.household.saveProfile(profile, draft) }
            }
        }) {
            ProfileFields(draft, profile.user.isManaged, libraries) { change -> draft = change(draft) }
            error?.let { FormMessage(it, isError = true) }
            DialogButtons {
                SettingsButton("Cancel", onClick = onClose)
                SubmitButton("Save", canSave)
            }
        }
        PinForm(profile, isBusy, pinReason) { newPin ->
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
        if (profile.addedTo != null) removeAccount()
    }
}

@Composable
private fun PinForm(
    profile: Profile,
    isBusy: Boolean,
    /** Why it can't be removed, null when it can. */
    pinReason: String?,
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
        PinField(NEW_PIN, pin) { pin = it }
        if (profile.hasPin && pinReason != null) P({ classes("small", "text-secondary") }) { Text(pinReason) }
        DialogButtons {
            if (profile.hasPin && pinReason == null) SettingsButton("Remove PIN", isEnabled = !isBusy) { onChange(null) }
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
                            property("background", color?.css ?: "#2a2d34")
                        }
                    })
                    Text(color?.label ?: "Default")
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
