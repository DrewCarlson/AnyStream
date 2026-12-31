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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.ErrorBar
import anystream.components.TextSkeleton
import anystream.presentation.policies.PolicyPreviewModel
import anystream.presentation.policies.PolicyReleaseModel
import anystream.screens.DialogSelect
import anystream.screens.ReleaseLabels
import anystream.screens.ReleaseName
import anystream.screens.ReleaseScoreParts
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

/** What the policy would pick, which changes with it. */
@Composable
internal fun PolicyPreview(model: PolicyPreviewModel) {
    // The best one is open until somebody opens another one or closes it.
    var hasChosen by remember { mutableStateOf(false) }
    var openName by remember { mutableStateOf<String?>(null) }
    Section({
        classes("as-policy-preview")
        attr("aria-labelledby", "policy-preview")
    }) {
        Div({ classes("as-policy-panel") }) {
            Div({ classes("as-policy-preview-heading") }) {
                H2({ id("policy-preview") }) { Text("What this would pick") }
                if (model.isLoading && model.explanation != null) {
                    Span({
                        classes("spinner-border", "spinner-border-sm")
                        attr("aria-hidden", "true")
                    })
                }
            }
            if (model.titles.isNotEmpty()) {
                DialogSelect("Try it with", model.titles.map { it.id to it.name }, model.titles.find { it.isSelected }?.id) { id ->
                    model.titles
                        .find { it.id == id }
                        ?.onSelect
                        ?.invoke()
                }
            }
            P({
                classes("as-policy-verdict")
                attr("role", "status")
            }) { model.explanation?.let { Text(it) } }
            if (model.hasFailed) {
                ErrorBar("Couldn't try the policy.", model.onRetry)
            } else if (model.explanation == null) {
                Div({
                    attr("role", "status")
                    attr("aria-label", "Loading")
                }) { TextSkeleton(lines = 4) }
            }
            Ul({ classes("as-policy-releases") }) {
                model.releases.forEach { release ->
                    key(release.name) {
                        val isOpen = if (hasChosen) release.name == openName else release.isBest
                        PreviewRelease(release, isOpen) {
                            hasChosen = true
                            openName = release.name.takeIf { !isOpen }
                        }
                    }
                }
            }
        }
        P({ classes("as-setting-hint") }) { Text("Saving doesn't replace files you already have. You can choose that afterwards.") }
    }
}

@Composable
private fun PreviewRelease(
    release: PolicyReleaseModel,
    isOpen: Boolean,
    onToggle: () -> Unit,
) {
    val isRefused = release.score.refused != null
    Li({ if (isRefused) classes("is-refused") }) {
        Button({
            classes("as-policy-release")
            attr("type", "button")
            attr("aria-expanded", isOpen.toString())
            onClick { onToggle() }
        }) {
            Span({ classes("as-policy-release-heading") }) {
                Span { Text(release.heading) }
                Text(" ")
                Span({
                    classes("as-score-text")
                    if (release.isBest) classes("is-best")
                    if (isRefused) classes("is-refused")
                }) { Text(release.score.text) }
            }
            ReleaseLabels(release.labels)
            Span({ classes("as-policy-release-name") }) { ReleaseName(release.name) }
        }
        if (isOpen) ReleaseScoreParts(release.score, isValueShown = false)
    }
}
