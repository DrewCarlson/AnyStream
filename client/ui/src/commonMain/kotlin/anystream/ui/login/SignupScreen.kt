/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.ui.login

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onFillData
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.models.api.CreateUserResponse
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.auth.signup.generalMessage
import anystream.presentation.auth.signup.message
import anystream.ui.components.BackButton
import anystream.ui.components.PrimaryButton
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.logo_login
import anystream.ui.theme.Space
import org.jetbrains.compose.resources.painterResource

@Composable
internal fun SignupScreen(
    model: SignupScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    // Leaving would hide that the server still creates the account.
    val goBack = { if (!model.isInputLocked) onBackClick() }
    val form = remember { FocusRequester() }
    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(form)
                .pointerInput(Unit) {
                    detectTapGestures {
                        focusManager.clearFocus(force = true)
                    }
                }.verticalScroll(rememberScrollState())
                .padding(vertical = Space.m, horizontal = Space.l),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Image(
                painter = painterResource(Res.drawable.logo_login),
                contentDescription = null,
                modifier = Modifier.size(96.dp),
            )
            Text(
                text = "Create your account",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(top = Space.m, bottom = Space.l).semantics { heading() },
                textAlign = TextAlign.Center,
            )
            SignupForm(model, onSigninClick = onBackClick)
        }
        BackButton(
            onClick = goBack,
            modifier = Modifier.padding(Space.xxs).focusProperties { down = form },
        )
    }
}

@Composable
private fun SignupForm(
    model: SignupScreenModel,
    onSigninClick: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val error = model.signupError
    val generalError = error?.generalMessage
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.formWidth(),
    ) {
        SignupField(
            value = model.serverUrl,
            onValueChange = model.onServerUrlChanged,
            label = "Server address",
            leadingIcon = Icons.Rounded.Dns,
            error = "Can't find an AnyStream server at this address."
                .takeIf { model.isServerUrlInvalid },
            readOnly = model.isInputLocked,
            showSuccess = model.isServerUrlValid,
            keyboardType = KeyboardType.Uri,
            isFirst = true,
            replacements = model.nearbyServers.replacements,
        )
        NearbyServerList(
            nearbyServers = model.nearbyServers,
            isEnabled = !model.isInputLocked,
            modifier = Modifier.padding(bottom = 16.dp),
        )
        SignupField(
            value = model.username,
            onValueChange = model.onUsernameChanged,
            label = "Username",
            leadingIcon = Icons.Rounded.Person,
            error = error?.usernameError?.message,
            readOnly = model.isInputLocked,
            autofill = ContentType.NewUsername,
        )
        SignupField(
            value = model.password,
            onValueChange = model.onPasswordChanged,
            label = "Password",
            leadingIcon = Icons.Rounded.Lock,
            error = error?.passwordError?.message,
            readOnly = model.isInputLocked,
            autofill = ContentType.NewPassword,
            keyboardType = KeyboardType.Password,
            visualTransformation = PasswordVisualTransformation(),
        )
        SignupField(
            value = model.inviteCode,
            onValueChange = model.onInviteCodeChanged,
            label = "Invite code",
            leadingIcon = Icons.Rounded.Key,
            error = generalError.takeIf { error?.reason == CreateUserResponse.ErrorReason.SignupDisabled },
            readOnly = model.isInputLocked || model.isInviteCodeLocked,
            hint = "Leave blank for the first account on a new server. That account becomes the administrator."
                .takeUnless { model.isInviteCodeLocked },
            imeAction = ImeAction.Done,
            onDone = {
                focusManager.clearFocus(force = true)
                model.onSubmitSignup()
            },
        )
        if (error?.reason != CreateUserResponse.ErrorReason.SignupDisabled) {
            FieldError(generalError)
        }
        FieldError(model.oidcError?.message)

        PrimaryButton(
            text = "Create account",
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            enabled = model.isServerUrlValid,
            isLoading = model.state == SignupScreenModel.State.AUTHENTICATING,
            onClick = model.onSubmitSignup,
        )
        AuthFooter(
            text = "Already have an account?",
            action = "Sign in",
            enabled = !model.isInputLocked,
            onClick = onSigninClick,
        )
    }
}

@Composable
private fun ColumnScope.SignupField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    leadingIcon: ImageVector,
    error: String?,
    readOnly: Boolean,
    hint: String? = null,
    showSuccess: Boolean = false,
    autofill: ContentType? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    onDone: () -> Unit = {},
    visualTransformation: VisualTransformation = VisualTransformation.None,
    isFirst: Boolean = false,
    replacements: Int = 0,
) {
    // The model can be behind what is typed.
    var fieldValue by remember(replacements) { mutableStateOf(TextFieldValue(value)) }
    val focusManager = LocalFocusManager.current
    OutlineTextField(
        textFieldValue = fieldValue,
        onValueChange = {
            fieldValue = it
            onValueChange(it.text)
        },
        leadingIcon = leadingIcon,
        label = label,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = keyboardType,
            imeAction = imeAction,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        visualTransformation = visualTransformation,
        showSuccess = showSuccess,
        isError = error != null,
        readOnly = readOnly,
        isFirst = isFirst,
        modifier = if (autofill == null) {
            Modifier
        } else {
            Modifier.semantics {
                contentType = autofill
                onFillData {
                    val text = it.textValue?.toString().orEmpty()
                    focusManager.clearFocus(force = true)
                    fieldValue = TextFieldValue(text)
                    onValueChange(text)
                    true
                }
            }
        },
    )
    if (error == null && hint != null) {
        Text(
            text = hint,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.Start).padding(top = 4.dp),
        )
    }
    FieldError(error)
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun ColumnScope.FieldError(message: String?) {
    if (message == null) return
    Text(
        text = message,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier
            .align(Alignment.Start)
            .padding(top = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}
