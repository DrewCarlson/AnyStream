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
package anystream.ui.profile

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.api.PIN_LENGTH_MAX
import anystream.models.api.PIN_LENGTH_MIN
import anystream.models.api.Profile
import anystream.models.api.isValidPin
import anystream.presentation.profile.PinPrompt
import anystream.presentation.profile.ProfilesScreenModel
import anystream.ui.components.Avatar
import anystream.ui.components.ErrorState
import anystream.ui.components.MenuAction
import anystream.ui.components.MessageBar
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.forms.FieldEnd
import anystream.ui.forms.FieldError
import anystream.ui.forms.FieldHelp
import anystream.ui.forms.FormAction
import anystream.ui.forms.FormFrame
import anystream.ui.forms.FormRowPlace
import anystream.ui.forms.LocalFormFrame
import anystream.ui.forms.LocalFormRow
import anystream.ui.forms.PinPad
import anystream.ui.forms.SecretField
import anystream.ui.forms.startsInView
import anystream.ui.login.OutlineTextField
import anystream.ui.settings.SettingsMessage
import anystream.ui.settings.pages.SignOutQuestion
import anystream.ui.settings.pages.label
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.bottomInset
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.scrollsVertically
import anystream.ui.util.takesFocus

private const val PIN_FIELD = "pin"
private const val TITLE = "Who's watching?"

@Composable
fun ProfilesScreen(
    model: ProfilesScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isSigningOut by rememberSaveable { mutableStateOf(false) }
    val signOut = model.signOut
    val askToSignOut = signOut?.let { { if (!it.isRunning) isSigningOut = true } }
    Box(modifier.fillMaxSize()) {
        Column {
            // At the start of the app there is nothing to go back to.
            if (signOut == null) {
                ScreenHeader(title = TITLE, onBackClick = onBackClick, modifier = Modifier.listWidth())
            }
            when (model) {
                is ProfilesScreenModel.Loading -> {
                    StatusScreen()
                }

                is ProfilesScreenModel.LoadingFailed -> {
                    ErrorState(
                        model.message,
                        model.onRetry,
                        other = askToSignOut?.let { MenuAction(signOut.label, onClick = it) },
                    )
                }

                is ProfilesScreenModel.Loaded -> {
                    ProfileList(model, askToSignOut)
                }
            }
        }
        if (model is ProfilesScreenModel.Loaded) {
            MessageBar(model.message, model.onMessageShown, Modifier.align(Alignment.BottomCenter).bottomInset())
            model.pinPrompt?.let {
                PinDialog(
                    prompt = it,
                    isLocked = model.isSwitching,
                    title = "PIN for ${it.profile.user.displayName}",
                    action = if (signOut == null) "Switch" else "Continue",
                    // With others it is on the page behind.
                    second = askToSignOut?.takeIf { model.profiles.size == 1 }?.let { ask -> FormAction(signOut.label, ask) },
                )
            }
            model.ownPin?.let {
                PinDialog(it, isLocked = model.isSwitching, title = "Set a PIN for yourself", action = "Continue", isNew = true)
            }
        }
        if (isSigningOut && signOut != null) SignOutQuestion(signOut, onDismiss = { isSigningOut = false })
    }
}

@Composable
private fun ProfileList(
    model: ProfilesScreenModel.Loaded,
    onSignOut: (() -> Unit)?,
) {
    val firstId = model.currentUserId.takeIf { id -> model.profiles.any { it.user.id == id } }
        ?: model.profiles
            .firstOrNull()
            ?.user
            ?.id
    Column(
        modifier = Modifier
            .fillMaxSize()
            .scrollsVertically()
            .listWidth()
            .padding(horizontal = Space.m, vertical = Space.l)
            .bottomInset(),
        verticalArrangement = Arrangement.spacedBy(Space.l, if (onSignOut == null) Alignment.Top else Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (onSignOut != null) {
            Text(TITLE, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            model.profiles.forEach { profile ->
                key(profile.user.id.value) {
                    ProfileTile(
                        profile = profile,
                        isCurrent = profile.user.id == model.currentUserId,
                        onClick = { model.onSelect(profile) },
                        modifier = Modifier.keepsFocus(isFirst = profile.user.id == firstId),
                    )
                }
            }
        }
        model.onManage?.let { TextButton(onClick = it, modifier = Modifier.keepsFocus()) { Text("Manage profiles") } }
        if (onSignOut != null) {
            TextButton(onClick = onSignOut, modifier = Modifier.keepsFocus()) { Text(model.signOut?.label.orEmpty()) }
        }
    }
}

@Composable
private fun ProfileTile(
    profile: Profile,
    isCurrent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .width(112.dp)
            .focusShape(Corners.medium)
            .selectable(selected = isCurrent, role = Role.RadioButton, onClick = onClick)
            .padding(Space.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.xxs),
    ) {
        val ringColor = if (isCurrent) MaterialTheme.colorScheme.onBackground else Color.Transparent
        Avatar(profile.user, size = 80.dp, modifier = Modifier.border(2.dp, ringColor, Corners.full).padding(Space.xxs))
        Text(
            text = profile.user.displayName,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (profile.hasPin) {
            Text("Needs a PIN", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** @param isNew keeps the PIN after an error, which isn't about the PIN then. */
@Composable
internal fun PinDialog(
    prompt: PinPrompt,
    isLocked: Boolean,
    title: String,
    action: String,
    isNew: Boolean = false,
    second: FormAction? = null,
) {
    // Never in the saved state.
    var pin by remember { mutableStateOf("") }
    var attempts by remember { mutableIntStateOf(0) }
    var isTooShort by remember { mutableStateOf(false) }
    LaunchedEffect(prompt.error, isLocked) {
        if (prompt.error == null || isLocked) return@LaunchedEffect
        if (!isNew) pin = ""
        attempts += 1
    }

    fun confirm() {
        isTooShort = !isValidPin(pin)
        if (isTooShort) {
            attempts += 1
        } else if (!isLocked) {
            prompt.onConfirm(pin)
        }
    }
    FormFrame(
        title = title,
        mainText = action,
        onMain = ::confirm,
        onClose = prompt.onDismiss,
        hasChanges = false,
        isBusy = isLocked,
        isLow = true,
        second = second,
    ) {
        val focus = LocalFormFrame.current?.focus
        // It is all that there is to do here.
        LaunchedEffect(attempts) { focus?.request(PIN_FIELD, isForced = true) }
        val range = "$PIN_LENGTH_MIN to $PIN_LENGTH_MAX digits"
        val error = if (isTooShort) "Enter $range" else prompt.error
        prompt.hint?.let { FieldHelp(it, Modifier.padding(bottom = Space.m)) }
        CompositionLocalProvider(LocalFormRow provides FormRowPlace(PIN_FIELD, 0)) {
            // With a new one after each attempt, as it keeps what is typed.
            key(attempts) {
                val onChange = { entered: String ->
                    pin = entered
                    isTooShort = false
                }
                if (LocalKeyFocus.current.isTelevision) {
                    PinPad(pin, onChange, "PIN", PIN_LENGTH_MAX, onDone = ::confirm)
                } else {
                    SecretField(
                        value = pin,
                        onValueChange = onChange,
                        name = "PIN",
                        end = FieldEnd(hasNext = false, onDone = ::confirm),
                        error = error,
                        isPin = true,
                        maxLength = PIN_LENGTH_MAX,
                    )
                }
            }
        }
        if (error != null) {
            FieldError(error, if (LocalKeyFocus.current.isTelevision) Modifier.startsInView() else Modifier)
        } else if (isNew) {
            FieldHelp(range)
        }
    }
}
