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
import anystream.components.Avatar
import anystream.components.Dialog
import anystream.components.ErrorBar
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.models.AuthSource
import anystream.models.ContentAccess
import anystream.models.InviteCode
import anystream.models.Library
import anystream.models.PASSWORD_LENGTH_MAX
import anystream.models.PASSWORD_LENGTH_MIN
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.models.api.ChangeUserError
import anystream.models.api.ManagedUser
import anystream.models.bitrateLabel
import anystream.models.canSeeEverything
import anystream.screens.settings.sections.LoadingText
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
import org.jetbrains.compose.web.attributes.selected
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
    var libraries by remember { mutableStateOf(emptyList<Library>()) }
    var hasFailed by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }
    var isInviting by remember { mutableStateOf(false) }

    suspend fun load() {
        try {
            libraries = client.library.getLibraries()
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

    SettingsSection(
        title = "Users",
        subtitle = "Everybody who can use this server, and what they can see and do.",
        actions = { if (users != null) SettingsButton("Invite someone") { isInviting = true } },
    ) {
        if (hasFailed) ErrorBar("The users could not be loaded.") { scope.launch { load() } }
        val loaded = users
        if (loaded == null) {
            if (!hasFailed) LoadingText()
            return@SettingsSection
        }
        UserList(loaded, libraries, currentUser, isBusy, ::change)
        if (invites.isNotEmpty()) {
            SettingsGroup("Open invites", hint = "The first person who uses the link creates an account with it.") {
                invites.forEach { invite ->
                    key(invite.secret) {
                        InviteRow(
                            invite = invite,
                            libraries = libraries,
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
        }
    }
    if (isInviting) {
        Dialog("Invite someone", onClose = { isInviting = false }) {
            InviteForm(libraries, isBusy) { permissions, access ->
                val creation = change("The invite was created, copy its link") {
                    client.user.createInvite(permissions, access)
                    null
                }
                scope.launch { if (creation?.await() == true) isInviting = false }
            }
        }
    }
}

@Composable
private fun UserList(
    users: List<ManagedUser>,
    libraries: List<Library>,
    currentUser: UserId,
    isBusy: Boolean,
    change: (done: String, request: suspend () -> ChangeUserError?) -> Deferred<Boolean>?,
) {
    val client = LocalAnyStreamClient.current
    users.forEach { user ->
        key(user.user.id) {
            UserRow(
                user = user,
                owner = users.firstOrNull { it.user.id == user.managedBy }?.user?.displayName,
                libraries = libraries,
                hasProfiles = users.any { it.managedBy == user.user.id },
                isCurrent = user.user.id == currentUser,
                isBusy = isBusy,
                onChangePermissions = {
                    change("${user.user.displayName} has new permissions") { client.user.changePermissions(user.user.id, it) }
                },
                onChangeAccess = {
                    change("${user.user.displayName} has new limits") {
                        client.user.changeAccess(user.user.id, it)
                        null
                    }
                },
                onChangeLimits = {
                    change("${user.user.displayName} has new limits for streaming") {
                        client.user.changeLimits(user.user.id, it)
                        null
                    }
                },
                onChangeDisabled = {
                    change("${user.user.displayName} was ${if (it) "disabled" else "enabled"}") {
                        client.user.changeDisabled(user.user.id, it)
                    }
                },
                onResetPassword = {
                    change("${user.user.displayName} has a new password") { client.user.resetPassword(user.user.id, it) }
                },
                onRemoveTwoStepLogin = {
                    change("${user.user.displayName} signs in without a code") { client.user.removeTwoStepLogin(user.user.id) }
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
}

@Composable
private fun UserRow(
    user: ManagedUser,
    /** Who manages this profile, null for users who sign in by themselves. */
    owner: String?,
    libraries: List<Library>,
    hasProfiles: Boolean,
    isCurrent: Boolean,
    isBusy: Boolean,
    onChangePermissions: (Set<Permission>) -> Unit,
    onChangeAccess: (ContentAccess) -> Unit,
    onChangeLimits: (UserStreamLimits) -> Unit,
    onChangeDisabled: (Boolean) -> Unit,
    onResetPassword: (String) -> Deferred<Boolean>?,
    onRemoveTwoStepLogin: () -> Unit,
    onDelete: () -> Unit,
) {
    val name = user.user.displayName
    val isProviderDeciding = user.authSource == AuthSource.BOTH && !user.arePermissionsManaged
    TagElement<HTMLElement>("details", { classes("as-user-row") }) {
        TagElement<HTMLElement>("summary", { classes("as-setting-row") }) {
            Avatar(name, size = 40, color = user.user.avatarColor)
            Div({ classes("as-setting-text") }) {
                Div({ classes("as-setting-label") }) {
                    Text(name)
                    if (isCurrent) Text(" (you)")
                    if (user.isDisabled) Span({ classes("badge", "text-bg-danger", "ms-2") }) { Text("Disabled") }
                }
                Div({ classes("as-setting-hint") }) {
                    val lastLogin = user.lastLoginAt?.let { "last sign-in ${relativeTimeAgo(it.toEpochMilliseconds())}" }
                    val permissions =
                        user.permissions.labels() + if (isProviderDeciding) " with password, or as in the identity provider" else ""
                    Text(
                        listOfNotNull(
                            if (owner == null) "@${user.user.username}" else "Profile of $owner",
                            permissions.takeIf { owner == null },
                            user.access.label(user.permissions, libraries),
                            user.limits.label(),
                            "two-step login".takeIf { user.hasTwoStepLogin },
                            lastLogin,
                        ).joinToString(" · "),
                    )
                }
            }
            BiIcon("bi-chevron-down")
        }
        Div({ classes("as-user-details") }) {
            if (isCurrent) {
                P { Text("Another administrator can change your permissions or disable your account.") }
                return@Div
            }
            if (owner != null) {
                P { Text("$owner manages this profile, which doesn't see more than they do and shares their limits for streaming.") }
            } else if (user.authSource == AuthSource.OIDC) {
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
            key(user.access) {
                var access by remember { mutableStateOf(user.access) }
                Div({ classes("mt-3") }) {
                    AccessChoice("What $name can see", access, user.permissions, libraries) { access = it }
                }
                SettingsButton("Save limits", isEnabled = !isBusy && access != user.access) { onChangeAccess(access) }
            }
            // Profiles have those of the user who manages them.
            if (owner == null) {
                key(user.limits) {
                    var limits by remember { mutableStateOf(user.limits) }
                    Div({ classes("mt-3") }) {
                        LimitsChoice("What $name can stream", limits) { limits = it }
                    }
                    SettingsButton("Save streaming limits", isEnabled = !isBusy && limits != user.limits) { onChangeLimits(limits) }
                }
            }
            Div({ classes("d-flex", "flex-wrap", "gap-2", "mt-3") }) {
                SettingsButton(
                    text = if (user.isDisabled) "Enable" else "Disable",
                    label = "${if (user.isDisabled) "Enable" else "Disable"} $name",
                    isEnabled = !isBusy,
                ) { onChangeDisabled(!user.isDisabled) }
                if (user.hasTwoStepLogin) {
                    SettingsButton("Remove two-step login", "Remove two-step login of $name", isEnabled = !isBusy) {
                        val question = "Let $name sign in without a code and sign them out everywhere? " +
                            "Only do this when they lost their device and their recovery codes."
                        if (window.confirm(question)) onRemoveTwoStepLogin()
                    }
                }
                SettingsButton("Delete", "Delete $name", isEnabled = !isBusy, isDangerous = true) {
                    val who = if (hasProfiles) "$name, their profiles" else name
                    if (window.confirm("Delete $who and everything they have watched? This can't be undone.")) onDelete()
                }
            }
            if (owner == null) {
                P({ classes("as-setting-hint", "mt-2") }) {
                    Text(
                        "New permissions or a new password sign $name out everywhere. " +
                            "Disabled users keep their history, but can't sign in.",
                    )
                }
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
    Div({ classes("as-settings-form", "mt-3") }) {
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
    libraries: List<Library>,
    isBusy: Boolean,
    onCreate: (Set<Permission>, ContentAccess) -> Unit,
) {
    var permissions by remember { mutableStateOf<Set<Permission>>(setOf(Permission.ViewCollection)) }
    var access by remember { mutableStateOf(ContentAccess.All) }
    P({ classes("as-setting-hint") }) { Text("You get a link to send to them. They choose their own name and password.") }
    PermissionChoice("Permissions of the invited user", permissions) { permissions = it }
    AccessChoice("What the invited user can see", access, permissions, libraries) { access = it }
    Div({ classes("as-dialog-actions") }) {
        SettingsButton("Create invite", isEnabled = !isBusy && permissions.isNotEmpty()) { onCreate(permissions, access) }
    }
}

@Composable
private fun InviteRow(
    invite: InviteCode,
    libraries: List<Library>,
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
    Div({ classes("as-invite-row") }) {
        Div({ classes("d-flex", "flex-wrap", "align-items-center", "gap-2") }) {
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
        Div({ classes("as-setting-hint") }) {
            val limits = invite.access?.label(invite.permissions, libraries)
            Text(listOfNotNull(invite.permissions.labels(), limits, "by ${creator ?: "a deleted user"}", expiry).joinToString(" · "))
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

/** The ages that ratings are for in most countries. */
private val AGES = listOf(0, 6, 10, 12, 13, 14, 15, 16, 17, 18)

@Composable
internal fun AccessChoice(
    title: String,
    access: ContentAccess,
    permissions: Set<Permission>,
    libraries: List<Library>,
    onChange: (ContentAccess) -> Unit,
) {
    Fieldset({ classes("mb-2") }) {
        Legend({ classes("fs-6") }) { Text(title) }
        if (permissions.canSeeEverything) {
            P({ classes("as-setting-hint") }) {
                Text("Users who manage libraries or the server see everything. The limits apply once they can't do that.")
            }
        }
        Label(attrs = { classes("d-flex", "flex-wrap", "align-items-center", "gap-2", "mb-2") }) {
            Text("Age limit")
            Select({
                classes("form-select", "w-auto")
                onChange { onChange(access.copy(maxAge = it.value?.toIntOrNull())) }
            }) {
                Option("", { if (access.maxAge == null) selected() }) { Text("None") }
                (AGES + listOfNotNull(access.maxAge)).distinct().sorted().forEach { age ->
                    Option("$age", { if (access.maxAge == age) selected() }) { Text(ageLabel(age)) }
                }
            }
        }
        if (access.maxAge != null) {
            LabeledCheckbox("Show titles without a known rating", access.allowsUnrated) { onChange(access.copy(allowsUnrated = it)) }
            P(
                { classes("small", "text-secondary") },
            ) { Text("Music, audiobooks and books have no ratings, so they are hidden without this.") }
        }
        LabeledCheckbox("All libraries, also new ones", access.libraryIds == null) { isAll ->
            onChange(access.copy(libraryIds = if (isAll) null else libraries.map(Library::id).toSet()))
        }
        access.libraryIds?.let { ids ->
            libraries.forEach { library ->
                LabeledCheckbox(library.name, library.id in ids) {
                    onChange(access.copy(libraryIds = if (it) ids + library.id else ids - library.id))
                }
            }
        }
    }
}

private val STREAM_COUNTS = listOf(1, 2, 3, 4, 5, 10)
private val BITRATES = listOf(2, 3, 4, 6, 8, 12, 20, 40).map { it * 1_000_000 }

@Composable
private fun LimitsChoice(
    title: String,
    limits: UserStreamLimits,
    onChange: (UserStreamLimits) -> Unit,
) {
    Fieldset({ classes("mb-2") }) {
        Legend({ classes("fs-6") }) { Text(title) }
        LimitSelect("Videos at a time", limits.maxStreams, STREAM_COUNTS, Int::toString) { onChange(limits.copy(maxStreams = it)) }
        LimitSelect("Bandwidth of each video", limits.maxBitrate, BITRATES, ::bitrateLabel) { onChange(limits.copy(maxBitrate = it)) }
        LabeledCheckbox("Convert videos, which keeps the server busy", limits.allowsEncoding) { onChange(limits.copy(allowsEncoding = it)) }
        P({ classes("as-setting-hint") }) {
            Text(
                "Without converting, videos only play on devices that support them, and lower qualities can't be chosen. " +
                    "New limits apply to the next video.",
            )
        }
    }
}

/** @param options the server can have another [value]. */
@Composable
private fun LimitSelect(
    text: String,
    value: Int?,
    options: List<Int>,
    label: (Int) -> String,
    onChange: (Int?) -> Unit,
) {
    Label(attrs = { classes("d-flex", "flex-wrap", "align-items-center", "gap-2", "mb-2") }) {
        Text(text)
        Select({
            classes("form-select", "w-auto")
            onChange { onChange(it.value?.toIntOrNull()) }
        }) {
            Option("", { if (value == null) selected() }) { Text("No limit") }
            (options + listOfNotNull(value)).distinct().sorted().forEach { option ->
                Option("$option", { if (option == value) selected() }) { Text(label(option)) }
            }
        }
    }
}

/** Null without limits. */
private fun UserStreamLimits.label(): String? =
    listOfNotNull(
        maxStreams?.let { if (it == 1) "1 video at a time" else "$it videos at a time" },
        maxBitrate?.let { "up to ${bitrateLabel(it)}" },
        "no converting".takeUnless { allowsEncoding },
    ).joinToString(" · ").ifEmpty { null }

@Composable
private fun LabeledCheckbox(
    text: String,
    isChecked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Label(attrs = { classes("form-check") }) {
        CheckboxInput(checked = isChecked) {
            classes("form-check-input")
            onChange { onChange(it.value) }
        }
        Text(text)
    }
}

private fun ageLabel(age: Int): String = if (age == 0) "For all ages" else "Up to $age years"

/** Null without limits that apply. */
internal fun ContentAccess.label(
    permissions: Set<Permission>,
    libraries: List<Library>,
): String? {
    if (!isLimited || permissions.canSeeEverything) return null
    val visible = libraryIds?.let { ids -> libraries.filter { it.id in ids }.joinToString { it.name }.ifEmpty { "No libraries" } }
    return listOfNotNull(maxAge?.let(::ageLabel), visible).joinToString(" · ")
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
        ChangeUserError.Reason.MANAGED_PROFILE -> "The profile only watches, and has no password"
    }
