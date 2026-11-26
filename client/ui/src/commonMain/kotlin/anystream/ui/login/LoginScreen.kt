/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onFillData
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.login.message
import anystream.ui.components.PrimaryButton
import anystream.ui.components.QrCodeImage
import anystream.ui.components.TextFieldKeys
import anystream.ui.generated.resources.*
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.ic_curved_scan
import anystream.ui.generated.resources.ic_discovery
import anystream.ui.generated.resources.ic_message
import anystream.ui.generated.resources.logo_login
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.TV_SIDE_MARGIN
import anystream.ui.util.keepsFocus
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource

@Composable
internal fun LoginScreen(
    model: LoginScreenModel,
    onSignupClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val isTelevision = LocalKeyFocus.current.isTelevision
    // Not the space of this screen, which the keyboard makes smaller.
    val window = LocalWindowInfo.current.containerDpSize
    val isTall = window.height >= 600.dp
    Row(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures {
                    focusManager.clearFocus(force = true)
                }
            }.padding(
                horizontal = if (isTelevision) TV_SIDE_MARGIN else 24.dp,
                vertical = if (isTelevision) TV_MARGIN else 0.dp,
            ),
        horizontalArrangement = Arrangement.spacedBy(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (model.supportsPairing && window.width >= 840.dp && window.height >= 480.dp) {
            PairingPanel(model, codeSize = if (isTall) 300.dp else 220.dp, modifier = Modifier.weight(1f))
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (isTall) {
                Image(
                    painter = painterResource(Res.drawable.logo_login),
                    contentDescription = null,
                    modifier = Modifier.size(120.dp),
                )
            }
            Text(
                text = "Login to Your Account",
                style = MaterialTheme.typography.run { if (isTall) displaySmall else headlineMedium },
                modifier = Modifier.padding(vertical = 16.dp),
                textAlign = TextAlign.Center,
            )
            FormBody(model, onSignupClick)
        }
    }
}

