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
package anystream.presentation.policies

import anystream.models.api.POLICY_POINTS_MAX
import anystream.models.api.PolicyMissing
import anystream.models.api.SettingUnit
import anystream.presentation.settings.things.ThingAction
import anystream.presentation.settings.things.ThingQuestion

sealed interface PolicyEditorModel {
    data object Loading : PolicyEditorModel

    class Failed(
        /** Whether this user may not see it, so trying again doesn't help. */
        val isForbidden: Boolean,
        val onRetry: () -> Unit,
    ) : PolicyEditorModel

    /** The server is too old. */
    data object Unsupported : PolicyEditorModel

    class Ready(
        val isNew: Boolean,
        /** The saved name, or "New policy". */
        val title: String,
        /** Like "Used for all shows, except anime and those with their own policy." */
        val text: String,
        /** What to know before saving, like for one of an older version. */
        val notice: String?,
        val name: String,
        val nameError: String?,
        val onName: (String) -> Unit,
        /** What a new one starts with, empty for others. */
        val starts: List<PolicyOptionModel>,
        val items: List<PolicyItemModel>,
        /** The id of the item that was added last, which should be open. */
        val addedId: Int?,
        /** For "Add another item", empty when all are there. */
        val addable: List<PolicyOptionModel>,
        /** About items that only newer servers know, null without any. */
        val keptText: String?,
        val times: List<PolicyTimeModel>,
        val preview: PolicyPreviewModel,
        /** Whether leaving has to be confirmed. */
        val hasChanges: Boolean,
        /** Once that was confirmed. Without it they are there again when the page is opened. */
        val onDiscard: () -> Unit,
        val canSave: Boolean,
        val isSaving: Boolean,
        /** Why it wasn't saved. */
        val error: String?,
        val onSave: () -> Unit,
        /** Null for a new one. Not possible while something uses it, with the reason in its help. */
        val delete: ThingAction?,
        /** Before it's deleted. */
        val question: ThingQuestion?,
        /** After saving, when files could be replaced. */
        val offer: PolicyOfferModel?,
    ) : PolicyEditorModel
}

/** Something to choose or add, chosen at once. */
class PolicyOptionModel(
    val id: String,
    val name: String,
    val help: String? = null,
    val isSelected: Boolean = false,
    val onSelect: () -> Unit,
)

class PolicyItemModel(
    val id: Int,
    val type: String,
    /** Like "Video codec". */
    val name: String,
    val help: String,
    /** Like "AV1, then HEVC, then H.264 · replaced later". */
    val summary: String,
    val points: Int,
    /** Null for points without a name. */
    val importance: PolicyImportance?,
    val onImportance: (PolicyImportance) -> Unit,
    /** From 0 to [maxPoints], others are set to the closest one. */
    val onPoints: (Int) -> Unit,
    val choices: List<PolicyChoiceModel>,
    /** Known choices that aren't there, like further languages. Can be some hundreds, so they need a search. */
    val addable: List<PolicyOptionModel>,
    /** For own texts, null when they aren't possible. */
    val textInput: PolicyTextInput?,
    /** What happens if the first choice isn't there. */
    val missing: PolicyMissing?,
    val onMissing: (PolicyMissing) -> Unit,
    /** Why it can't be saved. */
    val error: String?,
    val onRemove: () -> Unit,
) {
    val maxPoints: Int get() = POLICY_POINTS_MAX

    /** Like "High", or "4 points". */
    val importanceText: String get() = importance?.label ?: if (points == 1) "1 point" else "$points points"
}

class PolicyChoiceModel(
    val value: String,
    val name: String,
    val help: String?,
    /** From 1, null for one that is never taken. */
    val place: Int?,
    val isNever: Boolean,
    /** Null when it can't go further. */
    val onMoveUp: (() -> Unit)?,
    val onMoveDown: (() -> Unit)?,
    /** Changes whether it's never taken. Null when there is only yes and no. */
    val onNever: (() -> Unit)?,
    /** Null for the last one and when there is only yes and no. */
    val onRemove: (() -> Unit)?,
)

class PolicyTextInput(
    /** Like "Group". */
    val label: String,
    val onAdd: (String) -> Unit,
)

class PolicyTimeModel(
    val id: String,
    val title: String,
    val help: String,
    val amount: String,
    val unit: SettingUnit,
    /** Only one when there is nothing to choose. */
    val units: List<SettingUnit>,
    /** Whether an item needs it. Can be shown paler otherwise. */
    val isUsed: Boolean,
    val error: String?,
    val onAmount: (String) -> Unit,
    val onUnit: (SettingUnit) -> Unit,
)

/** What the policy would pick, for "What this would pick". */
class PolicyPreviewModel(
    /** Like "FOX wins over LYNX because of the same group.", null until it's known. */
    val explanation: String?,
    /** Like "FOX would be taken, 89% match". */
    val shortText: String?,
    /** Titles to try it with. Empty when the server only has examples. */
    val titles: List<PolicyOptionModel>,
    val releases: List<PolicyReleaseModel>,
    val isLoading: Boolean,
    /** The [releases] are of an earlier state then. */
    val hasFailed: Boolean,
    val onRetry: () -> Unit,
)

class PolicyReleaseModel(
    /** Its group, or a part of its name. */
    val heading: String,
    /** The complete name of the release. */
    val name: String,
    val labels: List<String>,
    val score: ReleaseScoreModel,
    /** Whether it would be taken. */
    val isBest: Boolean,
)

/** Present files that don't fit as well as others could. */
class PolicyOfferModel(
    val title: String,
    /** With their number and size. */
    val text: String,
    /** Some of them. */
    val titles: List<String>,
    /** Like "Replace 12 files". */
    val confirm: String,
    val isBusy: Boolean,
    val error: String?,
    val onReplace: () -> Unit,
    /** Leaves everything as it is. */
    val onKeep: () -> Unit,
)
