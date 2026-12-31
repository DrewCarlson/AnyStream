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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onFillData
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import anystream.models.api.CreateSessionResponse
import anystream.models.api.OidcLoginError
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.login.message
import anystream.ui.components.PrimaryButton
import anystream.ui.components.QrCodeImage
import anystream.ui.components.SecretTextField
import anystream.ui.components.TextFieldKeys
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.logo_login
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.BackHandler
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.TV_SIDE_MARGIN
import anystream.ui.util.WindowSize
import anystream.ui.util.isShortWindow
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsVertically
import anystream.ui.util.takesFocus
import anystream.ui.util.windowSize
import org.jetbrains.compose.resources.painterResource

@Composable
internal fun LoginScreen(
    model: LoginScreenModel,
    onSignupClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val isTelevision = LocalKeyFocus.current.isTelevision
    val isShort = isShortWindow
    val codeSize = if (isShort) 220.dp else 300.dp
    val hasRoomForBoth = isTelevision || windowSize >= WindowSize.EXPANDED
    var isCodeChosen by remember { mutableStateOf(false) }
    // It belongs to the password.
    var errorOfForm by remember { mutableStateOf<CreateSessionResponse.Error?>(null) }
    val hasCode = model.isServerUrlValid || model.nearbyCode != null || model.joiningServer != null
    val showsOnlyCode = isCodeChosen && hasCode && !hasRoomForBoth
    LaunchedEffect(hasCode) {
        // The code must not replace the form while another address is typed.
        if (!hasCode) isCodeChosen = false
    }
    BackHandler(enabled = showsOnlyCode) { isCodeChosen = false }
    Row(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures {
                    focusManager.clearFocus(force = true)
                }
            }.padding(
                horizontal = if (isTelevision) TV_SIDE_MARGIN else Space.l,
                vertical = if (isTelevision) TV_MARGIN else 0.dp,
            ),
        horizontalArrangement = Arrangement.spacedBy(Space.xxl),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showsOnlyCode || (model.supportsPairing && hasRoomForBoth)) {
            PairingPanel(model, codeSize, modifier = Modifier.weight(1f)) {
                if (model.joiningServer != null) {
                    TextButton(onClick = model.onCancelJoining, modifier = Modifier.keepsFocus(isFirst = true)) { Text("Cancel") }
                } else if (showsOnlyCode) {
                    ErrorText(model.loginError?.takeIf { it !== errorOfForm }?.message, Alignment.CenterHorizontally)
                    TextButton(onClick = { isCodeChosen = false }, modifier = Modifier.keepsFocus(isFirst = true)) {
                        Text("Back to sign in")
                    }
                }
            }
        }
        if (!showsOnlyCode) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .scrollsVertically()
                    .padding(vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (!isShort) {
                    Image(
                        painter = painterResource(Res.drawable.logo_login),
                        contentDescription = null,
                        modifier = Modifier.size(96.dp),
                    )
                }
                Text(
                    text = "Sign in to AnyStream",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(top = Space.m, bottom = Space.l).semantics { heading() },
                    textAlign = TextAlign.Center,
                )
                FormBody(
                    model = model,
                    onSignupClick = onSignupClick,
                    onCodeClick = {
                        isCodeChosen = true
                        errorOfForm = model.loginError
                        // It was loaded with the form.
                        if (model.pairingExpired || model.pairingDeclined || model.pairingFailed) model.onRestartPairing()
                    }.takeIf { model.supportsPairing && !hasRoomForBoth && hasCode },
                )
            }
        }
    }
}

/** Longer fields aren't easier to fill. */
internal fun Modifier.formWidth(): Modifier = widthIn(max = 480.dp).fillMaxWidth()

private const val CAMERA_STEPS =
    "Scan the code with the camera of a phone, or in the AnyStream app: go to Settings > Account and choose Pair a device."
private const val SCAN_STEPS = "Open AnyStream on a phone where you're signed in, then go to Settings > Account and choose Pair a device"

