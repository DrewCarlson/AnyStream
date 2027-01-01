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
package anystream.presentation.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.SettingsApiClient
import anystream.client.api.SettingsConnection
import anystream.client.findNumberStyle
import anystream.models.Permission
import anystream.models.api.MORE_SETTINGS
import anystream.models.api.NumberStyle
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingGroup
import anystream.models.api.SettingPage
import anystream.models.api.SettingPages
import anystream.models.api.SettingScope
import anystream.models.api.SettingSection
import anystream.models.api.YOUR_SETTINGS
import anystream.models.api.rangeText
import anystream.presentation.core.Presenter
import anystream.presentation.settings.things.ThingKind
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

data class SettingsProps(
    val slots: SettingSlots,
    val numbers: NumberStyle = findNumberStyle(),
    val pinPrompt: SettingsPinPrompt? = null,
)

private const val SERVER_SECTION = "server"

/** What works without described settings, so also with an older server. Its screens are known to every client. */
private fun ownPages(permissions: Set<Permission>): SettingPages {
    fun page(
        id: String,
        title: String,
        help: String,
        vararg needed: Permission,
    ) = SettingPage(
        id = id,
        title = title,
        help = help,
        icon = id,
        groups = listOf(SettingGroup(id, title = null, scope = SettingScope.SERVER, screen = id)),
    ).takeIf { needed.any { permission -> Permission.check(permission, permissions) } }

    val pages = listOfNotNull(
        page(
            "overview",
            "Overview",
            "Now playing, activity, storage",
            Permission.ManageCollection,
            Permission.ConfigureSystem,
        ),
        page(
            "libraries",
            "Libraries",
            "Folders",
            Permission.ManageCollection,
            Permission.ConfigureSystem,
        ),
        page("users", "Users", "Permissions, limits, invites", Permission.Global),
    )
    val server = SettingSection(SERVER_SECTION, "Server", pages).takeIf { pages.isNotEmpty() }
    return SettingPages(listOfNotNull(YOUR_SETTINGS, server, MORE_SETTINGS))
}

/** All pages of the settings for all clients. */
@SingleIn(AppScope::class)
@Inject
class SettingsPresenter(
    private val client: AnyStreamClient,
) : Presenter<SettingsProps, SettingsModel> {
    @Composable
    override fun model(props: SettingsProps): SettingsModel {
        val user by client.user.user.collectAsState(client.user.authedUser())
        // Nothing that somebody entered or searched for is for the next user.
        return key(user?.id) { produceModel(props) }
    }

    @Composable
    private fun produceModel(props: SettingsProps): SettingsModel {
        val scope = rememberCoroutineScope()
        val editor = remember { SettingsEditor(client.settings, scope) }.apply { numbers = props.numbers }
        val state by client.settings.state.collectAsState(remember { client.settings.lastState() })
        val shownPages = remember { ShownPages() }
        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        val ownPages = remember(permissions) { ownPages(permissions.orEmpty()) }
        val pages = shownPages.update(state.pages ?: ownPages, canChange = !editor.isEditing || state.pages == null)
        val values = editor.update(state.values)
        val known = remember(pages, values, props.slots) { KnownSettings(pages, values, props.slots) }
        val filled = remember(pages, known, props.slots) { pages.fill(props.slots, known::findValues) }
        val isAdvancedShown by client.settingsPreferences.isAdvancedShown.collectAsState()

        val form = editor.form
        val formGroup = pages.sections
            .flatMap { it.pages }
            .flatMap { it.groups }
            .find { it.id == form?.id && it.saveTogether }
        LaunchedEffect(form, formGroup == null) { if (formGroup == null) form?.close() }

        val household by client.household.requests.collectAsState()
        val builder = ModelBuilder(props, state.connection, known, editor, client.settings, household?.received.orEmpty().size)
        return SettingsModel(
            sections = builder.sections(filled),
            connection = state.connection,
            serverVersion = state.pages?.serverVersion,
            problem = state.connection.problem(hasServer = pages.sections.any { it.id == SERVER_SECTION }),
            search = search(filled, known, props),
            isAdvancedShown = isAdvancedShown,
            onShowAdvanced = client.settingsPreferences::showAdvanced,
            form = if (form != null && formGroup != null) builder.form(form, formGroup) else null,
            feedback = editor.feedback,
            onRetry = client.settings::refresh,
            isLoadingPages = state.pages == null && state.connection == SettingsConnection.LOADING,
            pinPrompt = props.pinPrompt,
        )
    }

    @Composable
    private fun search(
        pages: SettingPages,
        known: KnownSettings,
        props: SettingsProps,
    ): SettingSearchModel {
        var query by remember { mutableStateOf("") }
        var isChangedOnly by remember { mutableStateOf(false) }
        return SettingSearchModel(
            query = query,
            onQuery = { query = it },
            isChangedOnly = isChangedOnly,
            onChangedOnly = { isChangedOnly = it },
            results = remember(pages, known, props.slots, props.numbers, query, isChangedOnly) {
                searchSettings(pages, props.slots, known, props.numbers, query, isChangedOnly)
            },
        )
    }
}

/** Keeps the pages as they are while something is edited. */
private class ShownPages {
    private var pages: SettingPages? = null

    fun update(
        latest: SettingPages,
        canChange: Boolean,
    ): SettingPages = pages?.takeUnless { canChange } ?: latest.also { pages = it }
}

