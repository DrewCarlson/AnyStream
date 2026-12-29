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
package anystream.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.Avatar
import anystream.components.DialogError
import anystream.components.DialogFrame
import anystream.components.settings.FooterButton
import anystream.components.settings.QuestionFrame
import anystream.components.settings.SubmitButton
import anystream.models.api.PIN_LENGTH_MAX
import anystream.models.api.PIN_LENGTH_MIN
import anystream.models.api.Profile
import anystream.models.api.isValidPin
import anystream.presentation.profile.PinPrompt
import anystream.presentation.profile.ProfilesScreenModel
import anystream.presentation.profile.ProfilesScreenPresenter
import anystream.presentation.profile.ProfilesScreenProps
import anystream.presentation.profile.StartScreenPresenter
import anystream.presentation.profile.StartScreenProps
import anystream.screens.auth.AuthErrorBanner
import anystream.screens.auth.AuthLayout
import anystream.screens.auth.AuthLink
import anystream.screens.settings.sections.LoadingText
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

private const val TITLE = "Who's watching?"

/** The profiles of the household. The page starts over once another one is signed in. */
@Composable
internal fun ProfileSwitcher(onClose: () -> Unit) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val presenter = remember(client) { ProfilesScreenPresenter(client) }
    val model = presenter.model(
        ProfilesScreenProps(
            onSwitched = onClose,
            onManageClicked = {
                onClose()
                router.navigate(settingsAddress("profiles"))
            },
        ),
    )
    val loaded = model as? ProfilesScreenModel.Loaded
    val ownPin = loaded?.ownPin
    val prompt = loaded?.pinPrompt
    when {
        ownPin != null -> PinDialog("Set a PIN for yourself", "Continue", ownPin, loaded.isSwitching, isNew = true)

        prompt != null -> PinDialog("PIN for ${prompt.profile.user.displayName}", "Switch", prompt, loaded.isSwitching)

        else -> DialogFrame(TITLE, onClose, attrs = { classes("as-form-dialog", "is-small") }) {
            Div({ classes("as-form") }) {
                Div({ classes("as-form-header") }) { H2 { Text(TITLE) } }
                Div({ classes("as-form-body") }) {
                    when (model) {
                        is ProfilesScreenModel.Loading -> LoadingText()
                        is ProfilesScreenModel.LoadingFailed -> DialogError(model.message)
                        is ProfilesScreenModel.Loaded -> Profiles(model)
                    }
                }
                Div({ classes("as-form-footer") }) {
                    loaded?.onManage?.let { FooterButton("Manage profiles", onClick = it) }
                    if (model is ProfilesScreenModel.LoadingFailed) FooterButton("Try again", onClick = model.onRetry)
                    FooterButton("Cancel", onClick = onClose)
                }
            }
        }
    }
}

/** Before anything else, when the browser was closed since the last visit. */
@Composable
internal fun StartScreen(presenter: StartScreenPresenter) {
    val model = presenter.model(StartScreenProps())
    var isSigningOut by remember { mutableStateOf(false) }
    val signOut = model.signOut
    AuthLayout(
        headline = TITLE,
        subtext = null,
        form = {
            when (model) {
                is ProfilesScreenModel.Loading -> {
                    LoadingText()
                }

                is ProfilesScreenModel.LoadingFailed -> {
                    AuthErrorBanner(model.message)
                    Div({ classes("as-form-footer") }) { FooterButton("Try again", onClick = model.onRetry) }
                }

                is ProfilesScreenModel.Loaded -> {
                    Profiles(model)
                }
            }
            if (signOut != null) Div({ classes("as-auth-footer") }) { AuthLink("Sign out") { isSigningOut = true } }
        },
    )
    val loaded = model as? ProfilesScreenModel.Loaded
    val ownPin = loaded?.ownPin
    val prompt = loaded?.pinPrompt
    when {
        isSigningOut && signOut != null -> QuestionFrame(
            title = "Sign out?",
            text = null,
            confirm = "Sign out",
            isBusy = signOut.isRunning,
            onConfirm = {
                LastPlace.clear()
                signOut.onSignOut()
            },
            onDismiss = { isSigningOut = false },
        )

        ownPin != null -> PinDialog("Set a PIN for yourself", "Continue", ownPin, loaded.isSwitching, isNew = true)

        prompt != null -> PinDialog("PIN for ${prompt.profile.user.displayName}", "Continue", prompt, loaded.isSwitching) {
            // With others it is on the page behind.
            if (loaded.profiles.size == 1) FooterButton("Sign out", isEnabled = !loaded.isSwitching) { isSigningOut = true }
        }
    }
}

@Composable
private fun Profiles(model: ProfilesScreenModel.Loaded) {
    Div({ classes("as-profiles") }) { model.profiles.forEach { ProfileButton(it, model) } }
    model.message?.let { DialogError(it) }
}

@Composable
private fun ProfileButton(
    profile: Profile,
    model: ProfilesScreenModel.Loaded,
) {
    val user = profile.user
    val isCurrent = user.id == model.currentUserId
    Button({
        attr("type", "button")
        if (isCurrent) attr("aria-current", "true")
        if (isCurrent) attr("autofocus", "")
        if (model.isSwitching) attr("disabled", "")
        onClick { model.onSelect(profile) }
    }) {
        Avatar(user.displayName, size = 64, color = user.avatarColor)
        Span { Text(user.displayName) }
        if (profile.hasPin && (!isCurrent || model.signOut != null)) Span({ classes("as-setting-hint") }) { Text("Needs a PIN") }
    }
}

@Composable
internal fun PinDialog(
    title: String,
    action: String,
    prompt: PinPrompt,
    isBusy: Boolean,
    isNew: Boolean = false,
    moreButtons: @Composable () -> Unit = {},
) {
    var pin by remember(title) { mutableStateOf("") }
    LaunchedEffect(prompt.error, isBusy) { if (prompt.error != null && !isBusy && !isNew) pin = "" }
    DialogFrame(title, prompt.onDismiss, attrs = { classes("as-form-dialog", "is-small") }) {
        Form(attrs = {
            classes("as-form")
            addEventListener("submit") {
                it.preventDefault()
                if (isValidPin(pin) && !isBusy) prompt.onConfirm(pin)
            }
        }) {
            Div({ classes("as-form-header") }) { H2 { Text(title) } }
            Div({ classes("as-form-body") }) {
                prompt.hint?.let { P { Text(it) } }
                Label(attrs = { classes("d-block") }) {
                    Text(if (isNew) "$PIN_LENGTH_MIN to $PIN_LENGTH_MAX digits" else "PIN")
                    Input(InputType.Password) {
                        classes("form-control", "is-pin", "mt-1")
                        value(pin)
                        attr("autofocus", "")
                        attr("autocomplete", "one-time-code")
                        attr("inputmode", "numeric")
                        attr("maxlength", "$PIN_LENGTH_MAX")
                        onInput { event -> pin = event.value.filter { it in '0'..'9' } }
                    }
                }
                prompt.error?.let { DialogError(it) }
            }
            Div({ classes("as-form-footer") }) {
                moreButtons()
                FooterButton("Cancel", isEnabled = !isBusy, onClick = prompt.onDismiss)
                SubmitButton(action, isValidPin(pin) && !isBusy)
            }
        }
    }
}
