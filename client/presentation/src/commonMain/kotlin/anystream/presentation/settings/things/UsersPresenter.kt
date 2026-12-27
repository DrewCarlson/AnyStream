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
package anystream.presentation.settings.things

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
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
import anystream.models.api.SettingCondition
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingRejection
import anystream.models.api.SettingUnit
import anystream.models.api.SettingValue
import anystream.models.api.formatSettingNumber
import anystream.models.api.textOf
import anystream.models.bitrateLabel
import anystream.models.canSeeEverything
import anystream.presentation.account.count
import anystream.presentation.server.toServerInvite
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.FormSection
import anystream.presentation.settings.pages.FormValues
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingFormPresenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import io.ktor.http.parseUrl
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private const val GONE = "This user no longer exists."

private const val PERMISSIONS = "permissions"
private const val USE_PERMISSIONS = "use-permissions"
private const val ADMIN = "admin"
private const val STREAMS = "streams"
private const val BANDWIDTH = "bandwidth"
private const val TRANSCODING = "transcoding"
private const val PASSWORD = "password"
private const val TWO_STEP = "two-step"
private const val DISABLED = "disabled"

private const val BITS_PER_MEGABIT = 1_000_000

internal const val SEES_EVERYTHING = "Users who manage libraries or the server can see everything, so there are no limits to what they see."
private const val INVITE_TEXT = "The link can be used once to create an account. They choose their own username and password."
private const val DELETE_USER_TEXT = "This also deletes everything they have watched. It can't be undone."
private const val DISABLED_HELP = "Signs them out everywhere, and they can't sign in. Their history is kept."

/** By the id of their field. */
private val PERMISSION_FIELDS: Map<String, Permission> by lazy {
    mapOf(
        ADMIN to Permission.Global,
        "watch" to Permission.ViewCollection,
        "manage-libraries" to Permission.ManageCollection,
        "manage-downloads" to Permission.ManageTorrents,
        "configure" to Permission.ConfigureSystem,
    )
}

private val Permission.label: String
    get() = when (this) {
        Permission.Global -> "Administrator"
        Permission.ViewCollection -> "Watch"
        Permission.ManageCollection -> "Manage libraries"
        Permission.ManageTorrents -> "Manage downloads"
        Permission.ConfigureSystem -> "Configure the server"
    }

private val Set<Permission>.label: String
    get() = when {
        Permission.Global in this -> Permission.Global.label
        isEmpty() -> "No permissions"
        else -> Permission.all.filter { it in this }.joinToString { it.label }
    }

private val ChangeUserError.Reason.message: String
    get() = when (this) {
        ChangeUserError.Reason.LAST_ADMIN -> "The server needs at least one administrator who can sign in."
        ChangeUserError.Reason.OWN_ACCOUNT -> "Only another administrator can change your account."
        ChangeUserError.Reason.MANAGED_BY_PROVIDER -> "Your identity provider manages this user."
        ChangeUserError.Reason.MANAGED_PROFILE -> "Profiles can only watch and don't have a password."
    }

private val permissionFields: List<FormField> by lazy {
    PERMISSION_FIELDS.map { (id, permission) ->
        if (id == ADMIN) {
            switchField(id, permission.label, "Full access, including users")
        } else {
            switchField(id, permission.label, shownIf = SettingCondition(ADMIN, "false")) { _, all ->
                val isNothingChosen = PERMISSION_FIELDS.keys.none { all[it]?.firstOrNull() == "true" }
                if (isNothingChosen && id == "watch") "Choose at least one permission" else null
            }
        }
    }
}

private val streamsField = FormField(
    SettingField(
        id = STREAMS,
        type = SettingFieldType.NUMBER,
        title = "Simultaneous videos",
        min = "1",
        max = "100",
        isWhole = true,
        named = listOf(SettingOption("0", "No limit")),
        presets = listOf("1", "2", "3", "4", "5", "10"),
    ),
)
private val bandwidthField = FormField(
    SettingField(
        id = BANDWIDTH,
        type = SettingFieldType.NUMBER,
        title = "Bandwidth per video",
        min = "1",
        max = "1000",
        unit = SettingUnit.MBPS.name,
        named = listOf(SettingOption("0", "No limit")),
        presets = listOf("2", "3", "4", "6", "8", "12", "20", "40"),
    ),
)
private const val TRANSCODING_HELP = "Without it, videos only play on devices that support them."

