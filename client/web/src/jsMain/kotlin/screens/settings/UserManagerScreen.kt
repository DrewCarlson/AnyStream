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
package anystream.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import anystream.models.AuthSource
import anystream.models.InviteCode
import anystream.models.PASSWORD_LENGTH_MAX
import anystream.models.PASSWORD_LENGTH_MIN
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.ChangeUserError
import anystream.models.api.ManagedUser
import anystream.screens.settings.sections.PasswordField
import anystream.screens.settings.sections.SettingsButton
import anystream.util.relativeTimeAgo
import io.ktor.http.HttpStatusCode
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.AutoComplete
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.readOnly
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import kotlin.time.Clock

/** Users and invites, for administrators. */
@Composable
fun UserManagerScreen(currentUser: UserId) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var users by remember { mutableStateOf<List<ManagedUser>?>(null) }
    var invites by remember { mutableStateOf(emptyList<InviteCode>()) }
    var hasFailed by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }

    suspend fun load() {
        try {
            invites = client.user.getInvites()
            users = client.user.getManagedUsers()
            hasFailed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            hasFailed = true
        }
    }

    /** Shows what the server has afterwards, also when it refused. The result is whether it was changed. */
    fun change(
        done: String,
        request: suspend () -> ChangeUserError?,
    ): Deferred<Boolean>? {
        if (isBusy) return null
        isBusy = true
        return scope.async {
            val isChanged = try {
                val refused = request()
                if (refused == null) toaster.show(done, ToastLevel.Success) else toaster.show(refused.reason.message, ToastLevel.Error)
                refused == null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val isLastAdmin = (e as? AnyStreamClientException)?.response?.status == HttpStatusCode.Conflict
                toaster.show(
                    if (isLastAdmin) ChangeUserError.Reason.LAST_ADMIN.message else "The change could not be saved",
                    ToastLevel.Error,
                )
                false
            } finally {
                isBusy = false
            }
            load()
            isChanged
        }
    }

    LaunchedEffect(Unit) { load() }

    if (hasFailed) {
        P({ attr("role", "alert") }) { Text("The users could not be loaded.") }
        SettingsButton("Retry") { scope.launch { load() } }
    }
    val loaded = users ?: return
    loaded.forEach { user ->
        key(user.user.id) {
            UserRow(
                user = user,
                isCurrent = user.user.id == currentUser,
                isBusy = isBusy,
                onChangePermissions = {
                    change("${user.user.displayName} has new permissions") { client.user.changePermissions(user.user.id, it) }
                },
                onChangeDisabled = {
                    change("${user.user.displayName} was ${if (it) "disabled" else "enabled"}") {
                        client.user.changeDisabled(user.user.id, it)
                    }
                },
                onResetPassword = {
                    change("${user.user.displayName} has a new password") { client.user.resetPassword(user.user.id, it) }
                },
                onDelete = {
                    change("${user.user.displayName} was deleted") {
                        client.user.deleteUser(user.user.id.value)
                        null
                    }
                },
            )
        }
    }

    SettingsSubheading("Invites")
    InviteForm(isBusy) { permissions ->
        change("The invite was created") {
            client.user.createInvite(permissions)
            null
        }
    }
    invites.forEach { invite ->
        key(invite.secret) {
            InviteRow(
                invite = invite,
                creator = loaded.firstOrNull { it.user.id == invite.createdByUserId }?.user?.displayName,
                isBusy = isBusy,
                onDelete = {
                    change("The invite was deleted") {
                        client.user.deleteInvite(invite.secret)
                        null
                    }
                },
            )
        }
    }
}

@Composable
private fun UserRow(
    user: ManagedUser,
    isCurrent: Boolean,
    isBusy: Boolean,
    onChangePermissions: (Set<Permission>) -> Unit,
    onChangeDisabled: (Boolean) -> Unit,
    onResetPassword: (String) -> Deferred<Boolean>?,
    onDelete: () -> Unit,
) {
    val name = user.user.displayName
    val isProviderDeciding = user.authSource == AuthSource.BOTH && !user.arePermissionsManaged
    TagElement<HTMLElement>("details", { classes("border-bottom", "py-3") }) {
        TagElement<HTMLElement>("summary", { style { property("overflow-wrap", "anywhere") } }) {
            Text(name)
            if (isCurrent) Text(" (you)")
            if (user.isDisabled) Span({ classes("badge", "text-bg-danger", "ms-2") }) { Text("Disabled") }
            Div({ classes("text-secondary", "small", "ps-3") }) {
                val lastLogin = user.lastLoginAt?.let { "last login ${relativeTimeAgo(it.toEpochMilliseconds())}" }
                val permissions =
                    user.permissions.labels() + if (isProviderDeciding) " with password, or as in the identity provider" else ""
                Text(listOfNotNull("@${user.user.username}", permissions, lastLogin).joinToString(" · "))
            }
        }
        Div({ classes("ps-3", "pt-3") }) {
            if (isCurrent) {
                P { Text("Another administrator can change your permissions or disable your account.") }
                return@Div
            }
            if (user.authSource == AuthSource.OIDC) {
                P { Text("This user signs in with your identity provider, which decides about the permissions and the password.") }
            } else {
                // Start with what the server has after each change.
                key(user.permissions, user.arePermissionsManaged) {
                    var permissions by remember { mutableStateOf(user.permissions) }
                    PermissionChoice("Permissions of $name", permissions) { permissions = it }
                    if (isProviderDeciding) {
                        P {
                            Text(
                                "These are for signing in with the password. With the identity provider, the groups there decide. " +
                                    "Save the permissions to use them for both.",
                            )
                        }
                    }
                    SettingsButton(
                        text = "Save permissions",
                        isEnabled = !isBusy && permissions.isNotEmpty() && (isProviderDeciding || permissions != user.permissions),
                    ) { onChangePermissions(permissions) }
                }
                PasswordReset(name, isBusy, onResetPassword)
            }
            Div({
                classes("d-flex", "flex-wrap", "mt-3")
                style { gap(10.px) }
            }) {
                SettingsButton(
                    text = if (user.isDisabled) "Enable" else "Disable",
                    label = "${if (user.isDisabled) "Enable" else "Disable"} $name",
                    isEnabled = !isBusy,
                ) { onChangeDisabled(!user.isDisabled) }
                SettingsButton("Delete", "Delete $name", isEnabled = !isBusy, isDangerous = true) {
                    if (window.confirm("Delete $name and everything they have watched? This can't be undone.")) onDelete()
                }
            }
            Small({ classes("text-secondary") }) {
                Text("A change signs $name out everywhere. Disabled users keep their history, but can't sign in.")
            }
        }
    }
}

