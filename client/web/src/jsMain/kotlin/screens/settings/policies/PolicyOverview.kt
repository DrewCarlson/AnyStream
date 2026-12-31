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
import androidx.compose.runtime.key
import anystream.components.CardLink
import anystream.components.activity.BiIcon
import anystream.components.settings.RetryWhenVisible
import anystream.components.settings.SelectInput
import anystream.components.settings.SettingsHeading
import anystream.models.api.SettingOption
import anystream.presentation.core.LastLoaded
import anystream.presentation.policies.POLICY_SETUP
import anystream.presentation.policies.PolicyAssignmentModel
import anystream.presentation.policies.PolicyListModel
import anystream.presentation.policies.PolicyListPresenter
import anystream.presentation.policies.PolicyListProps
import anystream.presentation.policies.PolicyRowModel
import anystream.presentation.settings.things.NEW_THING
import anystream.screens.settings.navigateTo
import anystream.screens.settings.overview.BackLink
import anystream.screens.settings.policyAddress
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.settingsAddress
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

private const val ABOUT_POLICIES = "A policy decides which release is downloaded, and when it is replaced by a better one."

/** All policies, and what they are used for. */
@Composable
internal fun PolicyOverview(
    presenter: PolicyListPresenter,
    lastLoaded: LastLoaded,
) {
    val router = Router.current
    val model = presenter.model(PolicyListProps(onOpen = { router.navigateTo(policyAddress(it)) }, lastLoaded = lastLoaded))
    BackLink(settingsAddress(POLICIES_PAGE), "Downloads")
    Div({ classes("as-settings-view") }) {
        SettingsHeading("Policies", ABOUT_POLICIES) {
            if ((model as? PolicyListModel.Ready)?.onSetUp != null) {
                CardLink(policyAddress(POLICY_SETUP), { classes("as-btn-primary") }) { Text("Set up with questions") }
            }
        }
        when (model) {
            PolicyListModel.Loading -> LoadingText()
            is PolicyListModel.Failed -> PolicyFailure(model.isForbidden, model.onRetry)
            PolicyListModel.Unsupported -> LeaveUnsupported()
            is PolicyListModel.Ready -> Policies(model)
        }
    }
}

@Composable
private fun Policies(model: PolicyListModel.Ready) {
    RetryWhenVisible(model.onReload)
    Section({
        classes("as-settings-group")
        attr("aria-labelledby", "policies-uses")
    }) {
        Div({ classes("as-settings-group-heading") }) { H2({ id("policies-uses") }) { Text("Used for") } }
        model.assignments.forEach { key(it.use) { AssignmentRow(it) } }
    }
    Section({
        classes("as-settings-group")
        attr("aria-labelledby", "policies-all")
    }) {
        Div({ classes("as-settings-group-heading", "is-centered") }) {
            H2({ id("policies-all") }) { Text("Your policies") }
            if (model.onAdd != null) {
                CardLink(policyAddress(NEW_THING), { classes("as-btn-secondary") }) { Text("Add policy") }
            }
        }
        val (used, unused) = model.policies.partition { it.isUsed }
        if (used.isNotEmpty()) PolicyRows(used)
        if (unused.isNotEmpty()) {
            if (used.isNotEmpty()) H3({ classes("as-policy-unused") }) { Text("Not used") }
            PolicyRows(unused)
        }
    }
    Section({
        classes("as-settings-group")
        attr("aria-labelledby", "policies-own-files")
    }) {
        Div({ classes("as-settings-group-heading") }) { H2({ id("policies-own-files") }) { Text(model.ownFilesTitle) } }
        P({ classes("as-setting-hint") }) { Text(model.ownFilesText) }
    }
}

@Composable
private fun PolicyRows(policies: List<PolicyRowModel>) =
    Ul({ classes("as-things") }) {
        policies.forEach { policy -> key(policy.id) { Li({ classes("as-thing") }) { PolicyRow(policy) } } }
    }

@Composable
private fun AssignmentRow(model: PolicyAssignmentModel) {
    val id = "policy-use-${model.use.name.lowercase()}"
    Div({ classes("as-setting-row") }) {
        Div({ classes("as-setting-text") }) {
            Div({
                classes("as-setting-label")
                id(id)
            }) { Text(model.title) }
            Div({
                classes("as-setting-hint")
                id("$id-help")
            }) { Text(model.help) }
            model.error?.let {
                Div({
                    classes("as-setting-problem")
                    attr("role", "alert")
                }) { Text(it) }
            }
        }
        if (model.canChange) {
            Div({ classes("as-setting-control") }) {
                SelectInput(
                    options = model.options.map { SettingOption(it.id, it.name) },
                    selected = model.options.find { it.isSelected }?.id ?: MISSING,
                    attrs = {
                        attr("aria-labelledby", id)
                        attr("aria-describedby", "$id-help")
                        if (model.isSaving) attr("aria-busy", "true")
                    },
                ) { chosen ->
                    model.options
                        .find { it.id == chosen }
                        ?.onSelect
                        ?.invoke()
                }
            }
        } else {
            Span({ classes("as-setting-value") }) { Text(model.selected ?: "None") }
        }
    }
}

/** An empty one is the option for none. */
private const val MISSING = "?"

@Composable
private fun PolicyRow(policy: PolicyRowModel) {
    val content = @Composable {
        Span({ classes("as-setting-text") }) {
            Span({ classes("as-setting-label") }) { Text(policy.name) }
            Span({ classes("as-setting-hint") }) { Text(policy.summary) }
        }
        if (policy.isUsed) Span({ classes("as-setting-value") }) { Text(policy.usage) }
    }
    if (policy.onOpen == null) {
        Div({ classes("as-thing-main") }) { content() }
    } else {
        // A link, so that it can be opened in another tab.
        CardLink(policyAddress(policy.id), { classes("as-thing-main") }) {
            content()
            BiIcon("bi-chevron-right", listOf("as-row-chevron"))
        }
    }
}