/** A code for another device that is already signed in. */
@Composable
private fun PairingPanel(
    model: LoginScreenModel,
    codeSize: Dp,
    modifier: Modifier = Modifier,
    footer: @Composable ColumnScope.() -> Unit,
) {
    val pairingCode = model.shownCode
    val joiningServer = model.joiningServer
    // Without a network, there is only a code once the server is known.
    val needsServer = pairingCode == null && joiningServer == null && (model.serverUrl.isBlank() || model.serverUrlError != null)
    val canRestart = model.isServerUrlValid && !model.isInputLocked
    val hasFailed = model.pairingFailed && canRestart
    val hasExpired = model.pairingExpired && canRestart
    val isDeclined = model.pairingDeclined && canRestart
    // The button stays while another code is loaded, as it has the focus.
    var isRestarting by remember(pairingCode, canRestart) { mutableStateOf(false) }
    // Smaller in narrow windows.
    val codeModifier = Modifier.widthIn(max = codeSize).aspectRatio(1f)
    Column(
        modifier = modifier.scrollsVertically().padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (pairingCode != null && !model.isInputLocked) {
            QrCodeImage(
                content = pairingCode,
                contentDescription = "QR code to sign in with another device",
                modifier = codeModifier
                    .background(Color.White, Corners.large)
                    .padding(20.dp),
                hasEmblem = true,
            )
        } else {
            Box(
                modifier = codeModifier
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                        shape = Corners.large,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    joiningServer != null -> CircularProgressIndicator(Modifier.semantics { contentDescription = "Signing in" })

                    needsServer -> Icon(
                        imageVector = Icons.Rounded.QrCodeScanner,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(64.dp),
                    )

                    hasExpired || isDeclined || hasFailed || isRestarting -> PrimaryButton(
                        text = if (hasExpired || isDeclined) "New code" else "Try again",
                        onClick = {
                            isRestarting = true
                            model.onRestartPairing()
                        },
                        modifier = Modifier.keepsFocus(),
                        isLoading = !hasExpired && !isDeclined && !hasFailed,
                    )

                    else -> CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading the code" })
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
                    model.isScanned -> "Confirm on your phone"
                    joiningServer != null -> "Signing in"
                    isDeclined -> "Sign-in was declined"
                    hasExpired -> "This code has expired"
                    hasFailed -> "Couldn't get a code"
                    else -> "Scan to sign in"
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = when {
                    joiningServer != null -> "Connecting to $joiningServer"
                    model.isScanned -> "This device is signed in once you confirm it."
                    isDeclined -> "Get a new code to try again."
                    needsServer -> "Enter your server address to get a code."
                    hasExpired -> "Codes only work for a short time."
                    hasFailed -> "Check your connection to the server."
                    model.isCodeForCameras -> CAMERA_STEPS
                    model.isServerUrlValid -> "$SCAN_STEPS."
                    else -> "$SCAN_STEPS. Your phone has to be on the same network."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        footer()
    }
}

/** @param onCodeClick shows a code instead of the form, null when that isn't possible. */
@Composable
private fun FormBody(
    model: LoginScreenModel,
    onSignupClick: () -> Unit,
    onCodeClick: (() -> Unit)?,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.formWidth(),
    ) {
        if (model.needsCode) {
            CodeForm(model)
            return@Column
        }

        // The model can be behind what is typed, so only a link or a chosen server replaces it.
        var serverUrlValue by remember(model.linkedServer, model.nearbyServers.replacements) {
            mutableStateOf(TextFieldValue(model.serverUrl))
        }

        OutlineTextField(
            textFieldValue = serverUrlValue,
            onValueChange = {
                serverUrlValue = it
                model.onServerUrlChanged(serverUrlValue.text)
            },
            leadingIcon = Icons.Rounded.Dns,
            label = "Server address",
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            ),
            showSuccess = model.isServerUrlValid,
            isError = model.serverUrlError != null,
            readOnly = model.isInputLocked,
            isFirst = true,
        )
        ErrorText(model.serverUrlError)
        NearbyServerList(
            nearbyServers = model.nearbyServers,
            isEnabled = !model.isInputLocked,
            modifier = Modifier.padding(top = 16.dp),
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
                onOidcLogin = { if (!model.isInputLocked) onOidcLogin() },
            )
        }
        ErrorText(
            message = model.oidcError?.message,
            color = if (model.oidcError == OidcLoginError.CANCELLED) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.error
            },
        )

        if (onCodeClick != null) {
            TextButton(
                onClick = onCodeClick,
                enabled = !model.isInputLocked,
                modifier = Modifier.padding(top = 16.dp).keepsFocus(),
            ) {
                Text("Sign in with a QR code")
            }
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
            text = "Continue with $oidcProviderName",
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
        leadingIcon = Icons.Rounded.Person,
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
        leadingIcon = Icons.Rounded.Lock,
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
        obfuscation = TextObfuscationMode.Hidden,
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
        text = "Sign in",
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).keepsFocus(),
        isLoading = model.state.isAuthenticating,
        onClick = model.onSubmitLogin,
    )
}