/** @param hasServer whether the user would see settings of the server. */
private fun SettingsConnection.problem(hasServer: Boolean): String? =
    when (this) {
        SettingsConnection.LOADING, SettingsConnection.READY -> null
        SettingsConnection.OFFLINE -> "Can't reach the server. Settings can't be changed until it's back."
        SettingsConnection.FAILED -> "Couldn't load the settings of the server."
        SettingsConnection.UNSUPPORTED -> "Update the server to change its settings here.".takeIf { hasServer }
    }

private class ModelBuilder(
    private val props: SettingsProps,
    private val connection: SettingsConnection,
    private val known: KnownSettings,
    private val editor: SettingsEditor,
    private val client: SettingsApiClient,
    private val householdRequests: Int,
) {
    fun sections(pages: SettingPages): List<SettingSectionModel> {
        val isPersonal = pages.sections.all { section ->
            section.pages.all { page -> page.groups.none { it.scope == SettingScope.SERVER } }
        }
        return pages.sections.map { section ->
            SettingSectionModel(section.id, section.title.takeUnless { isPersonal }, section.pages.map(::page))
        }
    }

    private fun page(page: SettingPage): SettingPageModel {
        val (advanced, basic) = page.groups.partition { it.isAdvanced }
        return SettingPageModel(
            id = page.id,
            title = page.title,
            help = page.help,
            icon = page.icon,
            groups = basic.map { group(page, it) },
            advanced = advanced.map { group(page, it) },
            requests = if (page.id == ThingKind.PROFILE.page) householdRequests else 0,
        )
    }

    private fun group(
        page: SettingPage,
        group: SettingGroup,
    ): SettingGroupModel {
        val screen = group.screen
        val content = when {
            group.isHeading -> SettingGroupContent.Heading
            screen == null && group.saveTogether -> formRow(group)
            screen == null -> SettingGroupContent.Rows(group.fields.map(::row))
            screen in props.slots.screens -> SettingGroupContent.Screen(screen)
            else -> SettingGroupContent.Elsewhere("/settings/${page.id}#${group.id}")
        }
        return SettingGroupModel(group.id, group.title, group.help, scopeText(group.scope), content)
    }

    private fun scopeText(scope: SettingScope?): String? =
        when (scope) {
            SettingScope.ACCOUNT -> "On all your devices"
            SettingScope.DEVICE -> if (props.slots.isBrowser) "In this browser" else "On this device"
            SettingScope.SERVER, null -> null
        }

    private fun formRow(group: SettingGroup): SettingGroupContent.Form {
        val values = group.fields.map { known.find(it).value }
        val text = when {
            values.any { it == null } -> null
            values.any { it?.hasValue == true || it?.all.orEmpty().any(String::isNotEmpty) } -> "Saved"
            else -> "Not set"
        }
        return SettingGroupContent.Form(group.fields.map { it.id }, text) { editor.openForm(group.id) }
    }

    private fun row(field: SettingField): SettingRow {
        val setting = known.find(field)
        return settingRow(
            setting = setting,
            draft = editor.findDraft(field.id),
            numbers = props.numbers,
            canChange = setting.slot != null || connection == SettingsConnection.READY,
            onEdit = { editor.edit(setting, it) },
            onSave = { editor.save(setting, it) },
            onCancel = { editor.cancel(field.id) },
            onRun = { editor.run(field) },
        )
    }

    fun form(
        form: SettingForm,
        group: SettingGroup,
    ): SettingFormModel =
        form.model(
            title = group.title.orEmpty(),
            help = group.help,
            fields = group.fields,
            known = known,
            numbers = props.numbers,
            canChange = connection == SettingsConnection.READY,
            onSave = { changes -> editor.saveTogether(changes, group.fields.any { it.needsRestart }) },
            onTest = group.testAction?.let { action -> { changes -> client.runAction(action, changes) } },
            onLateProblem = { editor.tell("${group.title}: $it", isError = true) },
        )
}

/** @param onSave gets a value for the default as well. */
internal fun settingRow(
    setting: KnownSetting,
    draft: SettingDraft?,
    numbers: NumberStyle,
    canChange: Boolean,
    onEdit: (SettingInput) -> Unit,
    onSave: (SettingInput) -> Unit,
    onCancel: () -> Unit,
    onRun: () -> Unit = {},
    onRemember: () -> (() -> Unit) = { {} },
): SettingRow {
    val field = setting.field
    val value = setting.value
    val control = setting.control(draft?.input, numbers)
    val isKnown = control != null && control !is SettingControl.Unsupported
    val canRestore = field.isUnreadable(value) || (field.type != SettingFieldType.SWITCH && field.isChanged(value))
    return SettingRow(
        id = field.id,
        title = field.title,
        help = field.help,
        range = if (control.hasNumberField) field.rangeText(numbers) else null,
        control = control,
        text = field.describe(value, numbers),
        isEnabled = canChange && isKnown && value?.lockedBy == null,
        isSaving = draft?.isSaving == true,
        lockedBy = value?.lockedBy,
        note = value?.note,
        error = draft?.error,
        needsRestart = field.needsRestart,
        default = if (canRestore && value?.lockedBy == null) field.describeDefault(numbers) else null,
        onEdit = onEdit,
        onSave = onSave,
        onCancel = onCancel,
        onRestore = { onSave(SettingInput.Default) },
        onRun = onRun,
        kind = setting.form?.kind ?: FieldKind.TEXT,
        maxLength = setting.form?.maxLength,
        isRequired = setting.form?.isRequired == true,
        onRemember = onRemember,
    )
}
