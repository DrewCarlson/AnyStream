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

import anystream.models.api.SettingChange
import anystream.models.api.SettingRejection
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.SettingFormModel

/** One page of making something new. */
class FormStep(
    val id: String,
    /** Like "Where should messages go?" */
    val title: String,
    val help: String? = null,
    val fields: List<FormField>,
    val next: String = "Next",
    /** Of the main button when it is the last step, like "Search". Null for the one of all steps. */
    val finish: String? = null,
    /**
     * Before the next step, for example a test of the connection. Gets everything that was entered up to here. Null when all
     * is well.
     */
    val onNext: (suspend (List<SettingChange>) -> StepProblem?)? = null,
)

/** Why a step can't be left. */
class StepProblem(
    val text: String,
    /** The id of the step where it can be solved. */
    val backTo: String? = null,
    /** Of the button that leads there, like "Change address". */
    val backText: String? = null,
    /** Of the button that goes on in spite of it, like "Save anyway". */
    val skipText: String? = null,
)

sealed interface StepsResult {
    /** @param end what is shown last, null to close the steps. */
    class Done(
        val end: StepsEnd? = null,
    ) : StepsResult

    /** Nothing is made yet, as there is more to answer now. */
    data object Continue : StepsResult

    /** Leads back to the step with the first of these fields. */
    class Refused(
        val rejection: SettingRejection,
    ) : StepsResult

    class Failed(
        val problem: StepProblem,
    ) : StepsResult
}

/** Something new. With [ThingsProps.isOneForm] it is a single step with all fields. */
data class StepsModel(
    /** Like "Add webhook". */
    val title: String,
    val index: Int,
    /** Can change with the answers. */
    val count: Int,
    /** The rows of this step. Its onSave is the main button, and its onDismiss closes the steps. */
    val form: SettingFormModel,
    val mainText: String,
    val problem: StepProblem?,
    /** For [StepProblem.backText], null without one. */
    val onSolve: (() -> Unit)?,
    /** For [StepProblem.skipText], null without one. */
    val onSkip: (() -> Unit)?,
    /** A press on an option also goes on. Only used on TV. */
    val isSingleChoice: Boolean,
    /** Null in the first step. */
    val onBack: (() -> Unit)?,
    val onClose: () -> Unit,
    /** False while the last step is saved, as its answer can have a secret. */
    val canClose: Boolean = true,
    /** Replaces the form when it isn't null. */
    val end: StepsEnd?,
) {
    /** Whether closing has to be confirmed. */
    val isUnsaved: Boolean get() = end == null && (form.hasChanges || index > 0)
}

/** What is shown once, for example a key. It is no data class, so the secret has no text for logs. */
class StepsEnd(
    val title: String,
    val text: String,
    val secret: String? = null,
    val link: String? = null,
    val hasQr: Boolean = false,
    /** What is told when nobody was there any more to see the [secret]. */
    val lostText: String? = null,
    val onDone: () -> Unit = {},
)