/** After the right password of a user with two-step login. */
@Composable
private fun ColumnScope.CodeForm(model: LoginScreenModel) {
    var codeValue by remember { mutableStateOf(TextFieldValue(model.code)) }
    val focusManager = LocalFocusManager.current
    Text(
        text = "Enter the code from your authenticator app, or one of your recovery codes.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 24.dp).semantics { liveRegion = LiveRegionMode.Polite },
        textAlign = TextAlign.Center,
    )
    OutlineTextField(
        textFieldValue = codeValue,
        onValueChange = {
            codeValue = it
            model.onCodeChanged(it.text)
        },
        leadingIcon = Icons.Rounded.Password,
        label = "Code",
        // Recovery codes have letters, too.
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(
            onDone = {
                focusManager.clearFocus(force = true)
                model.onSubmitLogin()
            },
        ),
        isError = model.loginError?.codeError != null,
        readOnly = model.isInputLocked,
        modifier = Modifier.takesFocus(),
    )
    ErrorText(model.loginError?.message)

    Spacer(Modifier.height(24.dp))
    PrimaryButton(
        text = "Sign in",
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).keepsFocus(),
        isLoading = model.state.isAuthenticating,
        onClick = model.onSubmitLogin,
    )
    TextButton(
        onClick = model.onCancelCode,
        enabled = !model.isInputLocked,
        modifier = Modifier.padding(top = 16.dp).keepsFocus(),
    ) { Text("Back") }
}

@Composable
private fun ColumnScope.ErrorText(
    message: String?,
    alignment: Alignment.Horizontal = Alignment.Start,
    color: Color = MaterialTheme.colorScheme.error,
) {
    AnimatedVisibility(
        visible = message != null,
        modifier = Modifier.align(alignment),
    ) {
        Text(
            text = message.orEmpty(),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier
                .padding(top = 4.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            color = color,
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
            color = colors.onSurfaceVariant,
        )
        TextButton(onClick = onClick, enabled = enabled) {
            Text(
                text = action,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            )
        }
    }
}

/**
 * @param obfuscation how a password is shown, null for other text. Passwords ignore the selection of [textFieldValue].
 * @param accepts whether the text can be changed to this one.
 */
@Composable
internal fun OutlineTextField(
    textFieldValue: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    leadingIcon: ImageVector?,
    label: String,
    isError: Boolean,
    readOnly: Boolean,
    keyboardOptions: KeyboardOptions,
    modifier: Modifier = Modifier,
    obfuscation: TextObfuscationMode? = null,
    accepts: (String) -> Boolean = { true },
    keyboardActions: KeyboardActions = KeyboardActions(),
    showSuccess: Boolean = false,
    isFirst: Boolean = false,
) {
    // A label stays readable for screen readers once the field has text, a placeholder does not.
    val labelText = @Composable { Text(text = label, fontWeight = FontWeight.SemiBold) }
    val startIcon = leadingIcon?.let { icon -> @Composable { Icon(icon, contentDescription = null) } }
    val endIcon = if (showSuccess) {
        @Composable { Icon(Icons.Rounded.CheckCircle, contentDescription = null) }
    } else {
        null
    }
    val textStyle = MaterialTheme.typography.bodyMedium.copy(
        letterSpacing = 0.2.sp,
        fontWeight = FontWeight.SemiBold,
    )
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = MaterialTheme.colorScheme.onBackground,
        unfocusedBorderColor = Color.Transparent,
        errorContainerColor = colors.primary.copy(alpha = 0.08f),
        unfocusedContainerColor = colors.surfaceContainerHighest,
        focusedLeadingIconColor = colors.onSurfaceVariant,
        unfocusedLeadingIconColor = colors.onSurfaceVariant,
        focusedLabelColor = colors.onSurfaceVariant,
        unfocusedLabelColor = colors.onSurfaceVariant,
        focusedTextColor = MaterialTheme.colorScheme.onBackground,
        unfocusedTextColor = MaterialTheme.colorScheme.onBackground,
        errorLeadingIconColor = MaterialTheme.colorScheme.error,
    )
    TextFieldKeys { keys, isReadOnly ->
        val fieldModifier = Modifier
            .fillMaxWidth()
            .then(if (showSuccess) Modifier.semantics { stateDescription = "Found" } else Modifier)
            .then(modifier)
            .keepsFocus(isFirst)
            .then(keys)
        if (obfuscation == null) {
            OutlinedTextField(
                value = textFieldValue,
                onValueChange = { if (accepts(it.text)) onValueChange(it) },
                modifier = fieldModifier,
                readOnly = readOnly || isReadOnly,
                textStyle = textStyle,
                label = labelText,
                leadingIcon = startIcon,
                trailingIcon = endIcon,
                isError = isError,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                singleLine = true,
                shape = Corners.medium,
                colors = fieldColors,
            )
        } else {
            SecretTextField(
                value = textFieldValue.text,
                onValueChange = { onValueChange(TextFieldValue(it, TextRange(it.length))) },
                label = labelText,
                isError = isError,
                readOnly = readOnly || isReadOnly,
                obfuscation = obfuscation,
                accepts = accepts,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                textStyle = textStyle,
                shape = Corners.medium,
                colors = fieldColors,
                modifier = fieldModifier,
                leadingIcon = startIcon,
                trailingIcon = endIcon,
            )
        }
    }
}