/** A code for another device that is already signed in. */
@Composable
private fun PairingPanel(
    model: LoginScreenModel,
    codeSize: Dp,
    modifier: Modifier = Modifier,
) {
    val pairingCode = model.pairingCode
    // There is only a code once the server is known.
    val needsServer = model.serverUrl.isBlank() || model.isServerUrlInvalid
    val canRestart = model.isServerUrlValid && !model.isInputLocked
    val hasFailed = model.pairingFailed && canRestart
    val hasExpired = model.pairingExpired && canRestart
    // The button stays while another code is loaded, as it has the focus.
    var isRestarting by remember(pairingCode, canRestart) { mutableStateOf(false) }
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (pairingCode != null && !model.isInputLocked) {
            QrCodeImage(
                content = pairingCode,
                modifier = Modifier
                    .size(codeSize)
                    .background(Color.White, RoundedCornerShape(16.dp))
                    .padding(12.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(codeSize)
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                        shape = RoundedCornerShape(16.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    needsServer -> Icon(
                        painter = painterResource(Res.drawable.ic_curved_scan),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(64.dp),
                    )

                    hasExpired || hasFailed || isRestarting -> PrimaryButton(
                        text = if (hasExpired) "New code" else "Try again",
                        onClick = {
                            isRestarting = true
                            model.onRestartPairing()
                        },
                        modifier = Modifier.keepsFocus(),
                        isLoading = !hasExpired && !hasFailed,
                    )

                    else -> CircularProgressIndicator()
                }
            }
        }
        Column(
            modifier = Modifier.widthIn(max = 320.dp).semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = when {
                    hasExpired -> "The code has expired"
                    hasFailed -> "No code could be loaded"
                    else -> "Scan to sign in"
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = when {
                    needsServer -> "Enter the address of your server to get a code."
                    hasExpired -> "Codes are only valid for a short time."
                    hasFailed -> "Check the connection to the server."
                    else -> "Open AnyStream on a phone where you are signed in and choose Profile, then Pair Device."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
internal fun FormBody(
    model: LoginScreenModel,
    onSignupClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxSize(),
    ) {
        // The model can be behind what is typed, so only a link replaces it.
        var serverUrlValue by remember(model.linkedServer) { mutableStateOf(TextFieldValue(model.serverUrl)) }

        OutlineTextField(
            textFieldValue = serverUrlValue,
            onValueChange = {
                serverUrlValue = it
                model.onServerUrlChanged(serverUrlValue.text)
            },
            leadingIcon = Res.drawable.ic_discovery,
            label = "Server URL",
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            ),
            showSuccess = model.isServerUrlValid,
            isError = model.isServerUrlInvalid,
            readOnly = model.isInputLocked,
            isFirst = true,
        )

        Spacer(Modifier.height(24.dp))

        if (model.hasInternalAuth) {
            InternalAuthForm(model)
        } else {
            // The server can also refuse a scanned code.
            ErrorText(model.loginError?.message)
        }

        val oidcProviderName = model.oidcProviderName
        val onOidcLogin = model.onOidcLogin
        if (oidcProviderName != null && onOidcLogin != null) {
            OidcAuthForm(
                oidcProviderName = oidcProviderName,
                onOidcLogin = onOidcLogin,
            )
        }

        AuthFooter(
            text = "New here?",
            action = "Create an account",
            enabled = !model.isInputLocked,
            onClick = onSignupClick,
        )
    }
}

@Composable
private fun ColumnScope.OidcAuthForm(
    oidcProviderName: String,
    onOidcLogin: () -> Unit,
) {
    Spacer(Modifier.height(16.dp))
    HorizontalDivider(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        color = MaterialTheme.colorScheme.outlineVariant,
    )
    Spacer(Modifier.height(8.dp))
    OutlinedButton(
        onClick = onOidcLogin,
        shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 18.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = "Login with $oidcProviderName",
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
            letterSpacing = 0.2.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ColumnScope.InternalAuthForm(model: LoginScreenModel) {
    var usernameValue by remember { mutableStateOf(TextFieldValue(model.username)) }
    var passwordValue by remember { mutableStateOf(TextFieldValue(model.password)) }
    val focusManager = LocalFocusManager.current
    // The server doesn't tell which one it is.
    val isWrong = model.loginError?.run { usernameError != null || passwordError != null } == true
    OutlineTextField(
        textFieldValue = usernameValue,
        onValueChange = {
            usernameValue = it
            model.onUsernameChanged(usernameValue.text)
        },
        leadingIcon = Res.drawable.ic_message,
        label = "Username",
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Next,
        ),
        isError = isWrong,
        readOnly = model.isInputLocked,
        modifier = Modifier
            .semantics {
                contentType = ContentType.Username
                contentDataType = ContentDataType.Text
                onFillData {
                    val value = it.textValue?.toString().orEmpty()
                    focusManager.clearFocus(force = true)
                    usernameValue = TextFieldValue(value)
                    model.onUsernameChanged(value)
                    true
                }
            },
    )
    Spacer(Modifier.height(24.dp))

    OutlineTextField(
        textFieldValue = passwordValue,
        onValueChange = {
            passwordValue = it
            model.onPasswordChanged(passwordValue.text)
        },
        leadingIcon = Res.drawable.ic_lock,
        label = "Password",
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(
            onDone = {
                focusManager.clearFocus(force = true)
                model.onSubmitLogin()
            },
        ),
        visualTransformation = PasswordVisualTransformation(),
        isError = isWrong,
        readOnly = model.isInputLocked,
        modifier = Modifier
            .semantics {
                contentType = ContentType.Password
                contentDataType = ContentDataType.Text
                onFillData {
                    val value = it.textValue?.toString().orEmpty()
                    focusManager.clearFocus(force = true)
                    passwordValue = TextFieldValue(value)
                    model.onPasswordChanged(value)
                    true
                }
            },
    )
    ErrorText(model.loginError?.message)

    Spacer(Modifier.height(24.dp))
    PrimaryButton(
        text = "Sign In",
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).keepsFocus(),
        isLoading = model.state.isAuthenticating,
        onClick = model.onSubmitLogin,
    )
}

@Composable
private fun ColumnScope.ErrorText(message: String?) {
    AnimatedVisibility(
        visible = message != null,
        modifier = Modifier.align(Alignment.Start),
    ) {
        Text(
            text = message.orEmpty(),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier
                .padding(top = 4.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/** Leads to the other auth screen. */
@Composable
internal fun AuthFooter(
    text: String,
    action: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.padding(top = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFF9E9E9E),
        )
        TextButton(onClick = onClick, enabled = enabled) {
            Text(
                text = action,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            )
        }
    }
}

@Composable
internal fun OutlineTextField(
    textFieldValue: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    leadingIcon: DrawableResource?,
    label: String,
    isError: Boolean,
    readOnly: Boolean,
    keyboardOptions: KeyboardOptions,
    modifier: Modifier = Modifier,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardActions: KeyboardActions = KeyboardActions(),
    showSuccess: Boolean = false,
    isFirst: Boolean = false,
) {
    TextFieldKeys { keys, isReadOnly ->
        OutlinedTextField(
            value = textFieldValue,
            // A label stays readable for screen readers once the field has text, a placeholder does not.
            label = {
                Text(
                    text = label,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            onValueChange = onValueChange,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                letterSpacing = 0.2.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            readOnly = readOnly || isReadOnly,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            leadingIcon = {
                leadingIcon?.let {
                    Icon(painterResource(it), contentDescription = null)
                }
            },
            visualTransformation = visualTransformation,
            modifier = Modifier
                .fillMaxWidth()
                .then(modifier)
                .keepsFocus(isFirst)
                .then(keys),
            shape = RoundedCornerShape(12.dp),
            singleLine = true,
            isError = isError,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = if (showSuccess && !LocalKeyFocus.current.isShown) {
                    Color.Green
                } else {
                    MaterialTheme.colorScheme.onBackground
                },
                unfocusedBorderColor = if (showSuccess) {
                    Color.Green
                } else {
                    Color.Transparent
                },
                errorContainerColor = Color(0x14E21221),
                unfocusedContainerColor = Color(0xFF1F222A),
                focusedLabelColor = Color(0xFF9E9E9E),
                unfocusedLabelColor = Color(0xFF9E9E9E),
                focusedTextColor = MaterialTheme.colorScheme.onBackground,
                unfocusedTextColor = MaterialTheme.colorScheme.onBackground,
                errorLeadingIconColor = MaterialTheme.colorScheme.error,
            ),
        )
    }
}