private fun passwordField(
    title: String,
    help: String,
    isRequired: Boolean,
) = FormField(
    SettingField(PASSWORD, SettingFieldType.SECRET, title, help),
    isRequired = isRequired,
    requiredText = "Enter at least $PASSWORD_LENGTH_MIN characters",
    maxLength = PASSWORD_LENGTH_MAX,
) { value, _ -> if (value.isEmpty() || value.length >= PASSWORD_LENGTH_MIN) null else "Enter at least $PASSWORD_LENGTH_MIN characters" }

private fun Set<Permission>.toValues(): Map<String, SettingValue> =
    PERMISSION_FIELDS.mapValues { (_, permission) -> valueOf(permission in this) }

private fun FormValues.toPermissions(): Set<Permission> =
    if (isOn(ADMIN)) setOf(Permission.Global) else PERMISSION_FIELDS.filterKeys { isOn(it) }.values.toSet()

private fun FormValues.toLimits(saved: UserStreamLimits): UserStreamLimits =
    UserStreamLimits(
        maxStreams = if (isChanged(STREAMS)) number(STREAMS)?.roundToInt()?.takeIf { it > 0 } else saved.maxStreams,
        // What isn't changed can be more exact than what is shown.
        maxBitrate = if (isChanged(BANDWIDTH)) {
            number(BANDWIDTH)?.takeIf { it > 0 }?.let { (it * BITS_PER_MEGABIT).roundToInt() }
        } else {
            saved.maxBitrate
        },
        allowsEncoding = if (isChanged(TRANSCODING)) isOn(TRANSCODING) else saved.allowsEncoding,
    )

private fun ManagedUser.toValues(libraries: List<Library>): Map<String, SettingValue> =
    permissions.toValues() + access.toValues(libraries) + mapOf(
        STREAMS to valueOf("${limits.maxStreams ?: 0}"),
        BANDWIDTH to valueOf(formatSettingNumber((limits.maxBitrate ?: 0) / BITS_PER_MEGABIT.toDouble())),
        TRANSCODING to valueOf(limits.allowsEncoding),
        PASSWORD to secretValue(isSaved = false),
        DISABLED to valueOf(isDisabled),
    )

private val NEW_VALUES by lazy { setOf<Permission>(Permission.ViewCollection).toValues() }

private class LoadedUsers(
    val users: List<ManagedUser>,
    val invites: List<InviteCode>,
    val libraries: List<Library>,
) {
    fun with(user: ManagedUser) = LoadedUsers(users.map { if (it.user.id == user.user.id) user else it }, invites, libraries)
}

