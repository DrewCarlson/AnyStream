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

import anystream.client.api.SettingsConnection
import anystream.models.api.SettingActionResult
import anystream.presentation.core.ScreenModel

/** Where something is, to open its page, unfold what is advanced and focus it. */
data class SettingPlace(
    val pageId: String,
    /** Null for the page itself. */
    val groupId: String? = null,
    /** The id of a setting or of a [SettingEntry]. */
    val id: String? = null,
    val isAdvanced: Boolean = false,
    /** In the form that [SettingGroupContent.Form] opens. */
    val isInForm: Boolean = false,
)

class SettingsModel(
    val sections: List<SettingSectionModel>,
    val connection: SettingsConnection,
    /** Why settings of the server are missing or can't be changed. */
    val problem: String?,
    val search: SettingSearchModel,
    /** Whether [SettingPageModel.advanced] is unfolded. */
    val isAdvancedShown: Boolean,
    val onShowAdvanced: (Boolean) -> Unit,
    /** The one that is open. */
    val form: SettingFormModel?,
    val feedback: SettingFeedback?,
    val onRetry: () -> Unit,
    /** Whether there can be more pages, so an unknown one isn't missing yet. */
    val isLoadingPages: Boolean = false,
    /** Null when it isn't known. */
    val serverVersion: String? = null,
    /** Asked before a setting is saved. */
    val pinPrompt: SettingsPinPrompt? = null,
) : ScreenModel {
    fun findPage(id: String): SettingPageModel? = sections.firstNotNullOfOrNull { section -> section.pages.find { it.id == id } }

    /** Of a page, a group or a setting, for links to it. */
    fun findPlace(id: String): SettingPlace? {
        findPage(id)?.let { return SettingPlace(it.id) }
        val pages = sections.flatMap { it.pages }
        return pages.firstNotNullOfOrNull { page ->
            page.allGroups.firstNotNullOfOrNull { group ->
                val form = group.content as? SettingGroupContent.Form
                val rows = (group.content as? SettingGroupContent.Rows)?.rows?.map { it.id }.orEmpty()
                when (id) {
                    group.id -> SettingPlace(page.id, group.id, isAdvanced = group in page.advanced)
                    in rows -> SettingPlace(page.id, group.id, id, isAdvanced = group in page.advanced)
                    in form?.ids.orEmpty() -> SettingPlace(page.id, group.id, id, isAdvanced = group in page.advanced, isInForm = true)
                    else -> null
                }
            }
        }
    }
}

class SettingSectionModel(
    val id: String,
    /** Null when it is the only one, so it needs no name. */
    val title: String?,
    val pages: List<SettingPageModel>,
)

class SettingPageModel(
    val id: String,
    val title: String,
    val help: String?,
    val icon: String?,
    val groups: List<SettingGroupModel>,
    /** Folded at the end, see [SettingsModel.isAdvancedShown]. */
    val advanced: List<SettingGroupModel>,
    /** How many requests wait there for the user. */
    val requests: Int = 0,
) {
    internal val allGroups: List<SettingGroupModel> get() = groups + advanced

    /** How many settings are folded. */
    val advancedCount: Int get() = advanced.sumOf { (it.content as? SettingGroupContent.Rows)?.rows?.size ?: 1 }
}

class SettingGroupModel(
    val id: String,
    val title: String?,
    val help: String?,
    /** Where personal settings apply. */
    val scope: String?,
    val content: SettingGroupContent,
)

sealed interface SettingGroupContent {
    class Rows(
        val rows: List<SettingRow>,
    ) : SettingGroupContent

    /** A row that opens [SettingsModel.form]. */
    class Form(
        internal val ids: List<String>,
        /** Null while it isn't known. */
        val text: String?,
        val onOpen: () -> Unit,
    ) : SettingGroupContent

    /** The client draws it, see [SettingSlot.Screen]. */
    data class Screen(
        val name: String,
    ) : SettingGroupContent

    /** Only the web client of the server has it, at this address below the one of the server. */
    data class Elsewhere(
        val path: String,
    ) : SettingGroupContent

    /** Only the title of the forms after it. */
    data object Heading : SettingGroupContent
}

