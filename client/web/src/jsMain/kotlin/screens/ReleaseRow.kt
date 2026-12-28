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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.DialogFrame
import anystream.components.IconButton
import anystream.components.activity.BiIcon
import anystream.components.settings.findWith
import anystream.presentation.releases.ReleaseAction
import anystream.presentation.releases.ReleaseModel
import anystream.presentation.releases.SearchStatus
import anystream.screens.settings.sections.SettingsButton
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement

/**
 * @param isNamed whether the name of the release comes first, for results that aren't all for the same title.
 * @param isPrimary for the one that is usually the right choice.
 * @param onDownload null to only offer it in the details.
 */
@Composable
internal fun ReleaseRow(
    release: ReleaseModel,
    isNamed: Boolean = false,
    isPrimary: Boolean = false,
    onOpen: () -> Unit,
    onDownload: (() -> Unit)?,
) {
    Li({
        classes("as-release")
        if (isPrimary) classes("is-primary")
        attr(RELEASE_ID, release.id)
    }) {
        Button({
            classes("as-release-main")
            type(ButtonType.Button)
            attr("aria-haspopup", "dialog")
            onClick { onOpen() }
        }) {
            Span({ classes("as-setting-label") }) { Text(if (isNamed) release.name else release.quality) }
            Span({ classes("as-setting-hint") }) {
                val quality = release.quality.takeIf { isNamed && release.release.quality != null }
                val part = release.part.takeIf { !isNamed }
                Text((listOfNotNull(quality, part) + release.details).joinToString(" · "))
            }
            release.reasons.firstOrNull()?.let { Span({ classes("as-release-reason") }) { Text(it) } }
            release.warning?.let { Span({ classes("as-setting-hint") }) { Text(it) } }
            if (isPrimary) release.note?.let { Span({ classes("as-setting-hint") }) { Text(it) } }
        }
        when {
            release.isAdded -> Span({ classes("as-release-added") }) {
                BiIcon("bi-check-lg")
                Text("Added")
            }

            onDownload != null && isPrimary -> Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                // It keeps the focus this way.
                if (release.isAdding) attr("aria-disabled", "true")
                onClick { if (!release.isAdding) onDownload() }
            }) { Text(if (release.isAdding) "Adding…" else "Download") }

            onDownload != null && release.isAdding -> Span({
                classes("as-release-added")
                attr("role", "status")
            }) { Text("Adding…") }

            onDownload != null -> IconButton(
                icon = "bi-download",
                label = "Download ${release.name}",
                tooltip = "Download",
            ) { onDownload() }
        }
    }
}

private const val RELEASE_ID = "data-release"

/** The button that opens the details of a release in a list. */
internal fun Element.findRelease(id: String): HTMLElement? = findWith(RELEASE_ID, id)?.querySelector(".as-release-main") as? HTMLElement

/** The one that downloads it at once, if there is one. */
internal fun Element.findReleaseDownload(id: String): HTMLElement? =
    findWith(RELEASE_ID, id)?.querySelector(":scope > .as-btn-primary, .as-iconbtn") as? HTMLElement

/** Of the row that has [element]. */
internal fun releaseIdAt(element: Element?): String? = element?.closest("[$RELEASE_ID]")?.getAttribute(RELEASE_ID)

/**
 * Which sites have answered, and why others haven't.
 *
 * @param onSearchAgain null when there is another button for it.
 */
@Composable
internal fun ReleaseSearchStatus(
    status: SearchStatus,
    onSearchAgain: (() -> Unit)? = null,
) {
    Div({ classes("as-release-status") }) {
        Div({
            classes("as-setting-text")
            attr("role", "status")
        }) {
            Div({ classes("as-release-progress") }) {
                if (status.isSearching) Span({ classes("spinner-border", "spinner-border-sm") })
                Text(status.text ?: if (status.isSearching) "Searching…" else "")
            }
            status.failures.forEach { Div({ classes("as-setting-hint") }) { Text(it) } }
        }
        if (!status.isSearching && onSearchAgain != null) SettingsButton("Search again", onClick = onSearchAgain)
    }
}

/** @param downloadLabel of the button, null when it isn't possible. */
@Composable
internal fun ReleaseDetailsDialog(
    release: ReleaseModel,
    error: String?,
    downloadLabel: String? = when (release.action) {
        ReleaseAction.DOWNLOAD -> "Download"
        ReleaseAction.DOWNLOAD_ANYWAY -> "Download anyway"
        null -> null
    },
    onDownload: (episodeOrder: String?) -> Unit,
    onClose: () -> Unit,
) {
    var order by remember(release.id) { mutableStateOf<String?>(null) }
    val choices = release.episodeChoices
    DialogFrame("Release", onClose, attrs = { classes("as-form-dialog") }) {
        Div({ classes("as-form") }) {
            Div({ classes("as-form-header") }) {
                H2({
                    tabIndex(-1)
                    attr("autofocus", "")
                }) { Text(release.quality) }
                P({ classes("as-release-name") }) { Text(release.name) }
            }
            Div({ classes("as-form-body") }) {
                if (release.reasons.isNotEmpty()) {
                    H3 { Text("Not suitable") }
                    Ul({ classes("as-release-reasons") }) { release.reasons.forEach { reason -> Li { Text(reason) } } }
                }
                release.facts.forEach { (name, value) ->
                    Div({ classes("as-setting-row") }) {
                        Div({ classes("as-setting-text", "as-setting-label") }) { Text(name) }
                        Span({ classes("as-setting-value") }) { Text(value) }
                    }
                }
                release.links.forEach { link ->
                    A(link.url, {
                        classes("as-setting-row")
                        attr("target", "_blank")
                        // The site doesn't have to know where this server is.
                        attr("rel", "noopener noreferrer")
                    }) {
                        Div({ classes("as-setting-text", "as-setting-label") }) { Text("Open on ${link.siteName}") }
                        BiIcon("bi-box-arrow-up-right")
                    }
                }
                if (choices.isNotEmpty() && downloadLabel != null) {
                    Div({ classes("as-dialog-part") }) {
                        DialogSelect(
                            label = "Episodes",
                            options =
                                listOf<Pair<String?, String>>(null to "Choose how they are counted") + choices.map { it.order to it.label },
                            selected = order,
                        ) { order = it }
                    }
                }
                release.warning?.let { P({ classes("as-setting-hint", "mt-3") }) { Text(it) } }
                if (downloadLabel != null) release.note?.let { P({ classes("as-setting-hint", "mt-3") }) { Text(it) } }
            }
            error?.let { ReleaseError(it) }
            Div({ classes("as-form-footer") }) {
                Button({
                    classes("as-btn-secondary")
                    type(ButtonType.Button)
                    onClick { onClose() }
                }) { Text("Close") }
                if (downloadLabel != null && !release.isAdded) {
                    Button({
                        classes(if (release.isSuitable) "as-btn-primary" else "as-btn-secondary")
                        type(ButtonType.Button)
                        if (choices.isNotEmpty() && order == null) disabled()
                        if (release.isAdding) attr("aria-disabled", "true")
                        onClick { if (!release.isAdding) onDownload(order) }
                    }) { Text(if (release.isAdding) "Adding…" else downloadLabel) }
                }
            }
        }
    }
}

/** Next to the buttons, as the list above can be long. */
@Composable
internal fun ReleaseError(message: String) {
    Div({
        classes("as-form-answer", "is-bad", "as-release-error")
        attr("role", "alert")
    }) {
        BiIcon("bi-exclamation-circle")
        Div { Text(message) }
    }
}
