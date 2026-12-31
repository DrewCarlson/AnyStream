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
package anystream.screens.settings.policies

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import anystream.components.CardLink
import anystream.components.ErrorBar
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.presentation.core.LastLoaded
import anystream.presentation.policies.POLICY_SETUP
import anystream.presentation.policies.PolicyListModel
import anystream.presentation.policies.PolicyPresenters
import anystream.screens.settings.LocalUnsavedChanges
import anystream.screens.settings.PageMissing
import anystream.screens.settings.PageRefused
import anystream.screens.settings.navigateTo
import anystream.screens.settings.policiesAddress
import anystream.screens.settings.policyAddress
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.settingsAddress
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** Of the settings, with the way to the policies. */
internal const val POLICIES_PAGE = "downloads"

/** Below [POLICIES_PAGE] in addresses. */
internal const val POLICIES_PATH = "policies"

/** @param parts of the address behind [POLICIES_PATH]: nothing for all policies, otherwise the id of one or [POLICY_SETUP]. */
@Composable
internal fun PolicyPages(
    parts: List<String>,
    presenters: PolicyPresenters,
    lastLoaded: LastLoaded,
) {
    val router = Router.current
    val changes = LocalUnsavedChanges.current
    val toaster = LocalToaster.current

    fun leave(message: String?) {
        // It was saved or deleted, or the user has decided about it.
        changes.release()
        if (message != null) toaster.show(message, ToastLevel.Success)
        router.navigateTo(policiesAddress(), replace = true)
    }
    val id = parts.firstOrNull()
    when {
        parts.size > 1 -> PageMissing()
        id == null -> PolicyOverview(presenters.list, lastLoaded)
        id == POLICY_SETUP -> PolicySetupPage(presenters.setup, ::leave)
        else -> key(id) { PolicyEditorPage(id, presenters.editor, ::leave) }
    }
}

/** On the page with everything about downloads. */
@Composable
internal fun PoliciesEntry(model: PolicyListModel) {
    when (model) {
        PolicyListModel.Loading -> {
            LoadingText()
        }

        is PolicyListModel.Failed -> {
            if (model.isForbidden) {
                // The styles hide the group that it is in, which has the title.
                Span({
                    classes("as-things-forbidden")
                    attr("hidden", "")
                })
            } else {
                ErrorBar("Couldn't load the policies.", model.onRetry)
            }
        }

        // The page has the list of the qualities then.
        PolicyListModel.Unsupported -> {}

        is PolicyListModel.Ready -> {
            CardLink(policiesAddress(), { classes("as-setting-row") }) {
                Div({ classes("as-setting-text") }) {
                    Div({ classes("as-setting-label") }) { Text("Which releases are downloaded") }
                    Div({ classes("as-setting-hint") }) { Text("And when they are replaced by better ones") }
                }
                val count = model.policies.size
                Span({ classes("as-setting-value") }) { Text(if (count == 1) "1 policy" else "$count policies") }
                BiIcon("bi-chevron-right", listOf("as-row-chevron"))
            }
            if (model.isSetupSuggested) {
                CardLink(policyAddress(POLICY_SETUP), { classes("as-setting-row") }) {
                    Div({ classes("as-setting-text", "as-setting-label") }) { Text("Set up with questions") }
                    BiIcon("bi-chevron-right", listOf("as-row-chevron"))
                }
            }
        }
    }
}

/** What all of these pages show instead of their content. */
@Composable
internal fun PolicyFailure(
    isForbidden: Boolean,
    onRetry: () -> Unit,
) {
    if (isForbidden) PageRefused() else ErrorBar("Couldn't load the policies.", onRetry)
}

/** Older servers have a list of qualities on the page above. */
@Composable
internal fun LeaveUnsupported() {
    val router = Router.current
    LaunchedEffect(Unit) { router.navigateTo(settingsAddress(POLICIES_PAGE), replace = true) }
}