/** Everyone with an account, and the invites that nobody has used yet. */
@ContributesIntoMap(AppScope::class)
@ThingKindKey(ThingKind.USER)
@SingleIn(AppScope::class)
@Inject
class UsersPresenter(
    private val client: AnyStreamClient,
    private val forms: SettingFormPresenter,
    private val steps: StepsPresenter,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        val state = rememberThings(props, GONE) {
            // Refused to users who aren't administrators.
            val users = client.user.getManagedUsers()
            LoadedUsers(users, client.user.getInvites(), client.library.getLibraries())
        }
        var shownInvite by remember { mutableStateOf<InviteCode?>(null) }
        val loaded = state.content
        val user = loaded?.users?.find { it.user.id.value == props.openId }
        state.CloseWhenMissing(props, isKnown = user != null, GONE)
        val invite = shownInvite?.takeIf { props.openId == null }
        return state.toModel(
            props = props,
            items = loaded?.let { all ->
                all.users.map { state.item(props, all, it) } +
                    all.invites.mapIndexed { index, code -> state.item(code, index, onShow = { shownInvite = code }) }
            },
            emptyTitle = "No users",
            emptyText = "Invite someone to share this server.",
            add = addAction(props, "Invite someone"),
            open = if (user == null || loaded == null) {
                null
            } else {
                val form = produceForm(props, state, loaded, user)
                state.page(props, loaded, user, form)
            },
            steps = when {
                props.openId == NEW_THING -> produceInvite(props, state, loaded?.libraries.orEmpty())
                invite != null -> invite.toSteps { shownInvite = null }
                else -> null
            },
        )
    }

    // Invites

    @Composable
    private fun produceInvite(
        props: ThingsProps,
        state: ThingsState<LoadedUsers>,
        libraries: List<Library>,
    ): StepsModel {
        val access = accessFields(libraries, ContentAccess.All)
        val values = NEW_VALUES + ContentAccess.All.toValues(libraries)
        return steps.model(
            StepsProps(
                id = "invite",
                title = "Invite someone",
                steps = { present ->
                    // An age limit is needed for the last one.
                    val fields = access.filter { it.field.id != ACCESS_UNRATED || present.text(ACCESS_AGE).isNotEmpty() }
                    listOfNotNull(
                        FormStep(PERMISSIONS, "What can they do?", fields = permissionFields),
                        FormStep("access", "What can they see?", fields = fields).takeUnless { present.toPermissions().canSeeEverything },
                    )
                },
                values = values,
                finish = "Create invite",
                onFinish = { changes ->
                    val entered = FormValues(permissionFields + access, values, changes)
                    val permissions = entered.toPermissions()
                    val limits = if (permissions.canSeeEverything) ContentAccess.All else entered.toAccess(libraries, ContentAccess.All)
                    val invite = client.user.createInvite(permissions, limits)
                    state.reload()
                    StepsResult.Done(invite.toEnd("Invite created"))
                },
                onClose = props.onClose,
                isOneForm = props.isOneForm,
                onLateProblem = state::tellProblem,
                numbers = props.numbers,
            ),
        )
    }

    private fun InviteCode.toEnd(
        title: String,
        onDone: () -> Unit = {},
    ): StepsEnd {
        val link = toServerInvite(client.core.serverUrl.orEmpty(), emptyList(), Clock.System.now()).url
        val host = parseUrl(link)?.host.orEmpty()
        val isLocal = host == "localhost" || host.endsWith(".localhost") || host.startsWith("127.") || host.trim('[', ']') == "::1"
        val warning = "Others can't open this link. Use the address of the server in your network.".takeIf { isLocal }
        return StepsEnd(
            title = title,
            text = listOfNotNull(INVITE_TEXT, warning).joinToString(" "),
            link = link,
            hasQr = true,
            onDone = onDone,
        )
    }

    /** Shows the link of an invite again. */
    private fun InviteCode.toSteps(onClose: () -> Unit) =
        StepsModel(
            title = "Invite",
            index = 0,
            count = 1,
            form = SettingFormModel(
                id = "invite-link",
                title = "Invite",
                help = null,
                rows = emptyList(),
                isBusy = false,
                hasChanges = false,
                error = null,
                testResult = null,
                onSave = onClose,
                onTest = null,
                onDismiss = onClose,
            ),
            mainText = "Done",
            problem = null,
            onSolve = null,
            onSkip = null,
            isSingleChoice = false,
            onBack = null,
            onClose = onClose,
            end = toEnd("Invite", onClose),
        )

    /** The code is a secret, so it isn't the id. */
    private fun ThingsState<LoadedUsers>.item(
        invite: InviteCode,
        index: Int,
        onShow: () -> Unit,
    ): ThingItem {
        val left = invite.expiresAt?.let { it - Clock.System.now() }
        val expiry = when {
            left == null -> "Doesn't expire"
            left.isNegative() -> "Expired"
            left < 1.days -> "Expires within a day"
            else -> "Expires in ${count(left.inWholeDays, "day")}"
        }
        return ThingItem(
            id = "invite-$index",
            title = "Invite",
            text = "${invite.permissions.label} · $expiry",
            icon = "envelope",
            actions = listOf(
                ThingAction("link", "Show link", icon = "link-45deg", onRun = onShow),
                ThingAction("delete-invite-$index", "Delete invite", icon = "trash", isDangerous = true) {
                    ask("Delete this invite?", "Nobody can use its link any more.", "Delete") {
                        client.user.deleteInvite(invite.secret)
                        tell("Invite deleted")
                    }
                },
            ),
            canOpen = false,
        )
    }

    // Users

    private fun ThingsState<LoadedUsers>.item(
        props: ThingsProps,
        loaded: LoadedUsers,
        user: ManagedUser,
    ) = ThingItem(
        id = user.user.id.value,
        title = user.user.displayName,
        text = listOfNotNull("Disabled".takeIf { user.isDisabled }, loaded.findOwner(user) ?: user.permissions.label).joinToString(" · "),
        state = if (user.isDisabled) ThingState.OFF else ThingState.NORMAL,
        icon = "person",
        person = user.user,
        actions = if (isOwn(user)) {
            emptyList()
        } else {
            listOfNotNull(
                ThingAction(PASSWORD, "Set password", icon = "key") { props.onOpen(user.user.id.value) }.takeIf { user.hasOwnPassword },
                removeTwoStep(user),
                changeDisabled(user),
                delete(loaded, user),
            )
        },
        words = listOfNotNull(user.user.username.takeIf { user.managedBy == null }),
    )

    private fun isOwn(user: ManagedUser): Boolean = user.user.id == client.user.authedUser()?.id

    private fun ThingsState<LoadedUsers>.page(
        props: ThingsProps,
        loaded: LoadedUsers,
        user: ManagedUser,
        form: SettingFormModel?,
    ): ThingPage {
        val isOwn = isOwn(user)
        val isProfile = user.managedBy != null
        val note = when {
            isOwn -> ChangeUserError.Reason.OWN_ACCOUNT.message
            isProfile -> "${loaded.findOwner(user)}. Its owner decides what it can see."
            else -> null
        }
        val danger = if (isOwn) emptyList() else listOfNotNull(usePermissions(user), removeTwoStep(user), delete(loaded, user))
        val groups = when {
            isOwn -> emptyList()
            isProfile -> listOf(ThingGroup(null, null, listOf(disabledRow(user))))
            else -> listOf(accessGroup(loaded, user), streamingGroup(user), signInGroup(user))
        }
        return ThingPage(
            id = user.user.id.value,
            title = user.user.displayName,
            text = when {
                user.isDisabled -> "Disabled"
                isProfile -> null
                else -> user.lastLoginAt?.let { "Last sign-in ${it.toDayAndTime()}" } ?: "Never signed in"
            },
            icon = "person",
            person = user.user,
            groups = if (props.isOneForm && form != null) {
                emptyList()
            } else {
                listOfNotNull(note?.let { ThingGroup(null, null, listOf(ThingRow.Info(null, it))) }) + groups +
                    listOfNotNull(if (isOwn) null else dangerGroup(delete(loaded, user)))
            },
            form = form,
            question = question,
            actions = danger,
        )
    }

    private fun ThingsState<LoadedUsers>.accessGroup(
        loaded: LoadedUsers,
        user: ManagedUser,
    ): ThingGroup {
        val permissions = topicRow(
            id = PERMISSIONS,
            title = "Permissions",
            text = user.permissions.label,
            help = user.permissionsNote,
            lockedBy = user.lockedByProvider,
        )
        val use = listOfNotNull(usePermissions(user)?.let { ThingRow.Run(it) })
        if (user.permissions.canSeeEverything) {
            return ThingGroup("Access", null, listOf(permissions) + use + ThingRow.Info(null, SEES_EVERYTHING))
        }
        return ThingGroup(
            title = "Access",
            help = null,
            rows = listOf(permissions) + use + listOf(
                topicRow(ACCESS_LIBRARIES, "Libraries", user.access.librariesText(loaded.libraries)),
                topicRow(ACCESS_AGE, "Age limit", user.access.ageText),
            ) + listOfNotNull(
                switchRow(ACCESS_UNRATED, "Show unrated titles", UNRATED_HELP, user.access.allowsUnrated) { isOn ->
                    client.user.changeAccess(user.user.id, user.access.copy(allowsUnrated = isOn))
                }.takeIf { user.access.maxAge != null },
            ),
        )
    }

    private fun ThingsState<LoadedUsers>.streamingGroup(user: ManagedUser) =
        ThingGroup(
            title = "Streaming",
            help = "New limits apply to the next video.",
            rows = listOf(
                topicRow(STREAMS, "Simultaneous videos", streamsField.field.textOf(listOf("${user.limits.maxStreams ?: 0}"))),
                topicRow(BANDWIDTH, "Bandwidth per video", user.limits.maxBitrate?.let(::bitrateLabel) ?: "No limit"),
                switchRow(TRANSCODING, "Allow transcoding", TRANSCODING_HELP, user.limits.allowsEncoding) { isOn ->
                    client.user.changeLimits(user.user.id, user.limits.copy(allowsEncoding = isOn))
                },
            ),
        )

    private fun ThingsState<LoadedUsers>.signInGroup(user: ManagedUser) =
        ThingGroup(
            title = "Sign-in",
            help = null,
            rows = listOfNotNull(
                topicRow(PASSWORD, "Set password", text = null, lockedBy = user.lockedByProvider),
                removeTwoStep(user)?.let { ThingRow.Run(it) },
                disabledRow(user),
            ),
        )

    private fun ThingsState<LoadedUsers>.disabledRow(user: ManagedUser) =
        ThingRow.Switch(
            id = DISABLED,
            title = "Disabled",
            help = DISABLED_HELP,
            isOn = user.isDisabled,
            isSaving = isBusy(DISABLED),
            error = findProblem(DISABLED),
            onChange = { changeDisabled(user, it) },
        )

    private fun ThingsState<LoadedUsers>.changeDisabled(user: ManagedUser) =
        ThingAction(DISABLED, if (user.isDisabled) "Enable" else "Disable", icon = "person-slash", isBusy = isBusy(DISABLED)) {
            changeDisabled(user, !user.isDisabled)
        }

    private fun ThingsState<LoadedUsers>.changeDisabled(
        user: ManagedUser,
        isDisabled: Boolean,
    ) {
        val name = user.user.displayName
        if (!isDisabled) return run(DISABLED) { tellRefusal(client.user.changeDisabled(user.user.id, isDisabled = false)) }
        ask("Disable $name?", "This signs them out everywhere, and they can't sign in. Their history is kept.", "Disable") {
            tellRefusal(client.user.changeDisabled(user.user.id, isDisabled = true))
        }
    }

    /** Those that are shown, which the identity provider would otherwise replace. */
    private fun ThingsState<LoadedUsers>.usePermissions(user: ManagedUser): ThingAction? {
        if (user.permissionsNote == null) return null
        return ThingAction(USE_PERMISSIONS, "Always use these permissions", icon = "key", help = "Also with the identity provider") {
            ask(
                "Always use these permissions?",
                "${user.user.displayName} then also has them when signing in with the identity provider. This signs them out everywhere.",
                "Use",
                isDangerous = false,
            ) {
                tellRefusal(client.user.changePermissions(user.user.id, user.permissions))
            }
        }
    }

    private fun ThingsState<LoadedUsers>.removeTwoStep(user: ManagedUser): ThingAction? {
        if (!user.hasTwoStepLogin) return null
        return ThingAction(
            id = TWO_STEP,
            title = "Turn off two-step login",
            icon = "shield-slash",
            help = "Only if they lost their device and their recovery codes.",
            isDangerous = true,
        ) {
            ask("Turn off two-step login for ${user.user.displayName}?", "This signs them out everywhere.", "Turn off") {
                tellRefusal(client.user.removeTwoStepLogin(user.user.id))
            }
        }
    }

    private fun ThingsState<LoadedUsers>.delete(
        loaded: LoadedUsers,
        user: ManagedUser,
    ) = ThingAction("delete", "Delete user", icon = "trash", isDangerous = true) {
        val hasProfiles = loaded.users.any { it.managedBy == user.user.id }
        val profiles = "Their profiles are deleted as well.".takeIf { hasProfiles }
        ask("Delete ${user.user.displayName}?", listOfNotNull(DELETE_USER_TEXT, profiles).joinToString(" "), "Delete") {
            try {
                client.user.deleteUser(user.user.id.value)
                close("${user.user.displayName} deleted")
            } catch (e: AnyStreamClientException) {
                if (e.response?.status != HttpStatusCode.Conflict) throw e
                tell(ChangeUserError.Reason.LAST_ADMIN.message, isError = true)
            }
        }
    }

    private fun ThingsState<LoadedUsers>.tellRefusal(error: ChangeUserError?) {
        if (error != null) tell(error.reason.message, isError = true)
    }

    // Forms

    @Composable
    private fun produceForm(
        props: ThingsProps,
        state: ThingsState<LoadedUsers>,
        loaded: LoadedUsers,
        user: ManagedUser,
    ): SettingFormModel? {
        if (isOwn(user) || user.managedBy != null) return null
        val topic = (if (props.isOneForm) "all" else state.topic) ?: return null
        val access = accessFields(loaded.libraries, user.access)
        val name = user.user.displayName
        val newPassword = passwordField(
            "New password",
            "Leave it empty to keep the current one. A new one signs them out everywhere.",
            isRequired = false,
        )
        val fields = when (topic) {
            "all" -> {
                val permissions = if (user.lockedByProvider == null) permissionFields else emptyList()
                permissions + access + streamsField + bandwidthField +
                    switchField(TRANSCODING, "Allow transcoding", TRANSCODING_HELP) +
                    listOfNotNull(newPassword.takeIf { user.hasOwnPassword }) + switchField(DISABLED, "Disabled", DISABLED_HELP)
            }

            PERMISSIONS -> {
                permissionFields
            }

            ACCESS_LIBRARIES -> {
                access.take(1)
            }

            ACCESS_AGE -> {
                access.drop(1)
            }

            STREAMS -> {
                listOf(streamsField)
            }

            BANDWIDTH -> {
                listOf(bandwidthField)
            }

            PASSWORD -> {
                listOf(passwordField("New password", "This signs $name out everywhere.", isRequired = true))
            }

            else -> {
                return null
            }
        }
        val title = when (topic) {
            "all" -> name
            PERMISSIONS -> "Permissions"
            PASSWORD -> "Set password"
            else -> fields.first().field.title
        }
        val permissionsHelp = listOfNotNull("Saving signs $name out everywhere.", user.permissionsNote).joinToString(" ")
        val values = user.toValues(loaded.libraries)
        val form = forms
            .thingForm(props, state, topic, title, fields, values, permissionsHelp.takeIf { topic == PERMISSIONS }) { changes ->
                state.save(user.user.id, FormValues(fields, values, changes), loaded.libraries)
            }.copy(sections = if (topic == "all") sections(user) else emptyList())
        val permissions = form.presentPermissions()
        return if (permissions?.canSeeEverything == true) form.without(ACCESS_FIELDS) else form.withoutUnrated()
    }

    private fun sections(user: ManagedUser) =
        listOf(
            FormSection("Access", PERMISSION_FIELDS.keys + ACCESS_FIELDS, user.accessHelp),
            FormSection("Streaming", listOf(STREAMS, BANDWIDTH, TRANSCODING), "New limits apply to the next video."),
            FormSection("Sign-in", listOf(PASSWORD, DISABLED)),
        )

    /** Null when the form doesn't have them. */
    private fun SettingFormModel.presentPermissions(): Set<Permission>? {
        val isAdmin = present(ADMIN) ?: return null
        if (isAdmin == "true") return setOf(Permission.Global)
        return PERMISSION_FIELDS.filterKeys { present(it) == "true" }.values.toSet()
    }

    /** One after the other, as each has its own request. */
    private suspend fun ThingsState<LoadedUsers>.save(
        id: UserId,
        values: FormValues,
        libraries: List<Library>,
    ): SettingRejection? {
        val user = content?.users?.find { it.user.id == id } ?: return refused("", GONE)
        return saveParts(GONE, findParts(user, values, libraries))
    }

    private fun ThingsState<LoadedUsers>.findParts(
        user: ManagedUser,
        values: FormValues,
        libraries: List<Library>,
    ): List<SavePart> {
        val id = user.user.id
        val permissions = if (PERMISSION_FIELDS.keys.any(values::isChanged)) values.toPermissions() else user.permissions
        val access = values.toAccess(libraries, user.access)
        val limits = values.toLimits(user.limits)
        val password = values.text(PASSWORD)
        val isOff = if (values.isChanged(DISABLED)) values.isOn(DISABLED) else user.isDisabled

        fun answer(
            error: ChangeUserError?,
            change: ManagedUser.() -> ManagedUser,
        ): String? {
            if (error != null) return error.reason.message
            update { all -> all.users.find { it.user.id == id }?.let { all.with(it.change()) } ?: all }
            return null
        }
        return listOfNotNull(
            SavePart("The permissions weren't saved.", ADMIN) {
                answer(client.user.changePermissions(id, permissions)) { with(permissions = permissions) }
            }.takeIf { !permissions.isSameAs(user.permissions) },
            SavePart("What they can see wasn't saved.") {
                client.user.changeAccess(id, access)
                answer(null) { with(access = access) }
            }.takeIf { access != user.access && !permissions.canSeeEverything },
            SavePart("The limits weren't saved.") {
                client.user.changeLimits(id, limits)
                answer(null) { with(limits = limits) }
            }.takeIf { limits != user.limits },
            SavePart(if (isOff) "The user wasn't disabled." else "The user wasn't enabled.", DISABLED) {
                answer(client.user.changeDisabled(id, isOff)) { with(isDisabled = isOff) }
            }.takeIf { isOff != user.isDisabled },
            // Nobody can tell later whether it was saved, so it is the last one.
            SavePart("The password wasn't changed.", PASSWORD) {
                client.user
                    .resetPassword(id, password)
                    ?.reason
                    ?.message
            }.takeIf { password.isNotEmpty() },
        )
    }
}