@Composable
private fun PasswordReset(
    name: String,
    isBusy: Boolean,
    onResetPassword: (String) -> Deferred<Boolean>?,
) {
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    Div({
        classes("mt-3")
        style { maxWidth(420.px) }
    }) {
        // Visible, as the administrator has to tell it to the user.
        PasswordField("New password for $name", password, AutoComplete.off, isVisible = true) { password = it }
        SettingsButton("Set password", isEnabled = !isBusy && password.length in PASSWORD_LENGTH_MIN..PASSWORD_LENGTH_MAX) {
            scope.launch {
                if (onResetPassword(password)?.await() == true) password = ""
            }
        }
    }
}

@Composable
private fun InviteForm(
    isBusy: Boolean,
    onCreate: (Set<Permission>) -> Unit,
) {
    var permissions by remember { mutableStateOf<Set<Permission>>(setOf(Permission.ViewCollection)) }
    PermissionChoice("Permissions of the invited user", permissions) { permissions = it }
    SettingsButton("Create invite", isEnabled = !isBusy && permissions.isNotEmpty()) { onCreate(permissions) }
}

@Composable
private fun InviteRow(
    invite: InviteCode,
    creator: String?,
    isBusy: Boolean,
    onDelete: () -> Unit,
) {
    val url = "${window.location.origin}/signup?inviteCode=${invite.secret}"
    val expiry = invite.expiresAt?.let { expiresAt ->
        val hours = (expiresAt - Clock.System.now()).inWholeHours
        when {
            expiresAt <= Clock.System.now() -> "expired"
            hours < 48 -> "expires in ${hours + 1} hours"
            else -> "expires in ${hours / 24} days"
        }
    } ?: "doesn't expire"
    val toaster = LocalToaster.current
    var field by remember { mutableStateOf<HTMLInputElement?>(null) }
    Div({ classes("border-bottom", "py-3") }) {
        Div({
            classes("d-flex", "flex-wrap", "align-items-center")
            style { gap(10.px) }
        }) {
            Input(InputType.Text) {
                value(url)
                readOnly()
                classes("form-control", "w-auto", "flex-grow-1")
                attr("aria-label", "Link of the invite")
                ref {
                    field = it
                    onDispose { field = null }
                }
            }
            // Servers without HTTPS don't get the newer clipboard API.
            SettingsButton("Copy link") {
                field?.select()
                if (document.execCommand("copy")) toaster.show("The link was copied", ToastLevel.Success)
            }
            SettingsButton("Delete", "Delete the invite", isEnabled = !isBusy, isDangerous = true, onClick = onDelete)
        }
        Small({ classes("text-secondary") }) {
            Text(listOf(invite.permissions.labels(), "by ${creator ?: "a deleted user"}", expiry).joinToString(" · "))
        }
    }
}

@Composable
private fun PermissionChoice(
    title: String,
    selected: Set<Permission>,
    onChange: (Set<Permission>) -> Unit,
) {
    Fieldset({ classes("mb-2") }) {
        Legend({ classes("fs-6") }) { Text(title) }
        Permission.all.forEach { permission ->
            Label(attrs = { classes("form-check") }) {
                CheckboxInput(checked = permission in selected) {
                    classes("form-check-input")
                    // Administrators may do everything.
                    if (permission != Permission.Global && Permission.Global in selected) disabled()
                    onChange { onChange(if (it.value) selected + permission else selected - permission) }
                }
                Text(permission.label)
            }
        }
    }
}

private fun Set<Permission>.labels(): String =
    when {
        Permission.Global in this -> Permission.Global.label
        isEmpty() -> "No permissions"
        else -> Permission.all.filter(::contains).joinToString { it.label }
    }

private val Permission.label: String
    get() = when (this) {
        Permission.Global -> "Administrator"
        Permission.ViewCollection -> "Watch"
        Permission.ManageCollection -> "Manage libraries"
        Permission.ManageTorrents -> "Manage downloads"
        Permission.ConfigureSystem -> "Configure the server"
    }

private val ChangeUserError.Reason.message: String
    get() = when (this) {
        ChangeUserError.Reason.LAST_ADMIN -> "The last administrator who can sign in must stay one"
        ChangeUserError.Reason.OWN_ACCOUNT -> "Another administrator has to change your account"
        ChangeUserError.Reason.MANAGED_BY_PROVIDER -> "The identity provider decides about this user"
    }