class SettingRow(
    val id: String,
    val title: String,
    val help: String?,
    /** The accepted numbers, while one can be entered. */
    val range: String?,
    /** Null while the value isn't known. */
    val control: SettingControl?,
    /** The value in words, null while it isn't known. */
    val text: String?,
    val isEnabled: Boolean,
    val isSaving: Boolean,
    /** Why it can't be changed. */
    val lockedBy: String?,
    /** What is special about the present value. */
    val note: String?,
    /** What is wrong with what was entered, which is still in the field. */
    val error: String?,
    val needsRestart: Boolean,
    /** Like "Every day", when the value is another one that [onRestore] can replace. */
    val default: String?,
    /** Keeps what is typed or chosen without saving it, for example while a dialog is open. Has to end with one of the next two. */
    val onEdit: (SettingInput) -> Unit,
    /** Saves at once. In a form it is the same as [onEdit]. */
    val onSave: (SettingInput) -> Unit,
    /** Forgets what wasn't saved. */
    val onCancel: () -> Unit,
    /** Restores the default, or removes the secret. */
    val onRestore: () -> Unit,
    /** Runs a [SettingControl.Action]. */
    val onRun: () -> Unit,
    /** Of a text. */
    val kind: FieldKind = FieldKind.TEXT,
    val maxLength: Int? = null,
    val isRequired: Boolean = false,
    /** Returns what brings back what is entered now. Only in a form that is saved as a whole. */
    val onRemember: () -> (() -> Unit) = { {} },
)

class SettingFormModel(
    /** Of the group, or [SettingFormProps.id]. */
    val id: String,
    val title: String,
    val help: String?,
    val rows: List<SettingRow>,
    val isBusy: Boolean,
    val hasChanges: Boolean,
    val error: String?,
    val testResult: SettingActionResult?,
    val onSave: () -> Unit,
    /** Null when there is nothing to test. */
    val onTest: (() -> Unit)?,
    val onDismiss: () -> Unit,
    /** Counts how often something was wrong, so that [firstError] gets the focus each time. */
    val errorCount: Int = 0,
    /** Of the button for [onSave]. */
    val mainText: String = "Save",
    /** Saves although [onSave] had an objection, null without one. */
    val onSaveAnyway: (() -> Unit)? = null,
    /** Headings for a long form. Rows without one come first. */
    val sections: List<FormSection> = emptyList(),
    /** Whether other answers lead to more fields. */
    val hasHiddenRows: Boolean = false,
) {
    /** The first row that has something wrong. */
    val firstError: String? get() = rows.find { it.error != null }?.id

    fun copy(
        rows: List<SettingRow> = this.rows,
        sections: List<FormSection> = this.sections,
        hasHiddenRows: Boolean = this.hasHiddenRows,
    ) = SettingFormModel(
        id = id,
        title = title,
        help = help,
        rows = rows,
        isBusy = isBusy,
        hasChanges = hasChanges,
        error = error,
        testResult = testResult,
        onSave = onSave,
        onTest = onTest,
        onDismiss = onDismiss,
        errorCount = errorCount,
        mainText = mainText,
        onSaveAnyway = onSaveAnyway,
        sections = sections,
        hasHiddenRows = hasHiddenRows,
    )
}

/** Some of the rows of a form. */
class FormSection(
    val title: String,
    /** Of the rows. Those that the form doesn't show are left out. */
    val ids: Collection<String>,
    val help: String? = null,
    /** Folded at first. */
    val isAdvanced: Boolean = false,
    /** Shows the rows as a table. */
    val table: FormTable? = null,
)

class FormTable(
    val columns: List<String>,
    val lines: List<FormLine>,
    /** Of the button that puts the first line into all others. */
    val copyTitle: String,
)

class FormLine(
    val title: String,
    /** One for each of the [FormTable.columns]. */
    val ids: List<String>,
)

/** Shown for some seconds. Each one is another object. */
class SettingFeedback(
    val text: String,
    val onUndo: (() -> Unit)? = null,
    /** Something didn't work. */
    val isError: Boolean = false,
    val onShown: () -> Unit,
)

class SettingSearchModel(
    val query: String,
    val onQuery: (String) -> Unit,
    /** Only those that aren't at their default. */
    val isChangedOnly: Boolean,
    val onChangedOnly: (Boolean) -> Unit,
    /** Null when nothing is searched. */
    val results: List<SettingResult>?,
) {
    /** When there are no [results]. */
    val emptyText: String get() = if (isChangedOnly && query.isBlank()) "All settings have their default" else "Nothing found"
}

data class SettingResult(
    val title: String,
    /** The present value. */
    val text: String?,
    /** The page, and the form that it is in. */
    val path: List<String>,
    /** Null for one of [SettingSlots.entries]. */
    val place: SettingPlace?,
    val entry: SettingEntry? = null,
    /** Of the page or the [entry]. */
    val icon: String? = null,
)