private fun LoadedUsers.findOwner(user: ManagedUser): String? =
    user.managedBy?.let { id -> "Profile of ${users.find { it.user.id == id }?.user?.displayName ?: "another user"}" }

/** Administrators can do everything, whatever else they have. */
private fun Set<Permission>.isSameAs(other: Set<Permission>): Boolean =
    this == other || (Permission.Global in this && Permission.Global in other)

private val ManagedUser.hasOwnPassword: Boolean get() = managedBy == null && authSource != AuthSource.OIDC

private val ManagedUser.lockedByProvider: String?
    get() = "Your identity provider decides this.".takeIf { authSource == AuthSource.OIDC }

/** Of the form with everything, which doesn't have the permissions when the provider decides them. */
private val ManagedUser.accessHelp: String
    get() = if (lockedByProvider == null) {
        listOfNotNull(permissionsNote, "Changing permissions signs them out everywhere.").joinToString(" ")
    } else {
        "Your identity provider decides their permissions."
    }

private val ManagedUser.permissionsNote: String?
    get() = "These apply when signing in with a password. Otherwise the identity provider decides, until you change them here."
        .takeIf { authSource == AuthSource.BOTH && !arePermissionsManaged }

private fun ManagedUser.with(
    permissions: Set<Permission>? = null,
    access: ContentAccess = this.access,
    limits: UserStreamLimits = this.limits,
    isDisabled: Boolean = this.isDisabled,
) = ManagedUser(
    user = user,
    permissions = permissions ?: this.permissions,
    authSource = authSource,
    isDisabled = isDisabled,
    createdAt = createdAt,
    lastLoginAt = lastLoginAt,
    arePermissionsManaged = arePermissionsManaged || permissions != null,
    access = access,
    managedBy = managedBy,
    limits = limits,
    hasTwoStepLogin = hasTwoStepLogin,
)
